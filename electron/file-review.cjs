const {createHash,randomUUID}=require('node:crypto')
const {dirname}=require('node:path')
const fs=require('node:fs/promises')
const {targetsCurrent}=require('./store.cjs')
const {checkParent,remoteStamp}=require('./file-tree.cjs')
const {localDirectory}=require('./file-batch.cjs')
const {call,statVersion}=require('./file-transfer.cjs')

const maxBytes=8*1024*1024
const digest=bytes=>createHash('sha256').update(bytes).digest('hex')
async function hashFile(size,read,signal) {
  const buf=Buffer.alloc(65536),hash=createHash('sha256')
  let pos=0
  while(pos<size) {
    signal.throwIfAborted()
    const length=Math.min(size-pos,buf.length),n=await read(buf,length,pos)
    if (!Number.isInteger(n)||n<1||n>length) throw new Error('文件读取不完整')
    hash.update(buf.subarray(0,n))
    pos+=n
  }
  return hash.digest('hex')
}

async function observe(sftp,path,expected,signal) {
  // Paths never come from this IPC call. Refuse links, including changed parents.
  const parent=()=>sftp?checkParent(sftp,path):localDirectory(dirname(path))
  const stat=()=>sftp?call(sftp,'lstat',path):fs.lstat(path,{bigint:true})
  const stamp=sftp?remoteStamp:statVersion
  await parent()
  let before
  try { before=await stat() }
  catch(e) {if(e.code===2||e.code==='ENOENT')return {state:'absent'};throw e}
  if (before.isSymbolicLink()||!before.isFile()) return {state:'other'}
  const size=Number(before.size),version=stamp(before)
  if(!Number.isSafeInteger(size)||size<0) return {state:'unknown'}
  if(!expected||size>maxBytes) return {state:'present',size,version}
  const fd=sftp?await call(sftp,'open',path,'r'):await fs.open(path,'r')
  const check=async()=>{
    const current=sftp?await call(sftp,'fstat',fd):await fd.stat({bigint:true})
    if(!current.isFile()||stamp(current)!==version) throw new Error('文件正在变化')
  }
  try {
    await check()
    const hash=await hashFile(size,(buf,n,pos)=>sftp?call(sftp,'read',fd,buf,0,n,pos):
      fd.read(buf,0,n,pos).then(r=>r.bytesRead),signal)
    await check()
    await parent()
    if(stamp(await stat())!==version)throw new Error('路径已变化')
    return {state:hash===expected?'matches':'differs',size,version,hash}
  } finally { if(sftp)await call(sftp,'close',fd);else await fd.close() }
}

const publicStat=({state,size})=>({state,size})
class FileReviews {
  constructor(workbench) { this.wb=workbench; this.records=[]; this.active=new Set() }
  add(session,kind,remote,local,trace) {
    if(!session.version||!trace.stage) return
    const entry={
      id:randomUUID(),at:Date.now(),name:session.server.name,kind,remote,local,
      pin:{id:session.server.id,version:session.version,authorizationId:session.authorizationId??session.server.authorizationId??''},
      ...trace
    }
    this.records.unshift(entry)
    this.records.length=Math.min(this.records.length,40)
    this.onChange?.()
    return entry.id
  }
  list(){
    return this.records.map(({id,at,name,kind,remote,local,stage,committing,result})=>({
      id,at,name,kind,source:kind==='upload'?local:remote,target:kind==='download'?local:remote,stage,
      committing:!!committing,result
    }))
  }
  pendingSave(session,path) {
    const entry=this.records.find(r=>r.kind==='save' && r.remote===path &&
      r.pin.id===session.server.id && r.pin.version===session.version &&
      r.pin.authorizationId===(session.authorizationId??session.server.authorizationId??''))
    if(entry?.committing&&!entry.reopened&&!['original','matches','differs'].includes(entry.result?.target.state))
      return entry
  }
  canRetry(id) {
    if(!id) return true
    const entry=this.records.find(r=>r.id===id)
    return !!entry && !this.active.has(id) && !!entry.result?.retrySafe
  }
  async recheck(id) {
    const entry=this.records.find(r=>r.id===id)
    if(!entry) throw new Error('核对记录已失效，请手动核对原路径')
    if(this.active.has(id)) throw new Error('正在核对结果')
    this.active.add(id)
    entry.result=undefined
    const {pin,kind,remote,local,stage,expected,original,sourceVersion,before}=entry
    const check=async()=>{
      if(!targetsCurrent(await this.wb.store.read(),[pin]))throw new Error('连接已变化，请手动核对原服务器')
    }
    const signal=AbortSignal.timeout(30000)
    let session
    try {
      await check()
      session=await this.wb.open(pin.id,'files',80,24,true,pin.version,{signal})
      const {sftp}=this.wb.get(session.id,'files')
      await check()
      const read=async(channel,path,hash)=>{
        signal.throwIfAborted()
        try {return await observe(channel,path,hash,signal)}
        catch {return {state:'unknown'}}
      }
      const download=kind==='download', save=kind==='save'
      const source=save?null:await read(download?sftp:null,download?remote:local)
      const target=await read(download?null:sftp,download?local:remote,expected)
      const temp=await read(download?null:sftp,stage)
      if(source?.state==='present'&&sourceVersion)
        source.state=source.version===sourceVersion?'unchanged':'changed'
      if(save && target.hash===original && target.state==='differs') target.state='original'
      if(download && before && target.version===before && target.state!=='matches') target.state='original'
      if(target.state==='present' && entry.size!==undefined && target.size!==entry.size) target.state='differs'
      await this.wb.verifyTarget(session.id)
      await check()
      signal.throwIfAborted()
      const retrySafe=!save && source.state==='unchanged' &&
        (download&&before ? target.state==='original' : target.state==='absent')
      entry.result={at:Date.now(),target:publicStat(target),stage:publicStat(temp),
        source:source?publicStat(source):undefined,retrySafe}
      return entry.result
    }finally{
      if(session)this.wb.close(session.id)
      this.active.delete(id)
      this.onChange?.()
    }
  }
}
module.exports={FileReviews,digest}
