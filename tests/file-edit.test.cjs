const { test } = require('node:test')
const assert = require('node:assert/strict')
const { Workbench } = require('../electron/workbench.cjs')
const { connectionVersion, forRenderer } = require('../electron/store.cjs')

const remotePath = '/etc/example.conf'
const limit = 256 * 1024

test('textarea edits preserve mixed line endings outside the changed lines', async () => {
  const { applyTextareaInput, textareaText } = await import('../src/lib/file-text.mjs')
  const raw = 'first\r\nsecond\nthird\r'
  const visible = textareaText(raw)
  assert.equal(visible, 'first\nsecond\nthird\n')
  assert.equal(applyTextareaInput(raw, visible.replace('second', 'edited'), '\r\n'), 'first\r\nedited\nthird\r')
  assert.equal(applyTextareaInput(raw, visible.replace('second\n', ''), '\r\n'), 'first\r\nthird\r')
  assert.equal(applyTextareaInput('only\r\n', 'only\nnew\n', '\r\n'), 'only\r\nnew\r\n')
})

function makeFile(content, mode = 0o100640, uid = 42, gid = 81) {
  return {
    data: Buffer.from(content), mode, uid, gid, mtime: 100,
    get size() { return this.data.length },
    isFile() { return (this.mode & 0o170000) === 0o100000 },
    isSymbolicLink() { return (this.mode & 0o170000) === 0o120000 },
    isDirectory() { return (this.mode & 0o170000) === 0o040000 }
  }
}

function fixture(content) {
  const files = new Map([[remotePath, makeFile(content)]])
  const audit = []
  const sftp = {
    realpath(path, cb) { cb(null, path) },
    lstat(path, cb) { cb(null, files.get(path)) },
    stat(path, cb) { cb(null, files.get(path)) },
    read(handle, buffer, offset, size, position, cb) {
      cb(null, handle.data.copy(buffer, offset, position, position + size))
    },
    open(path, flags, mode, cb) {
      if (flags === 'r+' || flags === 'r') {
        const done = cb || mode
        return done(null, files.get(path))
      }
      assert.equal(flags, 'wx')
      assert.equal(files.has(path), false)
      const file = makeFile('', 0o100000 | mode, 1000, 1000)
      files.set(path, file)
      cb(null, file)
    },
    close(_handle, cb) { cb(null) },
    write(file, data, offset, length, position, cb) {
      const result = Buffer.alloc(Math.max(file.size, position + length))
      file.data.copy(result)
      data.copy(result, position, offset, offset + length)
      file.data = result
      cb(null, length)
    },
    fstat(file, cb) { cb(null, file) },
    fchown(file, uid, gid, cb) { file.uid = uid; file.gid = gid; cb(null) },
    fchmod(file, mode, cb) { file.mode = 0o100000 | mode; cb(null) },
    ext_openssh_rename(from, to, cb) {
      assert.equal(to, remotePath)
      files.set(to, files.get(from))
      files.delete(from)
      cb(null)
    },
    unlink(path, cb) { files.delete(path); cb(null) }
  }
  const manager = new Workbench({ record: async event => audit.push(event) }, () => {})
  manager.sessions.set('files', { kind: 'files', server: { id: 'test', name: 'test' }, sftp })
  return {
    files, sftp, audit, manager, original: () => files.get(remotePath),
    preview: () => manager.preview('files', remotePath),
    save: (text, revision) => manager.save('files', remotePath, text, revision)
  }
}

test('file revisions are bound to the account, address, trust settings and path even for identical files', async () => {
  const file = fixture('base')
  const session = file.manager.sessions.get('files')
  const original = { id: 'one', name: 'server', user: 'alice', host: 'one.invalid', port: 22, authType: 'sshAgent' }
  session.server = original
  const { revision } = await file.preview()
  for (const patch of [{id:'other'}, {host:'two.invalid'}, {port:2222}, {user:'bob'}, {authType:'privateKey'},
    {privateKeyPath:'another-key'}, {knownHostsPath:'other-hosts'}]) {
    session.server = { ...original, ...patch }
    await assert.rejects(file.save('edit for one', revision), /文件已更改/)
  }
  session.server = { ...original, name: 'renamed', notes: 'updated', group: 'new' }
  file.files.set('/etc/other.conf', makeFile('base'))
  await assert.rejects(file.manager.save('files', '/etc/other.conf', 'edit', revision), /文件已更改/)
  assert.equal(file.original().data.toString(), 'base')
  assert.equal(file.files.get('/etc/other.conf').data.toString(), 'base')
  await file.save('same target', revision)
  assert.equal(file.original().data.toString(), 'same target')
})

test('a connection edit blocks stale opens and cancels staged saves without replacing the original', async () => {
  const file = fixture('base')
  const target = { id: 'one', name: 'server', host: 'one.invalid', user: 'alice', port: 22, authType: 'sshAgent' }
  const session = file.manager.sessions.get('files')
  const version = connectionVersion(target)
  assert.equal(forRenderer(target).connectionVersion, version)
  assert.equal('connectionVersion' in target, false)
  Object.assign(session, { server: target, version })
  let stored = { ...target, host: 'two.invalid' }
  file.manager.store.read = async () => ({ servers: [stored] })
  for (const kind of ['files', 'ssh']) {
    await assert.rejects(file.manager.open(target.id, kind, 80, 24, false, version), /连接配置已变化/)
  }
  stored = { ...target, notes: 'ok' }
  const { revision } = await file.preview()
  const write = file.sftp.write
  file.sftp.write = (...args) => { stored.user = 'bob'; write(...args) }
  await assert.rejects(file.save('obsolete', revision), /连接配置已变化/)
  assert.equal(file.files.size, 1)
  assert.equal(file.original().data.toString(), 'base')
  assert.equal(file.audit.length, 0)
})

test('edits round trip UTF-8, BOM and CRLF and preserve the original owner and permissions', async () => {
  const file = fixture('\uFEFF角色=旧\r\n')
  const preview = await file.preview()
  assert.equal(preview.text, '角色=旧\r\n')
  const edited = '角色=新\r\n'
  const saved = await file.save(edited, preview.revision)
  assert.deepEqual(file.original().data, Buffer.from('\uFEFF' + edited))
  assert.equal(file.original().mode, 0o100640)
  assert.equal(file.original().uid, 42)
  assert.equal(file.original().gid, 81)
  assert.notEqual(saved.revision, preview.revision)
  assert.equal((await file.preview()).revision, saved.revision)
  assert.equal(file.audit.length, 1)
  assert.doesNotMatch(JSON.stringify(file.audit), /角色/)
})

test('empty text files can be edited and saved back to zero bytes', async () => {
  const file = fixture('')
  const empty = await file.preview()
  const edited = await file.save('value', empty.revision)
  const cleared = await file.save('', edited.revision)
  assert.equal(file.original().size, 0)
  assert.equal((await file.preview()).revision, cleared.revision)
})

test('a same-size change on the server blocks a stale save', async () => {
  const file = fixture('alpha')
  const { revision } = await file.preview()
  file.original().data = Buffer.from('bravo')
  await assert.rejects(file.save('local edit', revision), /已更改/)
  assert.equal(file.original().data.toString(), 'bravo')
  assert.deepEqual([...file.files.keys()], [remotePath])
  assert.equal(file.audit.length, 0)
})

test('the editor enforces a UTF-8 byte limit including an existing BOM', async () => {
  const file = fixture('\uFEFF')
  const { revision } = await file.preview()
  await assert.rejects(file.save('文'.repeat(Math.ceil(limit / 3)), revision), /256 KiB/)
  await assert.rejects(file.save('a'.repeat(limit - 2), revision), /256 KiB/)
  assert.equal(file.original().size, 3)
  const saved = await file.save('a'.repeat(limit - 3), revision)
  assert.equal(file.original().size, limit)
  assert.equal((await file.preview()).revision, saved.revision)
  file.original().data = Buffer.alloc(limit + 1, 'a')
  const truncated = await file.preview()
  assert.equal(truncated.truncated, true)
  assert.equal(truncated.revision, null)
  await assert.rejects(file.save('short replacement', saved.revision), /256 KiB/)
  assert.equal(file.original().size, limit + 1)
})

test('failed writes and failed replacements leave the remote file intact', async () => {
  for (const operation of ['write', 'ext_openssh_rename']) {
    const file = fixture('original')
    const { revision } = await file.preview()
    file.sftp[operation] = (...args) => args.at(-1)(new Error('simulated SFTP failure'))
    await assert.rejects(file.save('replacement', revision), /simulated SFTP failure/)
    assert.equal(file.original().data.toString(), 'original')
    assert.deepEqual([...file.files.keys()], [remotePath])
    assert.equal(file.audit.length, 0)
  }
})

test('binary, invalid UTF-8 and symbolic links cannot be overwritten through the editor', async () => {
  const file = fixture('target')
  const { revision } = await file.preview()
  const link = makeFile('', 0o120777)
  file.sftp.lstat = (_path, cb) => cb(null, link)
  const linked = await file.preview()
  assert.equal(linked.text, 'target')
  assert.equal(linked.revision, null)
  await assert.rejects(file.save('replace link', revision), /符号链接/)
  file.sftp.lstat = file.sftp.stat
  file.original().data = Buffer.from([0xfe, 0xff, 0x20])
  assert.equal((await file.preview()).revision, null)
  await assert.rejects(file.save('rewrite encoding', revision), /UTF-8/)
  file.original().data = Buffer.from([1, 0, 2])
  await assert.rejects(file.preview(), /二进制/)
  await assert.rejects(file.save('overwrite binary', revision), /二进制/)
  assert.deepEqual(file.original().data, Buffer.from([1, 0, 2]))
})

test('writing a file requires write access to the original, even when the directory is writable', async () => {
  const file = fixture('protected')
  const { revision } = await file.preview()
  const open = file.sftp.open
  file.sftp.open = (path, ...args) => path === remotePath && args[0] === 'r+'
    ? args.at(-1)(new Error('Permission denied'))
    : open(path, ...args)
  await assert.rejects(file.save('changed', revision), /Permission denied/)
  assert.equal(file.original().data.toString(), 'protected')
  assert.deepEqual([...file.files.keys()], [remotePath])
})

test('a concurrent edit during staging is detected before committing', async () => {
  const file = fixture('original')
  const { revision } = await file.preview()
  const write = file.sftp.write
  file.sftp.write = (...args) => {
    file.original().data = Buffer.from('new on server')
    write(...args)
  }
  await assert.rejects(file.save('local draft', revision), /已更改/)
  assert.equal(file.original().data.toString(), 'new on server')
  assert.deepEqual([...file.files.keys()], [remotePath])
})
