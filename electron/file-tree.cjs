const { posix } = require('node:path')
const { call } = require('./file-transfer.cjs')

const MAX_ITEMS = 1000
const MAX_DEPTH = 32
const uuid = '[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}'
const privateEntry = new RegExp('^\\.serverloom-(?:trash-'+uuid+'|backup-'+uuid+'\\.bak|'+uuid+'\\.(?:part|tmp))$','i')
const managedName = name => privateEntry.test(name)
const validName = name => typeof name === 'string' && !!name && name !== '.' && name !== '..' &&
  name.isWellFormed() && !/[\/\x00-\x1f\x7f\uFFFD]/.test(name)
function itemPath(path, root = false) {
  if (root && path === '/') return path
  if (typeof path !== 'string' || !path.startsWith('/') || path.length > 4096 ||
      path.slice(1).split('/').some(name => !validName(name) || managedName(name))) {
    throw new Error('请选择有效的绝对路径，不能操作根目录、暂存文件、备份或回收项')
  }
  return path
}
function checkSelection(paths) {
  if (!Array.isArray(paths) || !paths.length || paths.length > MAX_ITEMS || new Set(paths).size !== paths.length)
    throw new Error('每次请选择 1–1000 个不同的项目')
  const selected = paths.map(path => itemPath(path))
  if (selected.some(path => selected.some(parent => path.startsWith(parent + '/'))))
    throw new Error('请勿同时选择目录及其子项')
  return selected
}
function remoteStamp(attrs) {
  const kind = attrs.isSymbolicLink() ? 'link' : attrs.isDirectory() ? 'dir' : attrs.isFile() ? 'file' : 'other'
  return JSON.stringify([kind, attrs.size, attrs.mtime, attrs.mode, attrs.uid, attrs.gid])
}
async function checkParent(sftp,path) {
  const parent = posix.dirname(path)
  if (await call(sftp,'realpath',parent) !== parent) throw new Error('父目录指向已改变，请重新打开目录')
}
async function ensureSource(sftp,path,stamp) {
  await checkParent(sftp,path)
  const attrs = await call(sftp,'lstat',path)
  if (stamp !== remoteStamp(attrs)) throw new Error('源项目已变化，请刷新并重新选择')
  return attrs
}
async function walkRemote(sftp,paths,verify) {
  const items = [], skipped = []
  let count = 0
  async function visit(path,root,depth) {
    if (++count > MAX_ITEMS || depth > MAX_DEPTH) throw new Error('目录过大，请分批选择，最多 1000 项、32 层')
    if (count % 32 === 1) await verify()
    itemPath(path)
    await checkParent(sftp,path)
    const attrs = await call(sftp,'lstat',path)
    if (attrs.isSymbolicLink() || !(attrs.isFile() || attrs.isDirectory())) {
      skipped.push(path + ' · 未跟随链接或特殊文件')
      return
    }
    const directory = attrs.isDirectory()
    items.push({ remote:path, root, directory, size:directory ? 0 : attrs.size, stamp:remoteStamp(attrs) })
    if (!directory) return
    if (await call(sftp,'realpath',path) !== path) throw new Error('目录指向已变化，请重试')
    for (const {filename} of await call(sftp,'readdir',path)) {
      if (filename === '.' || filename === '..' || managedName(filename)) continue
      if (!validName(filename)) throw new Error('目录包含无法安全处理的名称，请单独选择有效项目')
      await visit(posix.join(path,filename),root,depth+1)
    }
  }
  for (const path of checkSelection(paths)) await visit(path,path,0)
  return { items, skipped }
}
module.exports = { MAX_ITEMS, MAX_DEPTH, validName, managedName, itemPath, checkSelection, checkParent, remoteStamp, ensureSource, walkRemote }
