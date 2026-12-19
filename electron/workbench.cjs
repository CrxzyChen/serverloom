const { FileReviews, digest } = require('./file-review.cjs')
const { Client } = require('ssh2')
const { execFile } = require('node:child_process')
const { promisify } = require('node:util')
const { readFile } = require('node:fs/promises')
const { join, posix } = require('node:path')
const { homedir } = require('node:os')
const { randomUUID, createHash } = require('node:crypto')
const { isUtf8 } = require('node:buffer')
const { validateServer, connectionVersion, checkConnectionVersion, pinTarget } = require('./store.cjs')
const { validateKeyPath, checkRevocation } = require('./ssh.cjs')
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
const { call, closeChannel, ensureAbsent, downloadFile, uploadFile, setDeadline } = require('./file-transfer.cjs')
const { readTextBytes } = require('./file-read.cjs')
const { backupText } = require('./file-backups.cjs')
const { validName, managedName, itemPath, checkParent } = require('./file-tree.cjs')
const { movedHistory } = require('./file-history.cjs')
function entryOf(name, attrs) {
  if (!validName(name)) throw new Error('服务器返回无效文件名')
  return { name, directory: attrs.isDirectory(), link: attrs.isSymbolicLink(), size: attrs.size, modified: attrs.mtime * 1000, mode: (attrs.mode & 0o7777).toString(8).padStart(3,'0'), uid:attrs.uid, gid:attrs.gid }
}
const textLimit = 256 * 1024
const utf8BOM = Buffer.from([0xef, 0xbb, 0xbf])
const revisionOf = (bytes, binding) => createHash('sha256').update(binding).update(bytes).digest('hex')
const fileBinding = (server, path) => JSON.stringify([connectionVersion(server), path])

async function textSnapshot(sftp, path, binding) {
  const attrs = await call(sftp, 'lstat', path)
  const link = attrs.isSymbolicLink()
  const file = link ? await call(sftp, 'stat', path) : attrs
  if (!file.isFile()) throw new Error('仅支持预览普通文件')

  const { bytes, complete } = await readTextBytes(sftp, path, file, textLimit)
  if (bytes.includes(0)) throw new Error('二进制文件请下载后查看')
  const tooLarge = bytes.length > textLimit || file.size > textLimit
  const truncated = tooLarge || !complete
  const bom = bytes.subarray(0, utf8BOM.length).equals(utf8BOM)
  const text = bytes.subarray(bom ? utf8BOM.length : 0, textLimit).toString('utf8')
  let editReason = ''
  if (tooLarge) editReason = '超过 256 KiB 的文件仅支持预览'
  else if (!complete) editReason = '文件读取不完整或读取期间已变化，请重新读取后再编辑'
  else if (link) editReason = '符号链接仅支持预览，请打开目标文件编辑'
  else if (!isUtf8(bytes)) editReason = '仅支持编辑 UTF-8 文本'
  const revision = editReason ? null : revisionOf(bytes, binding)
  return { attrs, bom, bytes, preview: { text, truncated, revision, editReason } }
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

async function saveText(sftp, path, text, revision, binding, checkTarget, archive, trace) {
  const original = await textSnapshot(sftp, path, binding)
  checkRevision(original, revision)
  const bytes = Buffer.from(text, 'utf8')
  const data = original.bom ? Buffer.concat([utf8BOM, bytes]) : bytes
  if (data.length > textLimit) throw new Error('保存的文件不能超过 256 KiB')

  // Directory write access alone must not authorize replacing a read-only file.
  const writable = await call(sftp, 'open', path, 'r+')
  await call(sftp, 'close', writable)
  const backup = archive ? await archive(original.bytes) : undefined
  await checkTarget()
  const temp = posix.join(posix.dirname(path), `.serverloom-${randomUUID()}.tmp`)
  Object.assign(trace,{stage:temp,expected:digest(data),original:digest(original.bytes),size:data.length})
  const handle = await call(sftp, 'open', temp, 'wx', 0o600)
  try {
    let staged
    try {
      const created = await call(sftp, 'fstat', handle)
      if (!created.isFile() || created.size !== 0 || (created.mode & 0o7777) !== 0o600)
        throw new Error('无法确认暂存文件私有权限，已取消保存')
      if (data.length) await call(sftp, 'write', handle, data, 0, data.length, 0)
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

    await checkTarget()
    const written = await textSnapshot(sftp, temp, binding)
    if (!written.preview.revision || !written.bytes.equals(data))
      throw new Error('暂存内容与草稿不一致，未替换原文件')
    const current = await textSnapshot(sftp, path, binding)
    checkRevision(current, revision)
    if (['uid', 'gid', 'mode'].some(key => original.attrs[key] !== current.attrs[key])) throw new Error('服务器文件权限已更改，请重新打开后再编辑')
    await checkTarget()
    trace.committing=true
    await replaceFile(sftp, temp, path)
    return { revision: revisionOf(data, binding), size: data.length, modified: staged.mtime * 1000, backup }
  } catch (error) {
    try { await checkParent(sftp,temp); await call(sftp, 'unlink', temp) }
    catch { throw new Error(`${error.message}；请重新打开文件核实保存状态，并检查临时文件 ${temp}`) }
    throw error
  }
}

class Workbench {
  constructor(store, emit) { this.store = store; this.emit = emit; this.sessions = new Map(); this.savingFiles = new Set(); this.reviews=new FileReviews(this) }
  get available() { return Math.max(0, 12 - this.sessions.size) }
  async open(serverId, kind, cols = 80, rows = 24, quiet = false, expectedVersion, options = {}) {
    if (!['ssh', 'files'].includes(kind)) throw new Error('工具类型无效')
    dimensions(cols, rows)
    const { signal, requestId } = options
    signal?.throwIfAborted()
    if (requestId !== undefined && (typeof requestId !== 'string' || !/^[a-zA-Z0-9_-]{1,80}$/.test(requestId))) throw new Error('无效的连接请求')
    if (requestId && [...this.sessions.values()].some(s => s.requestId === requestId)) throw new Error('连接请求重复')
    if (!this.available) throw new Error('最多同时打开 12 个 SSH / 文件连接，请关闭闲置标签后重试')
    // Reserve before the very first await, including key lookup and handshake.
    const id = randomUUID(), slot = { id, kind, requestId, opening: true }
    this.sessions.set(id, slot)
    const abort = () => this.close(id)
    signal?.addEventListener('abort', abort, { once: true })
    try {
      const result = await this.connect(slot, serverId, cols, rows, quiet, expectedVersion, options)
      signal?.throwIfAborted()
      this.get(id)
      slot.opening = false
      return result
    } catch (error) {
      this.close(id)
      signal?.throwIfAborted()
      throw error
    } finally { signal?.removeEventListener('abort', abort) }
  }
  cancelOpen(requestId) {
    if (!requestId) return
    for (const slot of this.sessions.values()) {
      if (slot.requestId === requestId && slot.opening) this.close(slot.id)
    }
  }
  async connect(session, serverId, cols, rows, quiet, expectedVersion, { signal, execOnly = false, probe = false }) {
    const { id, kind, requestId } = session
    const stored = (await this.store.read()).servers.find(s => s.id === serverId)
    this.get(id)
    if (!stored) throw new Error('服务器不存在')
    if (expectedVersion !== undefined) checkConnectionVersion(stored, expectedVersion)
    const server = validateServer(stored)
    server.authorizationId = stored.authorizationId || ''
    if (server.configStatus !== 'configured') throw new Error('请先补全服务器连接配置')
    const host = server.host.replace(/^\[|\]$/g, '')
    const target = server.port === 22 ? host : `[${host}]:${server.port}`
    const keygen = process.platform === 'win32' ? join(process.env.SystemRoot || 'C:\\Windows', 'System32/OpenSSH/ssh-keygen.exe') : '/usr/bin/ssh-keygen'
    let known
    try { known = (await exec(keygen, ['-F', target, '-f', server.knownHostsPath || join(homedir(), '.ssh/known_hosts')], { windowsHide: true, timeout: 5000, signal })).stdout }
    catch { throw new Error('未找到可信主机指纹，请到概览的分项诊断中核对主机指纹') }
    await checkRevocation(server)
    const auth = server.authType === 'privateKey' ? { privateKey: await readFile(await validateKeyPath(server.privateKeyPath)) } : { agent: process.env.SSH_AUTH_SOCK || (process.platform === 'win32' ? '\\\\.\\pipe\\openssh-ssh-agent' : undefined) }
    const version = connectionVersion(stored)
    signal?.throwIfAborted()
    this.get(id)
    const client = new Client()
    Object.assign(session, { client, server, version, authorizationId:stored.authorizationId || '' })
    const notify = (type, value) => {
      if (!quiet) this.emit({ method: 'workbench/event', params: { id, requestId, type, ...value } })
    }
    try {
      await new Promise((resolve, reject) => {
        client.once('ready', resolve)
        client.on('error', error => { reject(error); notify('error', { message: error.message }); this.close(id) })
        client.on('close', () => { session.wakeTransfer?.(); closeChannel(session.sftp); this.sessions.delete(id); reject(new Error('SSH 连接已关闭')); notify('closed', {}) })
        client.connect({ host, port: server.port, username: server.user, ...auth, hostVerifier: trustedKeys(known), readyTimeout: 10000, keepaliveInterval: 15000, keepaliveCountMax: 3 })
      })
      this.get(id)
      if (kind === 'ssh') {
        session.stream = await call(client, 'shell', { term: 'xterm-256color', cols, rows })
        session.stream.setEncoding('utf8')
        session.stream.on('data', data => { if (!probe) notify('data', { data }) })
        session.stream.on('error', error => { notify('error', { message: error.message }); this.close(id) })
        session.stream.on('close', () => this.close(id))
        // Data can arrive before IPC open resolves; renderer subscribes before opening.
      } else if (!execOnly) {
        session.sftp = await call(client, 'sftp')
        setDeadline(session.sftp, () => {
          notify('error', { message: 'SFTP 请求超时，已关闭此文件连接，请重新连接核对结果' })
          this.close(id)
        })
        session.sftp.on('error', error => { notify('error', { message: error.message }); this.close(id) })
        session.sftp.on('close', () => this.close(id))
      }
      if (!quiet) {
        try { await this.store.record({ kind: 'connection', activity:kind==='ssh'?'terminal':'files', targets:[pinTarget(stored)], title: kind === 'ssh' ? '打开 SSH 终端' : '打开文件管理器', detail: `${server.name} · ${server.user}@${host}:${server.port}` }) }
        catch (error) { this.emit({ method: 'runtime/storageError', params: { message: error.message } }) }
      }
      await this.verifyTarget(id)
      const uploadSupported = session.sftp ? session.sftp._extensions?.['hardlink@openssh.com']==='1' && typeof session.sftp.ext_openssh_hardlink==='function' : undefined
      return { id, uploadSupported, server: { id: server.id, name: server.name, host, port: server.port, user: server.user, connectionVersion: version }, home: session.sftp ? await call(session.sftp, 'realpath', '.') : undefined }
    } catch (error) { this.close(id); throw error }
  }
  get(id, kind) { const s = this.sessions.get(id); if (!s || (kind && s.kind !== kind)) throw new Error('连接已关闭，请重新连接'); return s }
  async verifyTarget(id) {
    const session = this.get(id)
    if (session.version !== undefined) {
      const stored = (await this.store.read()).servers.find(s => s.id === session.server.id)
      checkConnectionVersion(stored, session.version)
      if (session.authorizationId!==undefined && session.authorizationId!==(stored.authorizationId||'')) throw new Error('服务器连接配置已变化，请重新连接')
      if (this.sessions.get(id) !== session) throw new Error('连接已关闭，请重新连接')
    }
  }
  input(id, data) { if (typeof data !== 'string' || data.length > 65536) throw new Error('终端输入过长'); this.get(id, 'ssh').stream.write(data) }
  resize(id, cols, rows) { dimensions(cols, rows); this.get(id, 'ssh').stream.setWindow(rows, cols, 0, 0) }
  close(id) {
    const s = this.sessions.get(id)
    if (!s) return
    this.sessions.delete(id)
    s.wakeTransfer?.()
    closeChannel(s.sftp)
    s.stream?.close()
    s.client?.end()
    s.client?.destroy()
  }
  inventoryChanged(servers) {
    // Drop live streams immediately on any committed change, even if the
    // renderer has not received the updated inventory or the edit is undone.
    for(const [id,session] of this.sessions) {
      if(!session.version||!session.server?.id)continue
      const current=servers.find(s=>s.id===session.server.id)
      if(current&&connectionVersion(current)===session.version&&
        (session.authorizationId===undefined||session.authorizationId===(current.authorizationId||'')))continue
      try { this.close(id) } catch { this.sessions.delete(id) }
    }
  }
  closeAll() { for (const id of this.sessions.keys()) this.close(id) }
  async command(id, command, input = '', timeoutMs = 15000) {
    const client = this.get(id, 'files').client
    return new Promise((resolve, reject) => {
      let stream, settled = false, bytes = 0, stdout = '', stderr = ''
      const finish = (error, value) => { if (settled) return; settled = true; clearTimeout(timer); stream?.close(); error ? reject(error) : resolve(value) }
      const timer = setTimeout(() => finish(Object.assign(new Error('SSH 查询超时；远端后台采集不受影响'), { code: 'SSH_COMMAND_TIMEOUT' })), timeoutMs)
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
  invalidateFiles(id) {
    const source = this.sessions.get(id)
    for (const s of this.sessions.values()) {
      if (s.kind === 'files' && (!source || s.server?.id === source.server?.id)) s.listing = undefined
    }
  }
  async list(id, path, options = {}) {
    const { offset = 0, limit = 2000, search = '', hidden = true, sort = 'name', descending = false, revision } = options
    if (!Number.isSafeInteger(offset) || offset < 0 || !Number.isInteger(limit) || limit < 1 || limit > 2000 ||
        typeof search !== 'string' || search.length > 255 || !['name', 'size', 'modified'].includes(sort)) throw new Error('文件列表参数无效')
    const session = this.get(id, 'files'), {sftp} = session
    const requested = remotePath(path)
    const key = JSON.stringify([search,hidden,sort,descending])
    const page = snapshot => ({
      path:snapshot.path, skipped:snapshot.skipped, total:snapshot.entries.length, revision:snapshot.revision,
      truncated:snapshot.entries.length > offset + limit, entries:snapshot.entries.slice(offset, offset + limit)
    })
    const cached = session.listing
    if (offset && cached && cached.until > Date.now() && cached.path === requested &&
        cached.key === key && cached.revision === revision) return page(cached)
    const actual = remotePath(await call(sftp, 'realpath', requested))
    const entries = await call(sftp, 'readdir', actual)
    const query = search.toLowerCase()
    const matching = [], seen = new Set()
    let skipped = 0
    for (const {filename,attrs} of entries) {
      if (filename === '.' || filename === '..' || managedName(filename)) continue
      if (!validName(filename) || seen.has(filename)) { skipped++; continue }
      if ((!hidden && filename.startsWith('.')) || !filename.toLowerCase().includes(query)) continue
      seen.add(filename)
      matching.push(entryOf(filename, attrs))
    }
    const direction = descending ? -1 : 1
    matching.sort((a, b) => Number(b.directory) - Number(a.directory) ||
      direction * ((sort === 'name' ? 0 : a[sort] - b[sort]) || a.name.localeCompare(b.name) || (a.name < b.name ? -1 : a.name > b.name ? 1 : 0)))
    const hash = createHash('sha256').update(key).update(actual)
    for (const item of matching) hash.update(JSON.stringify(item))
    const stamp = hash.digest('hex')
    if (offset && revision !== stamp) throw new Error('目录内容已变化，请先刷新目录')
    const snapshot = { path:actual, skipped, entries:matching, revision:stamp, key, until:Date.now()+30000 }
    session.listing = matching.length > limit && matching.length <= 50000 ? snapshot : undefined
    return page(snapshot)
  }
  async stat(id, path) {
    const target = remotePath(path), sftp = this.get(id, 'files').sftp
    return entryOf(posix.basename(target), await call(sftp, 'lstat', target))
  }
  async audit(title, server, target) {
    try { await this.store.record({ kind: 'command', activity:'file', targets:[pinTarget(server)], title, detail: server.name + ' · ' + target }) }
    catch (error) {
      this.emit({ method: 'runtime/storageError', params: { message: error.message } })
      return '操作已完成，但记录未保存'
    }
  }
  async changeFile(id, action, path, destination) {
    const session = this.get(id, 'files')
    const { sftp, server } = session
    const target = remotePath(path)
    if (target === '/' || target.endsWith('/') || !['file', 'directory', 'move'].includes(action)) throw new Error('文件操作或路径无效')
    await this.verifyTarget(id)
    const to = action === 'move' ? remotePath(destination) : target
    if (to === '/' || to.endsWith('/')) throw new Error('目标必须包含完整名称')
    itemPath(target)
    itemPath(to)
    await checkParent(sftp,to)
    if (action==='move') {
      if (to.startsWith(target+'/')) throw new Error('不能将目录移入自身')
      await checkParent(sftp,target)
    }
    await ensureAbsent(sftp, to)
    await this.verifyTarget(id)
    if (action === 'file') {
      const handle = await call(sftp, 'open', to, 'wx', 0o600)
      await call(sftp, 'close', handle)
    } else if (action === 'directory') {
      await call(sftp, 'mkdir', to, { mode: 0o700 })
    } else {
      // The ordinary SFTP v3 rename rejects occupied targets. Never request POSIX replacement.
      await call(sftp, 'rename', target, to)
    }
    this.invalidateFiles(id)
    const history = action==='move' ? await movedHistory(this.store,session,target,to) : ''
    const title = { file: '新建文件', directory: '新建目录', move: '移动或重命名' }[action]
    const warning = await this.audit(title, server, action === 'move' ? target + ' → ' + to : to)
    return { path: to, completed: true, warning:[history,warning].filter(Boolean).join('。') }
  }
  async preview(id, path) {
    const {server, sftp} = this.get(id, 'files')
    const target = remotePath(path)
    const review=this.reviews.pendingSave(this.get(id,'files'),target)
    const preview=(await textSnapshot(sftp, target, fileBinding(server, target))).preview
    if(review&&preview.revision){
      await this.verifyTarget(id)
      review.reopened=true
    }
    return preview
  }
  async save(id, path, text, revision, backup = false) {
    const { sftp, server } = this.get(id, 'files')
    const target = remotePath(path)
    if (typeof revision !== 'string' || !/^[a-f0-9]{64}$/.test(revision)) throw new Error('请先打开完整的文本文件')
    if (typeof text !== 'string' || text.includes('\0') || !text.isWellFormed()) throw new Error('仅支持保存 UTF-8 文本')
    if (Buffer.byteLength(text) > textLimit) throw new Error('保存的文件不能超过 256 KiB')
    await this.verifyTarget(id)
    const parent = await call(sftp, 'realpath', posix.dirname(target))
    const actual = posix.join(remotePath(parent), posix.basename(target))
    if (actual.split('/').some(managedName)) throw new Error('请使用专用入口读取回收项或备份')
    if (actual !== target) throw new Error('文件父目录已变化，请重新打开文件')
    const key = JSON.stringify([server.host, server.port, actual])
    if (this.savingFiles.has(key)) throw new Error('此文件正在保存，请稍后重试')
    const session=this.get(id,'files'), trace={}
    if(this.reviews.pendingSave(session,target))throw new Error('上次保存结果尚未核对，请重新读取文件或到传输中心只读核对保存结果')
    this.savingFiles.add(key)
    try {
      const saved = await saveText(sftp, actual, text, revision, fileBinding(server, target),
        async () => { await this.verifyTarget(id); await checkParent(sftp,actual) },
        backup===true ? bytes=>backupText(this,id,actual,bytes) : null, trace)
      this.invalidateFiles(id)
      await this.store.record({ kind: 'command', activity:'file', targets:[pinTarget(server)], title: '编辑文件', detail: `${server.name} · ${target}` })
        .catch(error => this.emit({ method: 'runtime/storageError', params: { message: error.message } }))
      return saved
    } catch(error) {
      if (trace.stage && (trace.committing || !this.sessions.has(id) || error.message.includes(trace.stage))) {
        this.reviews.add(session,'save',target,null,trace)
        throw new Error(error.message+'。可在传输中心只读核对保存结果')
      }
      throw error
    } finally { this.savingFiles.delete(key) }
  }
  async transfer(id, remote, local, upload, options = {}) {
    const session = this.get(id, 'files'), target = remotePath(remote)
    if (target.split('/').some(managedName)) throw new Error('请勿传输暂存文件、备份或回收项')
    const verify = async () => { await this.verifyTarget(id); await checkParent(session.sftp,target) }
    await verify()
    const run = upload ? uploadFile : downloadFile
    const trace={},point=options.point||{},kind=upload?'upload':'download'
    let warning
    try {
      warning = await run(session.sftp, target, local, {
        progress: () => {}, ...options, verify, trace, point
      })
    } catch(error) {
      if(trace.stage && (trace.committing || !this.sessions.has(id) || error.message.includes(trace.stage))){
        const review=this.reviews.add(session,kind,target,local,trace)
        if(trace.committing && review) {
          point.review=review
          throw new Error(error.message+'。提交结果不确定，请先到传输中心核对结果')
        }
      }
      throw error
    }
    if(warning) this.reviews.add(session,kind,target,local,trace)
    if (upload) this.invalidateFiles(id)
    const audit = await this.audit(upload ? '上传文件' : '下载文件', session.server, target)
    return { completed: true, warning: [warning, audit].filter(Boolean).join('。') }
  }
}
module.exports = { Workbench, trustedKeys, remotePath, dimensions }
