const { isUtf8 } = require('node:buffer')
const { createHash } = require('node:crypto')
const { call } = require('./file-transfer.cjs')
const { itemPath, checkParent } = require('./file-tree.cjs')
const { readRange } = require('./file-read.cjs')

const PAGE = 64 * 1024
const validOffset = n => Number.isSafeInteger(n) && n >= 0

// SFTP v3 does not guarantee a stable inode. Check a small overlap at the old
// boundary even when a replacement file has grown past the old size.
async function fingerprint(sftp,handle,path,end) {
  const length = Math.min(end,256)
  const bytes = await readRange(sftp,handle,end-length,length)
  if (bytes.length !== length) throw new Error('日志已截断，请重新读取')
  return createHash('sha256').update(path).update('\0').update(bytes).digest('hex')
}
const continuation = b => (b & 0xc0) === 0x80
function completeLength(bytes) {
  if (!bytes.length) return 0
  let last = bytes.length - 1
  while (last > 0 && last >= bytes.length - 3 && continuation(bytes[last])) last--
  const lead = bytes[last]
  if (lead < 0xc2 || lead > 0xf4) return bytes.length
  const width = lead < 0xe0 ? 2 : lead < 0xf0 ? 3 : 4
  return last + width > bytes.length ? last : bytes.length
}

async function pageFor(sftp,handle,path,mode,cursor) {
  const attrs = await call(sftp,'fstat',handle)
  const size = attrs.size
  if (!attrs.isFile() || !validOffset(size)) throw new Error('无法确定日志大小')
  let reset = false, skipped = false
  if (mode !== 'tail' && mode !== 'head') {
    if (!cursor || ![cursor.start,cursor.end,cursor.size].every(validOffset) ||
        cursor.end < cursor.start || cursor.end > cursor.size || cursor.end-cursor.start > PAGE ||
        typeof cursor.anchor !== 'string' || !/^[a-f0-9]{64}$/.test(cursor.anchor)) throw new Error('日志位置无效')
    reset = size < cursor.size || await fingerprint(sftp,handle,path,cursor.end) !== cursor.anchor
    if (reset) mode = 'tail'
    if (mode === 'follow') {
      if (size === cursor.size && size - cursor.end < 4) return { unchanged:true }
      skipped = size - cursor.end > PAGE
      mode = 'tail'
    }
  }
  const forward = mode === 'head' || mode === 'after'
  let start = mode === 'after' ? cursor.end : 0
  let end = mode === 'before' ? cursor.start : size
  if (forward) end = Math.min(size,start+PAGE)
  else start = Math.max(0,end-PAGE)
  const offset = start && !forward ? start-1 : start
  const length = end-offset + (forward && end<size ? 1 : 0)
  const data = await readRange(sftp,handle,offset,length)
  if (data.length !== length) throw new Error('日志读取期间已截断，请重新读取')
  // Keep CRLF pairs together. Decode complete UTF-8 code points only, including
  // the case where a writer is still appending the last character.
  if (start && !forward) {
    if (data[0] === 13 && data[1] === 10) start++
    while (start<end && start-offset<=3 && continuation(data[start-offset])) start++
  }
  if (forward && end<size && data[end-offset-1] === 13 && data[end-offset] === 10) end--
  const raw = data.subarray(start-offset,end-offset)
  const bytes = raw.subarray(0,completeLength(raw))
  const pending = end===size && bytes.length < raw.length
  end = start + bytes.length
  if (bytes.includes(0) || !isUtf8(bytes)) throw new Error('日志查看仅支持 UTF-8 文本')
  const text = bytes.toString('utf8')
  const anchor = await fingerprint(sftp,handle,path,end)
  return {text:start===0 ? text.replace(/^\uFEFF/,'') : text,
    cursor:{start,end,size,anchor}, pending,reset,skipped}
}

async function readLog(wb,id,path,mode,cursor) {
  itemPath(path)
  if (!['head','tail','before','after','follow'].includes(mode)) throw new Error('日志读取方式无效')
  await wb.verifyTarget(id)
  const {sftp} = wb.get(id,'files')
  await checkParent(sftp,path)
  const attrs = await call(sftp,'lstat',path)
  if (attrs.isSymbolicLink() || !attrs.isFile()) throw new Error('日志查看只支持普通文件，不跟随链接')
  const handle = await call(sftp,'open',path,'r')
  try {
    const result = await pageFor(sftp,handle,path,mode,cursor)
    await wb.verifyTarget(id)
    return result
  } finally { await call(sftp,'close',handle) }
}
module.exports = {readLog,PAGE}
