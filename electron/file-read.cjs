const { call } = require('./file-transfer.cjs')

// All offsets and lengths here are raw bytes, before removing a BOM or decoding UTF-8.
// A short DATA packet isn't EOF. Keep reading until the requested range or a real EOF.
async function readRange(sftp, handle, start, length) {
  if (!Number.isSafeInteger(start) || start < 0 || !Number.isSafeInteger(length) || length < 0 || length > 262145) {
    throw new Error('读取范围无效')
  }
  const data = Buffer.alloc(length)
  let used = 0
  while (used < length) {
    const remaining = Math.min(length - used, 32768)
    const count = await call(sftp, 'read', handle, data, used, remaining, start + used)
    if (!Number.isInteger(count) || count < 0 || count > remaining) throw new Error('文件读取长度无效')
    if (!count) break
    used += count
  }
  return data.subarray(0, used)
}

function sameFile(a, b) {
  return ['size', 'mtime', 'mode', 'uid', 'gid'].every(key => a[key] === b[key])
}

async function readTextBytes(sftp, path, attrs, limit) {
  const handle = await call(sftp, 'open', path, 'r')
  try {
    const before = await call(sftp, 'fstat', handle)
    if (!before.isFile()) throw new Error('仅支持预览普通文件')
    const known = Number.isSafeInteger(before.size) && before.size >= 0
    const bytes = await readRange(sftp, handle, 0, known ? Math.min(limit, before.size) + 1 : limit + 1)
    const after = await call(sftp, 'fstat', handle)
    const complete = known && before.size === bytes.length && sameFile(before, after) && sameFile(attrs, before)
    return { bytes, complete }
  } finally { await call(sftp, 'close', handle) }
}

module.exports = { readRange, readTextBytes, sameFile }
