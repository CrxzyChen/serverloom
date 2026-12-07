const { Client } = require('ssh2')
const { execFile } = require('node:child_process')
const { promisify } = require('node:util')
const { readFile } = require('node:fs/promises')
const { join, posix } = require('node:path')
const { homedir } = require('node:os')
const { randomUUID, createHash } = require('node:crypto')
const { isUtf8 } = require('node:buffer')
const { validateServer } = require('./store.cjs')
const { validateKeyPath } = require('./ssh.cjs')
const exec = promisify(execFile)
function trustedKeys(output) {
  const keys = new Set(), revoked = new Set()
  for (const line of output.split(/\r?\n/)) {
    const parts = line.trim().split(/\s+/)
    if (!line.trim() || line.startsWith('#')) continue
    if (parts[0] === '@revoked') revoked.add(parts[3])
    else if (!parts[0].startsWith('@') && parts.length >= 3) keys.add(parts[2])
  }
  return key => keys.has(key.toString('base64')) && !revoked.has(key.toString('base64'))
}
function remotePath(value) {
  if (typeof value !== 'string' || !value.startsWith('/') || value.length > 4096 || /[\0\r\n]/.test(value)) throw new Error('请输入服务器绝对路径')
  return posix.normalize(value)
}
function dimensions(cols, rows) {
  if (![cols, rows].every(n => Number.isInteger(n) && n >= 2 && n <= 500)) throw new Error('终端尺寸无效')
}
const call = (obj, method, ...args) => new Promise((resolve, reject) => obj[method](...args, (error, value) => error ? reject(error) : resolve(value)))
const textLimit = 256 * 1024
const utf8BOM = Buffer.from([0xef, 0xbb, 0xbf])
const revisionOf = bytes => createHash('sha256').update(bytes).digest('hex')

async function textSnapshot(sftp, path) {
  const attrs = await call(sftp, 'lstat', path)
  const link = attrs.isSymbolicLink()
  const file = link ? await call(sftp, 'stat', path) : attrs
  if (!file.isFile()) throw new Error('仅支持预览普通文件')

  const chunks = []
  for await (const chunk of sftp.createReadStream(path, { start: 0, end: textLimit })) chunks.push(chunk)
  const bytes = Buffer.concat(chunks)
  if (bytes.includes(0)) throw new Error('二进制文件请下载后查看')
  const truncated = bytes.length > textLimit || file.size > textLimit
  const bom = bytes.subarray(0, utf8BOM.length).equals(utf8BOM)
  const text = bytes.subarray(bom ? utf8BOM.length : 0, textLimit).toString('utf8')
  let editReason = ''
  if (truncated) editReason = '超过 256 KiB 的文件仅支持预览'
  else if (link) editReason = '符号链接仅支持预览，请打开目标文件编辑'
  else if (!isUtf8(bytes)) editReason = '仅支持编辑 UTF-8 文本'
  const revision = editReason ? null : revisionOf(bytes)
  return { attrs, bom, preview: { text, truncated, revision, editReason } }
}

function checkRevision(snapshot, revision) {
  if (snapshot.preview.editReason) throw new Error(snapshot.preview.editReason)
  if (snapshot.preview.revision !== revision) throw new Error('服务器文件已更改，请重新打开后再编辑')
}

async function replaceFile(sftp, temp, path) {
  try {
    await call(sftp, 'ext_openssh_rename', temp, path)
  } catch (error) {
    if (error.code !== 8 && error.message !== 'Server does not support this extended request') throw error
    // Some SFTP servers support replacement through their ordinary rename operation.
    try { await call(sftp, 'rename', temp, path) }
    catch (cause) { throw new Error(`服务器无法替换原文件，请检查目录权限和 SFTP 重命名支持（${cause.message}）`) }
  }
}

async function saveText(sftp, path, text, revision) {
  const original = await textSnapshot(sftp, path)
  checkRevision(original, revision)
  const bytes = Buffer.from(text, 'utf8')
  const data = original.bom ? Buffer.concat([utf8BOM, bytes]) : bytes
  if (data.length > textLimit) throw new Error('保存的文件不能超过 256 KiB')

  // Directory write access alone must not authorize replacing a read-only file.
  const writable = await call(sftp, 'open', path, 'r+')
  await call(sftp, 'close', writable)
  const temp = posix.join(posix.dirname(path), `.serverloom-${randomUUID()}.tmp`)
  const handle = await call(sftp, 'open', temp, 'wx', 0o600)
  try {
    let staged
    try {
      await call(sftp, 'write', handle, data, 0, data.length, 0)
      staged = await call(sftp, 'fstat', handle)
      if (staged.size !== data.length) throw new Error('文件未完整写入，请重试')
      const { uid, gid, mode } = original.attrs
      if (staged.uid !== uid || staged.gid !== gid) await call(sftp, 'fchown', handle, uid, gid)
      await call(sftp, 'fchmod', handle, mode & 0o7777)
      staged = await call(sftp, 'fstat', handle)
      if (staged.uid !== uid || staged.gid !== gid || (staged.mode & 0o7777) !== (mode & 0o7777)) {
        throw new Error('无法保留原文件的所有者或权限，已取消保存')
      }
    } finally { await call(sftp, 'close', handle) }

    const current = await textSnapshot(sftp, path)
    checkRevision(current, revision)
    if (['uid', 'gid', 'mode'].some(key => original.attrs[key] !== current.attrs[key])) throw new Error('服务器文件权限已更改，请重新打开后再编辑')
    await replaceFile(sftp, temp, path)
    return { revision: revisionOf(data), size: data.length, modified: staged.mtime * 1000 }
  } catch (error) {
    try { await call(sftp, 'unlink', temp) }
    catch { throw new Error(`${error.message}；请重新打开文件核实保存状态，并检查临时文件 ${temp}`) }
    throw error
  }
}

class Workbench {
  constructor(store, emit) { this.store = store; this.emit = emit; this.sessions = new Map(); this.savingFiles = new Set() }
  async open(serverId, kind, cols = 80, rows = 24, quiet = false) {
    if (!['ssh', 'files'].includes(kind)) throw new Error('工具类型无效')
    dimensions(cols, rows)
    if (this.sessions.size >= 12) throw new Error('最多同时打开 12 个 SSH / 文件连接')
    const stored = (await this.store.read()).servers.find(s => s.id === serverId)
    if (!stored) throw new Error('服务器不存在')
    const server = validateServer(stored)
    if (server.configStatus !== 'configured') throw new Error('请先补全服务器连接配置')
    const host = server.host.replace(/^\[|\]$/g, '')
    const target = server.port === 22 ? host : `[${host}]:${server.port}`
    const keygen = process.platform === 'win32' ? join(process.env.SystemRoot || 'C:\\Windows', 'System32/OpenSSH/ssh-keygen.exe') : '/usr/bin/ssh-keygen'
    let known
    try { known = (await exec(keygen, ['-F', target, '-f', server.knownHostsPath || join(homedir(), '.ssh/known_hosts')], { windowsHide: true, timeout: 5000 })).stdout }
    catch { throw new Error('未找到已信任主机指纹，请先在系统 SSH 核实一次') }
    const auth = server.authType === 'privateKey' ? { privateKey: await readFile(await validateKeyPath(server.privateKeyPath)) } : { agent: process.env.SSH_AUTH_SOCK || (process.platform === 'win32' ? '\\\\.\\pipe\\openssh-ssh-agent' : undefined) }
    const client = new Client(), id = randomUUID(), session = { id, client, server, kind }
    this.sessions.set(id, session)
    const notify = (type, value) => this.emit({ method: 'workbench/event', params: { id, type, ...value } })
    try {
      await new Promise((resolve, reject) => {
        client.once('ready', resolve)
        client.on('error', error => { reject(error); notify('error', { message: error.message }); this.close(id) })
        client.on('close', () => { this.sessions.delete(id); reject(new Error('SSH 连接已关闭')); notify('closed', {}) })
        client.connect({ host, port: server.port, username: server.user, ...auth, hostVerifier: trustedKeys(known), readyTimeout: 10000, keepaliveInterval: 15000, keepaliveCountMax: 3 })
      })
      if (kind === 'ssh') {
        session.stream = await call(client, 'shell', { term: 'xterm-256color', cols, rows })
        session.stream.setEncoding('utf8')
        session.stream.on('data', data => notify('data', { data }))
        session.stream.on('error', error => { notify('error', { message: error.message }); this.close(id) })
        session.stream.on('close', () => this.close(id))
        // Data can arrive before IPC open resolves; renderer subscribes before opening.
      } else session.sftp = await call(client, 'sftp')
      if (!quiet) await this.store.record({ kind: 'connection', title: kind === 'ssh' ? '打开 SSH 终端' : '打开文件管理器', detail: `${server.name} · ${server.user}@${host}:${server.port}` })
      return { id, server: { id: server.id, name: server.name, host, user: server.user }, home: kind === 'files' ? await call(session.sftp, 'realpath', '.') : undefined }
    } catch (error) { this.close(id); throw error }
  }
  get(id, kind) { const s = this.sessions.get(id); if (!s || (kind && s.kind !== kind)) throw new Error('连接已关闭，请重新连接'); return s }
  input(id, data) { if (typeof data !== 'string' || data.length > 65536) throw new Error('终端输入过长'); this.get(id, 'ssh').stream.write(data) }
  resize(id, cols, rows) { dimensions(cols, rows); this.get(id, 'ssh').stream.setWindow(rows, cols, 0, 0) }
  close(id) { const s = this.sessions.get(id); if (s) { this.sessions.delete(id); s.stream?.close(); s.client.end(); s.client.destroy() } }
  closeAll() { for (const id of this.sessions.keys()) this.close(id) }
  async command(id, command, input = '', timeoutMs = 15000) {
    const client = this.get(id, 'files').client
    return new Promise((resolve, reject) => {
      let stream, settled = false, bytes = 0, stdout = '', stderr = ''
      const finish = (error, value) => { if (settled) return; settled = true; clearTimeout(timer); stream?.close(); error ? reject(error) : resolve(value) }
      const timer = setTimeout(() => finish(new Error('SSH 查询超时；远端后台采集不受影响')), timeoutMs)
      client.exec(command, (error, channel) => {
        if (error) return finish(error)
        stream = channel
        if (settled) { stream.close(); return }
        channel.setEncoding('utf8'); channel.stderr.setEncoding('utf8')
        const append = (chunk, err) => { bytes += Buffer.byteLength(chunk); if (bytes > 262144) return finish(new Error('查询结果超过上限，请缩小时间范围')); if (err) stderr += chunk; else stdout += chunk }
        channel.on('data', chunk => append(chunk, false)); channel.stderr.on('data', chunk => append(chunk, true))
        channel.on('error', error => finish(error))
        channel.on('close', code => finish(null, { code, stdout, stderr }))
        channel.end(input)
      })
    })
  }
  async list(id, path) {
    const sftp = this.get(id, 'files').sftp, actual = await call(sftp, 'realpath', remotePath(path))
    const entries = await call(sftp, 'readdir', actual)
    return { path: actual, truncated: entries.length > 2000, entries: entries.slice(0, 2000).map(e => ({ name: e.filename, directory: e.attrs.isDirectory(), link: e.attrs.isSymbolicLink(), size: e.attrs.size, modified: e.attrs.mtime * 1000, mode: (e.attrs.mode & 0o777).toString(8) })).sort((a, b) => Number(b.directory) - Number(a.directory) || a.name.localeCompare(b.name)) }
  }
  async preview(id, path) {
    return (await textSnapshot(this.get(id, 'files').sftp, remotePath(path))).preview
  }
  async save(id, path, text, revision) {
    const { sftp, server } = this.get(id, 'files')
    const target = remotePath(path)
    if (typeof revision !== 'string' || !/^[a-f0-9]{64}$/.test(revision)) throw new Error('请先打开完整的文本文件')
    if (typeof text !== 'string' || text.includes('\0') || !text.isWellFormed()) throw new Error('仅支持保存 UTF-8 文本')
    if (Buffer.byteLength(text) > textLimit) throw new Error('保存的文件不能超过 256 KiB')
    const parent = await call(sftp, 'realpath', posix.dirname(target))
    const actual = posix.join(remotePath(parent), posix.basename(target))
    const key = JSON.stringify([server.host, server.port, actual])
    if (this.savingFiles.has(key)) throw new Error('此文件正在保存，请稍后重试')
    this.savingFiles.add(key)
    try {
      const saved = await saveText(sftp, actual, text, revision)
      await this.store.record({ kind: 'command', title: '编辑文件', detail: `${server.name} · ${target}` })
        .catch(error => this.emit({ method: 'runtime/storageError', params: { message: error.message } }))
      return saved
    } finally { this.savingFiles.delete(key) }
  }
  async transfer(id, remote, local, upload) {
    const session = this.get(id, 'files'), target = remotePath(remote)
    // Upload uses exclusive creation: no silent overwrite of a remote file.
    if (upload) {
      const { createReadStream } = require('node:fs'), { pipeline } = require('node:stream/promises')
      await pipeline(createReadStream(local), session.sftp.createWriteStream(target, { flags: 'wx' }))
    } else await call(session.sftp, 'fastGet', target, local)
    await this.store.record({ kind: 'command', title: upload ? '上传文件' : '下载文件', detail: `${session.server.name} · ${target}` })
  }
}
module.exports = { Workbench, trustedKeys, remotePath, dimensions }
