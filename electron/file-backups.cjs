const { randomUUID, createHash } = require('node:crypto')
const { posix } = require('node:path')
const { call } = require('./file-transfer.cjs')
const { readTextBytes } = require('./file-read.cjs')
const { itemPath, checkParent, managedName } = require('./file-tree.cjs')
const { connectionVersion } = require('./store.cjs')

const digest = bytes => createHash('sha256').update(bytes).digest('hex')
const versionOf = session => session.version ?? connectionVersion(session.server)
const location = (target,key) => posix.join(posix.dirname(target),'.serverloom-backup-'+key+'.bak')

async function verifyCopy(sftp,path,checksum) {
  const attrs=await call(sftp,'lstat',path)
  if (!attrs.isFile() || attrs.isSymbolicLink() || (attrs.mode & 0o7777)!==0o600)
    throw new Error('备份类型或私有权限已变化')
  const {complete,bytes}=await readTextBytes(sftp,path,attrs,256*1024)
  if (!complete || digest(bytes)!==checksum) throw new Error('备份内容不完整或已变化，无法载入')
  return bytes
}

async function backupText(wb,id,path,bytes) {
  itemPath(path)
  const session=wb.get(id,'files'), {sftp,server}=session
  const key=randomUUID(), backup=location(path,key), checksum=digest(bytes)
  await wb.verifyTarget(id)
  await checkParent(sftp,path)
  const handle=await call(sftp,'open',backup,'wx',0o600)
  try {
    try {
      const initial=await call(sftp,'fstat',handle)
      if (!initial.isFile() || (initial.mode&0o7777)!==0o600 || initial.size!==0) throw new Error('无法确认备份私有权限')
      if (bytes.length) await call(sftp,'write',handle,bytes,0,bytes.length,0)
    } finally { await call(sftp,'close',handle) }
    await checkParent(sftp,backup)
    await verifyCopy(sftp,backup,checksum)
    await wb.verifyTarget(id)
    await wb.store.update(data=>{
      data.fileBackups ||= []
      data.fileBackups.unshift({key,serverId:server.id,version:versionOf(session),path,backup,checksum,size:bytes.length,at:Date.now()})
    })
    return backup
  } catch(e) {
    throw new Error('未替换原文件，备份失败。'+e.message+'。请核对 '+backup)
  }
}

async function backups(wb,id,path,key) {
  itemPath(path)
  await wb.verifyTarget(id)
  const session=wb.get(id,'files'), {sftp,server}=session
  const records=((await wb.store.read()).fileBackups||[]).filter(r=>
    r.serverId===server.id && r.version===versionOf(session) && r.path===path &&
    /^[a-f0-9-]{36}$/.test(r.key) && typeof r.backup==='string' && r.backup.startsWith('/') &&
    managedName(posix.basename(r.backup)) && r.backup===location(r.backup,r.key))
  if (!key) return records.map(({key,backup,at,size})=>({key,backup,at,size}))
  const row=records.find(r=>r.key===key)
  if (!row) throw new Error('备份不属于此文件或连接')
  await checkParent(sftp,path)
  itemPath(posix.dirname(row.backup),true)
  await checkParent(sftp,row.backup)
  const bytes=await verifyCopy(sftp,row.backup,row.checksum)
  await wb.verifyTarget(id)
  return {text:bytes.toString('utf8').replace(/^\uFEFF/,''),at:row.at}
}
module.exports={backupText,backups}
