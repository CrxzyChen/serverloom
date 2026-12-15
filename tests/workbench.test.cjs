const { test } = require('node:test')
const assert = require('node:assert/strict')
const { trustedKeys, remotePath, dimensions } = require('../electron/workbench.cjs')
const fs = require('node:fs/promises')
const { join, resolve } = require('node:path')
const { SftpFixture } = require('./fixtures/sftp.cjs')
const { Workbench } = require('../electron/workbench.cjs')
async function transferFixture(contents = Buffer.alloc(155555, 42)) {
  await fs.mkdir('artifacts', { recursive: true })
  const root = await fs.mkdtemp(resolve('artifacts/transfer-'))
  const source = join(root, 'source'), download = join(root, 'received')
  await fs.writeFile(source, contents)
  const audit = [], sftp = new SftpFixture()
  const manager = new Workbench({ record: async event => audit.push(event) }, () => {})
  manager.sessions.set('files', { kind: 'files', server: { name: 'test' }, sftp })
  return { root, manager, sftp, source, download, audit }
}
test('host verification rejects unknown and revoked keys, including matching revoked entries', () => {
  const key = Buffer.from('public key'), other = Buffer.from('other')
  const line = `host ssh-ed25519 ${key.toString('base64')}`
  assert.equal(trustedKeys(`# comment\n${line}`)(key), true)
  assert.equal(trustedKeys(line)(other), false)
  assert.equal(trustedKeys(`${line}\n@revoked ${line}`)(key), false)
  assert.equal(trustedKeys(`@cert-authority ${line}`)(key), false)
})
test('file paths and PTY sizes reject invalid values', () => {
  assert.equal(remotePath('/var/log/../tmp'), '/var/tmp')
  for (const path of ['relative', '/bad\0name', '/bad\nname']) assert.throws(() => remotePath(path))
  dimensions(120, 40)
  for (const [cols, rows] of [[0, 10], [80, 501], ['80', 24]]) assert.throws(() => dimensions(cols, rows))
})
test('network rates use remote monotonic time, exclude new/reset interfaces', async () => {
  const { parseNetwork, networkRates } = await import('../src/lib/bandwidth.mjs')
  const sample = (time, rx, tx) => parseNetwork(`${time} 0\neth0: ${rx} 0 0 0 0 0 0 0 ${tx} 0 0 0 0 0 0 0`)
  assert.deepEqual(networkRates(sample(10, 100, 20), sample(12, 300, 120)), [{ name: 'eth0', rx: 100, tx: 50 }])
  assert.deepEqual(networkRates(sample(10, 100, 20), sample(12, 1, 1)), [])
  assert.deepEqual(networkRates(sample(10, 100, 20), sample(9, 300, 120)), [])
  assert.throws(() => parseNetwork('not valid'))
})
test('file transfer refuses overwrites, downloads exact bytes and bounds previews', async () => {
  const { manager, sftp, source, download, audit } = await transferFixture('transfer verification')
  await manager.transfer('files', '/remote.txt', source, true)
  await assert.rejects(manager.transfer('files', '/remote.txt', source, true), /EEXIST/)
  await manager.transfer('files', '/remote.txt', download, false)
  assert.equal(await fs.readFile(download, 'utf8'), 'transfer verification')
  assert.equal(sftp.requestedMode, 0o600)
  assert.equal(sftp.handles.size, 0)
  sftp.put('/remote.txt', 'x'.repeat(300000))
  const preview = await manager.preview('files', '/remote.txt')
  assert.equal(preview.truncated, true); assert.equal(preview.text.length, 262144)
  assert.equal(audit.length, 2)
})

test('open reserves one of 12 slots before async work, returns it on cancel and does not disturb other sessions', async () => {
  const wb = new Workbench({}, () => {})
  for (let i = 0; i < 11; i++) wb.sessions.set('live' + i, { kind: 'ssh' })
  let release
  wb.connect = slot => new Promise(resolve => { release = () => resolve({ id: slot.id }) })
  const controller = new AbortController()
  const first = wb.open('a', 'files', 80, 24, true, undefined, { signal: controller.signal })
  assert.equal(wb.available, 0)
  await assert.rejects(wb.open('b', 'ssh'), /12 个/)
  controller.abort()
  assert.equal(wb.available, 1)
  release()
  await assert.rejects(first, /abort/i)
  wb.connect = async () => { throw new Error('握手失败') }
  await assert.rejects(wb.open('a', 'ssh'), /握手失败/)
  assert.equal(wb.sessions.size, 11)
})

test('upload failures never occupy the final name; private permissions are checked before writing', async () => {
  const { sftp, manager, source, audit } = await transferFixture()
  const upload = (opts = {}) => manager.transfer('files', '/new', source, true, opts)
  sftp.forcedMode = 0o644
  await assert.rejects(upload(), /0600/)
  assert.equal(sftp.operations.includes('write'), false)
  sftp.forcedMode = null
  sftp.onWrite = (_, pos) => { if (pos) throw new Error('断线') }
  await assert.rejects(upload(), /断线/)
  assert.equal(sftp.files.size, 0)
  sftp.onWrite = null
  const cancel = new AbortController()
  await assert.rejects(upload({ signal: cancel.signal, progress: bytes => { if (bytes) cancel.abort() } }), /abort/i)
  assert.equal(sftp.files.size, 0)
  assert.equal(sftp.handles.size, 0)
  assert.equal(audit.length, 0)
  await upload()
  assert.deepEqual(sftp.at('/new').data, await fs.readFile(source))
  assert.equal(sftp.files.size, 1)
})

test('the last instant upload race never replaces a competing name; recording and cleanup are separate outcomes', async () => {
  const { manager, sftp, source } = await transferFixture('payload')
  sftp.onCommit = path => sftp.put(path, 'theirs')
  await assert.rejects(manager.transfer('files', '/same', source, true), /EEXIST/)
  assert.equal(sftp.at('/same').data.toString(), 'theirs')
  sftp.onCommit = null
  manager.store.record = async () => { throw new Error('record failed') }
  sftp.unlinkError = true
  const result = await manager.transfer('files', '/other', source, true)
  assert.equal(result.completed, true)
  assert.match(result.warning, /暂存文件.*记录未保存/)
  assert.equal(sftp.at('/other').data.toString(), 'payload')
})

test('download keeps previous contents through read, write, cancellation and external replacement failures', async t => {
  const { manager, sftp, root, download } = await transferFixture()
  const bytes = Buffer.alloc(132000, 42)
  sftp.put('/new', bytes)
  await fs.writeFile(download, 'my local copy')
  const transfer = opts => manager.transfer('files', '/new', download, false, { overwrite: true, ...opts })
  const unchanged = async () => {
    assert.equal(await fs.readFile(download, 'utf8'), 'my local copy')
    assert.equal((await fs.readdir(root)).some(name => name.endsWith('.part')), false)
    assert.equal(sftp.handles.size, 0)
  }
  sftp.onRead = () => { throw new Error('断开') }
  await assert.rejects(transfer(), /断开/)
  await unchanged()
  sftp.onRead = null
  const open = fs.open
  const stub = t.mock.method(fs, 'open', async (...args) => {
    const handle = await open(...args)
    if (args[1] === 'wx') handle.write = async () => { throw new Error('ENOSPC') }
    return handle
  })
  await assert.rejects(transfer(), /ENOSPC/)
  stub.mock.restore()
  await unchanged()
  const controller = new AbortController()
  await assert.rejects(transfer({ signal: controller.signal, progress: n => { if (n) controller.abort() } }), /abort/i)
  await unchanged()

  let checks = 0
  manager.verifyTarget = async () => { if (++checks === 2) await fs.writeFile(download, 'newer') }
  await assert.rejects(transfer(), /本地目标已变化/)
  assert.equal(await fs.readFile(download, 'utf8'), 'newer')
  sftp.readLimit = 8131
  await transfer()
  assert.deepEqual(await fs.readFile(download), bytes)
})

test('complete directory search, stable paging and safe create, rename and move operations', async () => {
  const { manager, sftp } = await transferFixture('')
  for (let i = 0; i < 2000; i++) sftp.put('/z' + i, '')
  sftp.put('/a-first.txt', 'one')
  sftp.put('/.hidden', '')
  const first = await manager.list('files', '/', { hidden: false })
  assert.equal(first.total, 2001)
  assert.equal(first.entries[0].name, 'a-first.txt')
  const second = await manager.list('files', '/', { hidden: false, offset: 2000, revision: first.revision })
  assert.equal(second.entries.length, 1)
  assert.equal((await manager.list('files', '/', { search: 'FIRST' })).total, 1)
  await manager.changeFile('files', 'directory', '/logs')
  await manager.changeFile('files', 'file', '/notes')
  assert.equal(sftp.at('/logs').mode, 0o700)
  assert.equal(sftp.at('/notes').mode, 0o600)
  await assert.rejects(manager.list('files', '/', { offset: 2000, revision: first.revision }), /目录内容已变化/)
  await assert.rejects(manager.changeFile('files', 'move', '/notes', '/a-first.txt'), /EEXIST/)
  await manager.changeFile('files', 'move', '/notes', '/logs/renamed')
  assert.equal((await manager.stat('files', '/logs/renamed')).name, 'renamed')
  assert.equal(sftp.files.has('/notes'), false)
  await assert.rejects(manager.changeFile('files', 'move', '/', '/data'), /无效/)
})

test('a silent remote cannot wedge cancellation and disconnects only the stalled file channel', { timeout: 2500 }, async () => {
  const { FileJobs } = require('../electron/file-jobs.cjs')
  const { manager, sftp, download, root } = await transferFixture('test')
  manager.sessions.set('terminal', { kind: 'ssh' })
  await fs.writeFile(download, 'original')
  sftp.put('/silent', 'pending')
  let entered
  const waiting = new Promise(resolve => { entered = resolve })
  sftp.read = () => entered()
  const jobs = new FileJobs(manager, { showSaveDialog: async () => ({ filePath:download }) }, () => null, () => {}, { cancelGraceMs: 10 })
  const task = jobs.start({ id:'files', path:'/silent', upload:false })
  await waiting
  await jobs.cancel('files')
  const result = await task
  assert.equal(jobs.busy, false)
  assert.equal(result.canceled, true)
  assert.equal(result.retry, null)
  assert.equal(result.results[0].state, 'cancelled')
  assert.match(result.warnings[0], /重新选择/)
  assert.equal(await fs.readFile(download, 'utf8'), 'original')
  assert.equal((await fs.readdir(root)).some(name => name.endsWith('.part')), false)
  assert.equal(manager.sessions.size, 1)
  assert.ok(manager.sessions.has('terminal'))
})

test('upload retries require the originally selected local source, even if a replacement has the same size', async () => {
  const { FileJobs } = require('../electron/file-jobs.cjs')
  const { manager, sftp, source } = await transferFixture('book')
  sftp.onWrite = () => { throw new Error('temporary failure') }
  const jobs = new FileJobs(manager, { showOpenDialog: async () => ({ filePaths:[source] }) }, () => null, () => {})
  const value = { id:'files', path:'/etc', upload:true }
  const first = await jobs.start(value)
  assert.match(first.errors[0], /temporary failure/)
  sftp.onWrite = null
  await fs.writeFile(source, 'news')
  await fs.utimes(source, 1, 10)
  const next = await jobs.start({ ...value, retry:first.retry })
  assert.equal(next.count, 0)
  assert.match(next.errors[0], /本地源文件已变化/)
  assert.equal(sftp.files.size, 0)
  assert.equal((await jobs.start(value)).completed, true)
  assert.equal(sftp.at('/etc/source').data.toString(), 'news')
})
