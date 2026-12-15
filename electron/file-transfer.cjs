const fs = require('node:fs/promises')
const { randomUUID } = require('node:crypto')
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

// Bounded positional I/O. Drain outstanding writes before closing either handle.
async function copyBlocks(size, read, write, signal, progress) {
  if (!Number.isSafeInteger(size) || size < 0) throw new Error('无法确认文件大小')
  const chunkSize = 64 * 1024
  let next = 0, done = 0, failure
  progress(0, size)
  async function worker() {
    const buf = Buffer.allocUnsafe(chunkSize)
    try {
      while (next < size && !failure) {
        signal?.throwIfAborted()
        const start = next
        next += chunkSize
        const end = Math.min(start + chunkSize, size)
        let position = start
        while (position < end) {
          signal?.throwIfAborted()
          const count = await read(buf, end - position, position)
          if (!Number.isInteger(count) || count <= 0 || count > end - position) throw new Error('源文件未完整读取')
          signal?.throwIfAborted()
          await write(buf, count, position)
          position += count
          done += count
          progress(done, size)
        }
      }
    } catch (error) { failure ??= error }
  }
  await Promise.all(Array.from({ length: Math.min(4, Math.ceil(size / chunkSize)) }, worker))
  if (failure) throw failure
  signal?.throwIfAborted()
  if (done !== size) throw new Error('传输长度不匹配')
}

async function uploadFile(sftp, remote, local, { signal, progress, verify, version }) {
  requireUploadSupport(sftp)
  const stage = posix.join(posix.dirname(remote), '.serverloom-' + randomUUID() + '.part')
  await ensureAbsent(sftp, remote)
  signal?.throwIfAborted()
  let owned = false
  try {
    const source = await fs.open(local, 'r')
    try {
      const original = await source.stat({ bigint: true })
      if (!original.isFile()) throw new Error('仅支持上传普通文件')
      if (version !== undefined && version !== statVersion(original)) throw new Error('本地源文件已变化，请重新选择要上传的文件')
      const size = Number(original.size)
      const handle = await call(sftp, 'open', stage, 'wx', 0o600)
      owned = true
      try {
        const check = async size => {
          const stat = await call(sftp, 'fstat', handle)
          if (!stat.isFile() || (stat.mode & 0o7777) !== 0o600) throw new Error('服务器未落实 0600 私有权限，已停止上传')
          if (stat.size !== size) throw new Error('远端暂存文件长度不匹配')
        }
        await check(0)
        await copyBlocks(size,
          async (buf, length, pos) => (await source.read(buf, 0, length, pos)).bytesRead,
          (buf, length, pos) => call(sftp, 'write', handle, buf, 0, length, pos),
          signal, progress)
        await check(size)
        if (statVersion(original) !== await sourceVersion(local)) throw new Error('本地文件在上传时发生变化')
      } finally { await call(sftp, 'close', handle) }
    } finally { await source.close() }
    await verify()
    await ensureAbsent(sftp, remote)
    signal?.throwIfAborted()
    // POSIX rename would overwrite a file created after the last lstat.
    try {
      await call(sftp, 'ext_openssh_hardlink', stage, remote)
    } catch (error) {
      if (error.code === 8 || /does not support|is not a function/i.test(error.message)) {
        throw new Error('服务器不支持安全提交上传文件所需的 SFTP 硬链接扩展，已停止上传')
      }
      throw new Error('提交上传失败，请核对远端是否已有同名文件。' + error.message)
    }
  } catch (error) {
    if (owned) {
      try { await call(sftp, 'unlink', stage) }
      catch { throw new Error(error.message + '。请检查远端暂存文件 ' + stage) }
    }
    throw error
  }
  // The final name now exists. Failure to retire the staging link is a warning.
  try { await call(sftp, 'unlink', stage) }
  catch { return '上传已完成，请检查远端暂存文件 ' + stage }
}

async function downloadFile(sftp, remote, local, { signal, progress, verify, overwrite, version }) {
  const before = version === undefined ? await localVersion(local) : version
  if (before !== null && !overwrite) throw new Error('本地已存在同名文件，请另选目录或单独下载')
  const stage = join(dirname(local), '.serverloom-' + randomUUID() + '.part')
  signal?.throwIfAborted()
  let owned = false
  try {
    const handle = await call(sftp, 'open', remote, 'r')
    try {
      const original = await call(sftp, 'fstat', handle)
      if (!original.isFile()) throw new Error('仅支持下载普通文件')
      const destination = await fs.open(stage, 'wx', 0o600)
      owned = true
      try {
        await copyBlocks(original.size,
          (buf, length, pos) => call(sftp, 'read', handle, buf, 0, length, pos),
          async (buf, length, pos) => {
            const { bytesWritten } = await destination.write(buf, 0, length, pos)
            if (bytesWritten !== length) throw new Error('写入不完整，请检查本地磁盘空间')
          }, signal, progress)
        await destination.sync()
        if ((await destination.stat()).size !== original.size) throw new Error('下载长度不匹配')
        const current = await call(sftp, 'fstat', handle)
        if (original.size !== current.size || original.mtime !== current.mtime) throw new Error('服务器文件在下载时发生变化')
      } finally { await destination.close() }
    } finally { await call(sftp, 'close', handle) }
    await verify()
    if (await localVersion(local) !== before) throw new Error('本地目标已变化，请重新选择保存位置并确认')
    signal?.throwIfAborted()
    if (before === null) await fs.link(stage, local)
    else { await fs.rename(stage, local); owned = false }
  } catch (error) {
    if (owned) {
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

module.exports = { uploadFile, downloadFile, copyBlocks, ensureAbsent, localVersion, sourceVersion, call, closeChannel, setDeadline, requireUploadSupport }
