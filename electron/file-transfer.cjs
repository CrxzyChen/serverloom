const fs = require('node:fs/promises')
const { randomUUID, createHash } = require('node:crypto')
const { dirname, join, posix } = require('node:path')

// ssh2 cannot reply to requests sent after the SFTP channel has closed.
// Reject those as well as outstanding operations, including cleanup calls.
const channels = new WeakMap()
const deadlines = new WeakMap()
function setDeadline(channel, onTimeout, ms = 30000) {
  deadlines.set(channel, { onTimeout, ms })
}
function requireUploadSupport(sftp) {
  // ssh2 1.17 checks this negotiated extension before issuing a hard-link request.
  // An advertised capability is necessary, but does not imply directory permission.
  if (sftp && (typeof sftp.ext_openssh_hardlink !== 'function' ||
    (sftp._extensions && sftp._extensions['hardlink@openssh.com'] !== '1'))) {
    throw new Error('服务器不支持安全提交上传所需的 SFTP 硬链接扩展，未传输文件')
  }
}
function closeChannel(channel) {
  if (!channel) return
  const state = channels.get(channel)
  channels.set(channel, null)
  if (state) for (const stop of state) stop()
}
function call(object, method, ...args) {
  return new Promise((resolve, reject) => {
    if (!channels.has(object)) {
      channels.set(object, new Set())
      object.once?.('end', () => closeChannel(object))
      object.once?.('close', () => closeChannel(object))
    }
    const pending = channels.get(object)
    let timer
    const disconnected = () => { clearTimeout(timer); reject(new Error('连接已关闭，请重新连接')) }
    if (!pending || object.readable === false) return disconnected()
    pending.add(disconnected)
    const deadline = deadlines.get(object)
    if (deadline) timer = setTimeout(() => {
      pending.delete(disconnected)
      reject(new Error('文件操作超时，已断开本次连接。如正在写入，请重连核对结果'))
      closeChannel(object)
      deadline.onTimeout()
    }, deadline.ms)
    const done = (error, value) => {
      clearTimeout(timer)
      pending.delete(disconnected)
      if (error) reject(error)
      else resolve(value)
    }
    try { object[method](...args, done) }
    catch (error) { done(error) }
  })
}

async function ensureAbsent(sftp, path) {
  try { await call(sftp, 'lstat', path) }
  catch (error) {
    if (error.code === 2 || error.code === 'ENOENT') return
    throw error
  }
  throw new Error('EEXIST 同名文件或目录已存在，请改名后再试')
}

function statVersion(stat) {
  // Windows path stat can return dev=0 while fstat returns a volume serial
  // for the very same file. Identity and metadata must compare consistently.
  const device = process.platform === 'win32' ? '' : stat.dev
  return [device, stat.ino, stat.birthtimeNs, stat.size, stat.mtimeNs, stat.ctimeNs, stat.mode].join('/')
}
async function sourceVersion(file) {
  return statVersion(await fs.stat(file, { bigint: true }))
}

async function localVersion(file) {
  let stat
  try { stat = await fs.lstat(file, { bigint: true }) }
  catch (error) { if (error.code === 'ENOENT') return null; throw error }
  if (!stat.isFile()) throw new Error('下载目标必须是普通文件，不能覆盖目录或链接')
  return statVersion(stat)
}

// Four positional writes may settle out of order. Only the continuous, acknowledged
// prefix is resumable. Wait for every outstanding write before closing either handle.
async function copyBlocks(size, read, write, signal, progress, options = {}) {
  if (!Number.isSafeInteger(size) || size < 0) throw new Error('无法确认文件大小')
  const { point, wait, hash = createHash('sha256') } = options
  const chunkSize = 64 * 1024
  let next = point?.offset || 0, done = next
  progress(done,size)
  async function worker(start) {
    const end = Math.min(start + chunkSize, size)
    const buf = Buffer.allocUnsafe(end - start)
    let position = start
    while (position < end) {
      signal?.throwIfAborted()
      const target = buf.subarray(position - start)
      const count = await read(target, target.length, position)
      if (!Number.isInteger(count) || count <= 0 || count > target.length) throw new Error('源文件未完整读取')
      signal?.throwIfAborted()
      await write(target, count, position)
      position += count
      done += count
      progress(done, size)
    }
    return buf
  }
  while (next < size) {
    if (wait) await wait()
    signal?.throwIfAborted()
    const pending = []
    for (let i = 0; i < 4 && next < size; i++, next += chunkSize) pending.push(worker(next))
    const states = await Promise.allSettled(pending)
    for (const result of states) {
      if (result.status === 'rejected') throw result.reason
      if (point) {
        hash.update(result.value)
        point.offset = (point.offset || 0) + result.value.length
        point.digest = hash.copy().digest('hex')
      }
    }
  }
  if (wait) await wait()
  signal?.throwIfAborted()
  if (done !== size) throw new Error('传输长度不匹配')
}

async function recheckPrefix(point, read, wait, signal) {
  const hash = createHash('sha256')
  const buf = Buffer.alloc(65536)
  for (let pos = 0; pos < point.offset;) {
    if (wait) await wait()
    signal?.throwIfAborted()
    const wanted = Math.min(buf.length,point.offset-pos)
    const count = await read(buf,wanted,pos)
    if (!Number.isInteger(count) || count < 1 || count > wanted) throw new Error('断点数据不完整，请重新选择文件')
    hash.update(buf.subarray(0,count))
    pos += count
  }
  if (hash.copy().digest('hex') !== point.digest) throw new Error('断点校验失败，暂存内容已变化，请重新选择文件')
  return hash
}

const signature = info => JSON.stringify([info.size,info.mtime,info.mode,info.uid,info.gid])
function keepPartial(options,owned,committing) {
  return owned && !committing && options.point?.offset > 0 && !options.signal?.aborted && options.disconnected?.()
}
function interrupted(point,stage) {
  point.stage = stage
  return new Error('已保留断点 ' + point.offset + ' 字节。暂存文件 ' + stage)
}

async function uploadFile(sftp, remote, local, options) {
  const { signal, progress, verify, version, point, wait } = options
  requireUploadSupport(sftp)
  const stage = point?.stage || posix.join(posix.dirname(remote), '.serverloom-' + randomUUID() + '.part')
  await ensureAbsent(sftp, remote)
  signal?.throwIfAborted()
  let owned = false, committing = false
  try {
    const source = await fs.open(local, 'r')
    try {
      const original = await source.stat({ bigint: true })
      if (!original.isFile()) throw new Error('仅支持上传普通文件')
      if (version !== undefined && version !== statVersion(original)) throw new Error('本地源文件已变化，请重新选择要上传的文件')
      const size = Number(original.size)
      if (point?.stage) {
        const file = await call(sftp,'lstat',stage)
        if (!file.isFile() || file.isSymbolicLink() || file.size < point.offset || file.size > size ||
            point.source !== statVersion(original)) throw new Error('上传断点与源文件不匹配，请重新选择')
      }
      if (point) point.source=statVersion(original)
      if(options.trace) Object.assign(options.trace,{stage,sourceVersion:statVersion(original),size})
      const handle = point?.stage ? await call(sftp,'open',stage,'r+') : await call(sftp, 'open', stage, 'wx', 0o600)
      owned = !point?.stage
      try {
        const check = async size => {
          const stat = await call(sftp, 'fstat', handle)
          if (!stat.isFile() || (stat.mode & 0o7777) !== 0o600) throw new Error('服务器未落实 0600 私有权限，已停止上传')
          if (size !== undefined && stat.size !== size) throw new Error('远端暂存文件长度不匹配')
        }
        await check(point?.stage ? undefined : 0)
        let hash
        if (point?.stage) {
          hash=await recheckPrefix(point,(buf,len,pos)=>call(sftp,'read',handle,buf,0,len,pos),wait,signal)
          owned=true
        }
        await copyBlocks(size,
          async (buf, length, pos) => (await source.read(buf, 0, length, pos)).bytesRead,
          (buf, length, pos) => call(sftp, 'write', handle, buf, 0, length, pos),
          signal, progress, {point,wait,hash})
        await check(size)
        if (statVersion(original) !== await sourceVersion(local)) throw new Error('本地文件在上传时发生变化')
      } finally { await call(sftp, 'close', handle) }
    } finally { await source.close() }
    await verify()
    await ensureAbsent(sftp, remote)
    signal?.throwIfAborted()
    // POSIX rename would overwrite a file created after the last lstat.
    committing = true
    if(options.trace) Object.assign(options.trace,{committing:true,expected:point?.digest || (options.trace.size===0?createHash('sha256').digest('hex'):null)})
    try {
      await call(sftp, 'ext_openssh_hardlink', stage, remote)
    } catch (error) {
      if (error.code === 8 || /does not support|is not a function/i.test(error.message)) {
        throw new Error('服务器不支持安全提交上传文件所需的 SFTP 硬链接扩展，已停止上传')
      }
      throw new Error('提交上传失败，请核对远端是否已有同名文件。' + error.message)
    }
  } catch (error) {
    if (keepPartial(options,owned,committing)) throw interrupted(point,stage)
    if (owned) {
      if (point) { point.offset=0; point.stage=null }
      try { await call(sftp, 'unlink', stage) }
      catch { throw new Error(error.message + '。请检查远端暂存文件 ' + stage) }
    }
    throw error
  }
  // The final name now exists. Failure to retire the staging link is a warning.
  try { await call(sftp, 'unlink', stage) }
  catch { return '上传已完成，请检查远端暂存文件 ' + stage }
}

async function downloadFile(sftp, remote, local, options) {
  const { signal, progress, verify, overwrite, version, point, wait } = options
  const before = point?.stage ? point.before : version === undefined ? await localVersion(local) : version
  if (before !== null && !overwrite) throw new Error('本地已存在同名文件，请另选目录或单独下载')
  const stage = point?.stage || join(dirname(local), '.serverloom-' + randomUUID() + '.part')
  signal?.throwIfAborted()
  let owned = false, committing = false
  try {
    const handle = await call(sftp, 'open', remote, 'r')
    try {
      const original = await call(sftp, 'fstat', handle)
      if (!original.isFile()) throw new Error('仅支持下载普通文件')
      if (options.remoteStamp && options.remoteStamp !== JSON.stringify(['file',original.size,original.mtime,original.mode,original.uid,original.gid]))
        throw new Error('原文件在确认后已变化，请重新选择')
      if (point?.source && point.source !== signature(original)) throw new Error('服务器文件已变化，请重新选择下载')
      if (point) { point.source=signature(original); point.before=before }
      if (point?.stage && (await localVersion(stage) !== point.localVersion || await localVersion(local) !== before))
        throw new Error('下载断点或本地目标已变化，请重新选择')
      if(options.trace) Object.assign(options.trace,{stage,before,size:original.size,
        sourceVersion:JSON.stringify(['file',original.size,original.mtime,original.mode,original.uid,original.gid])})
      const destination = await fs.open(stage, point?.stage ? 'r+' : 'wx', 0o600)
      owned = !point?.stage
      try {
        let hash
        if (point?.stage) {
          if (statVersion(await destination.stat({bigint:true})) !== point.localVersion) throw new Error('本地暂存文件已更改')
          hash=await recheckPrefix(point,async(buf,len,pos)=>(await destination.read(buf,0,len,pos)).bytesRead,wait,signal)
          // Re-read the boundary, but don't re-download the complete saved prefix.
          const tail=Math.min(point.offset,16384), pos=point.offset-tail
          const localTail=Buffer.alloc(tail), remoteTail=Buffer.alloc(tail)
          if ((await destination.read(localTail,0,tail,pos)).bytesRead!==tail) throw new Error('本地断点内容不完整')
          for (let read=0;read<tail;) {
            const count=await call(sftp,'read',handle,remoteTail,read,tail-read,pos+read)
            if (!Number.isInteger(count) || count<=0 || count>tail-read) throw new Error('远端断点内容不完整')
            read+=count
          }
          if (!localTail.equals(remoteTail)) throw new Error('远端断点内容已变化，请重新选择下载')
          owned=true
        }
        await copyBlocks(original.size,
          (buf, length, pos) => call(sftp, 'read', handle, buf, 0, length, pos),
          async (buf, length, pos) => {
            const { bytesWritten } = await destination.write(buf, 0, length, pos)
            if (bytesWritten !== length) throw new Error('写入不完整，请检查本地磁盘空间')
          }, signal, progress, {point,wait,hash})
        await destination.sync()
        if ((await destination.stat()).size !== original.size) throw new Error('下载长度不匹配')
        const current = await call(sftp, 'fstat', handle)
        if (original.size !== current.size || original.mtime !== current.mtime) throw new Error('服务器文件在下载时发生变化')
      } finally { await destination.close() }
    } finally { await call(sftp, 'close', handle) }
    await verify()
    if (await localVersion(local) !== before) throw new Error('本地目标已变化，请重新选择保存位置并确认')
    signal?.throwIfAborted()
    committing=true
    if(options.trace) Object.assign(options.trace,{committing:true,expected:point?.digest || (options.trace.size===0?createHash('sha256').digest('hex'):null)})
    if (before === null) await fs.link(stage, local)
    else { await fs.rename(stage, local); owned = false }
  } catch (error) {
    if (keepPartial(options,owned,committing)) {
      point.localVersion=await localVersion(stage)
      throw interrupted(point,stage)
    }
    if (owned) {
      if (point) { point.offset=0; point.stage=null }
      try { await fs.unlink(stage) }
      catch { throw new Error(error.message + '。请检查本地暂存文件 ' + stage) }
    }
    throw error
  }
  if (owned) {
    try { await fs.unlink(stage) }
    catch { return '下载已完成，请检查本地暂存文件 ' + stage }
  }
}

module.exports = { statVersion, uploadFile, downloadFile, copyBlocks, ensureAbsent, localVersion, sourceVersion, call, closeChannel, setDeadline, requireUploadSupport }
