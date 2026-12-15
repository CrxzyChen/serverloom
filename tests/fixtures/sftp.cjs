const { EventEmitter } = require('node:events')
const { Readable } = require('node:stream')
const { posix } = require('node:path')

function problem(code) { return Object.assign(new Error(String(code)), { code }) }
function attributes(item) {
  return { size: item.data.length, mtime: item.mtime, mode: item.mode, uid: 1001, gid: 1001,
    isDirectory: () => item.directory, isSymbolicLink: () => false, isFile: () => !item.directory }
}

// A path-aware SFTP v3 fixture. All remote files, partial writes and links live in memory.
class SftpFixture extends EventEmitter {
  constructor() { super(); this.files = new Map(); this.handles = new Set(); this.operations = [] }
  put(path, text, mode = 0o600, directory = false) {
    const item = { data: Buffer.from(text), mode, mtime: 10, directory }
    this.files.set(path, item)
    return item
  }
  op(cb, name, fn) {
    this.operations.push(name)
    queueMicrotask(() => {
      let result
      try { result = fn() } catch (error) { cb(error); return }
      cb(null, result)
    })
  }
  at(path) { const item = this.files.get(path); if (!item) throw problem(2); return item }
  realpath(path, cb) { cb(null, path === '.' ? '/etc' : path) }
  lstat(path, cb) { this.op(cb, 'lstat', () => attributes(this.at(path))) }
  stat(path, cb) { this.lstat(path, cb) }
  readdir(path, cb) {
    this.op(cb, 'readdir', () => [...this.files].filter(([p]) => posix.dirname(p) === path && p !== path)
      .map(([p, file]) => ({ filename: posix.basename(p), attrs: attributes(file) })))
  }
  open(path, flags, mode, cb) {
    if (typeof mode === 'function') { cb = mode; mode = undefined }
    this.op(cb, 'open', () => {
      if (flags === 'wx') {
        if (this.files.has(path)) throw problem('EEXIST')
        this.requestedMode = mode
        this.put(path, '', this.forcedMode ?? mode)
      }
      const handle = { path, item: this.at(path) }
      this.handles.add(handle)
      return handle
    })
  }
  close(handle, cb) { this.op(cb, 'close', () => { this.handles.delete(handle) }) }
  fstat(handle, cb) { this.op(cb, 'fstat', () => attributes(handle.item)) }
  fchmod(handle, mode, cb) { this.op(cb, 'fchmod', () => { handle.item.mode = mode }) }
  chmod(path, mode, cb) { this.op(cb,'chmod',()=>{ this.at(path).mode=mode }) }
  read(handle, buf, offset, length, pos, cb) {
    this.op(cb, 'read', () => {
      this.onRead?.(handle, pos)
      return handle.item.data.copy(buf, offset, pos, pos + Math.min(length, this.readLimit ?? length))
    })
  }
  write(handle, buf, offset, length, pos, cb) {
    this.op(cb, 'write', () => {
      this.onWrite?.(handle, pos)
      const item = handle.item
      if (item.data.length < pos + length) {
        const bytes = Buffer.alloc(pos + length)
        item.data.copy(bytes)
        item.data = bytes
      }
      buf.copy(item.data, pos, offset, offset + length)
      return length
    })
  }
  createReadStream(path, options) { return Readable.from([this.at(path).data.subarray(0, options.end + 1)]) }
  mkdir(path, options, cb) {
    this.op(cb, 'mkdir', () => {
      if (this.files.has(path)) throw problem('EEXIST')
      this.put(path, '', options.mode, true)
    })
  }
  link(from, to) {
    this.onCommit?.(to)
    if (this.files.has(to)) throw problem('EEXIST')
    this.files.set(to, this.at(from))
  }
  ext_openssh_hardlink(from, to, cb) { this.op(cb, 'link', () => this.link(from, to)) }
  ext_openssh_rename(from, to, cb) { this.op(cb, 'replace', () => { this.files.set(to, this.at(from)); this.files.delete(from) }) }
  rename(from, to, cb) {
    this.op(cb, 'rename', () => {
      this.link(from,to)
      this.files.delete(from)
      for (const [name,item] of [...this.files]) if (name.startsWith(from+'/')) {
        this.files.set(to+name.slice(from.length),item)
        this.files.delete(name)
      }
    })
  }
  unlink(path, cb) { this.op(cb, 'unlink', () => { if (this.unlinkError) throw problem('disconnect'); this.files.delete(path) }) }
}
module.exports = { SftpFixture }
