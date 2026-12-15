const fs=require('node:fs/promises')
const {join,dirname}=require('node:path')
const {randomUUID}=require('node:crypto')
const {replaceFile,targetsCurrent}=require('./store.cjs')
const {seal,unseal}=require('./backup-center.cjs')
const filename='file-drafts.slbk'
const keyOK=key=>typeof key==='string' && /^[a-f0-9-]{36}$/.test(key)
const same=(a,b)=>a.path===b.path && a.id===b.id && a.version===b.version && a.authorizationId===b.authorizationId

// A separate encrypted file keeps opt-in document bodies out of the ledger,
// backup previews, model context and renderer localStorage.
class LocalDrafts {
  constructor(store,vault,version){
    this.file=join(dirname(store.file),filename)
    this.store=store
    this.vault=vault
    this.version=version
    this.queue=Promise.resolve()
  }
  async entries(){
    let raw
    try {raw=await fs.readFile(this.file)}
    catch(e){if(e.code==='ENOENT')return [];throw e}
    try {
      const rows=JSON.parse(unseal(raw,filename,this.vault).bytes)
      if(Array.isArray(rows))return rows
    } catch {}
    throw new Error('本机草稿无法解密，原文件已保留')
  }
  async check(ref){
    if(typeof ref?.path!=='string'||!ref.path.startsWith('/')||ref.path.length>4096||/[\x00\r\n]/.test(ref.path)||
      !targetsCurrent(await this.store.read(),[ref]))throw new Error('连接已更改，请在设置中核对本机草稿')
  }
  async list(ref){
    await this.queue
    if(ref)await this.check(ref)
    const rows=await this.entries()
    return rows.filter(row=>!ref||same(row,ref)).map(({key,path,name,at,size,revision})=>({key,path,name,at,size,revision}))
  }
  async load(ref,key){
    await this.queue
    if(ref)await this.check(ref)
    const row=(await this.entries()).find(d=>d.key===key&&(!ref||same(ref,d)))
    if(!row)throw new Error('草稿已变化，请刷新列表')
    return {text:row.text,revision:row.revision,at:row.at}
  }
  update(change){
    const job=this.queue.then(async()=>{
      const rows=await this.entries()
      const next=await change(rows)
      if(!next)return false
      if(next.length>32)throw new Error('已保存 32 份本机草稿，请先在设置中核对并移除不需要的草稿')
      const raw=seal(Buffer.from(JSON.stringify(next)),filename,this.version,Date.now(),this.vault)
      const tmp=this.file+'.'+randomUUID()+'.tmp'
      const fd=await fs.open(tmp,'wx',0o600)
      try{await fd.writeFile(raw);await fd.sync()}finally{await fd.close()}
      await replaceFile(tmp,this.file)
      return true
    })
    this.queue=job.catch(()=>{})
    return job
  }
  save({ref,key,text,revision}){
    return this.update(async rows=>{
      await this.check(ref)
      if(!keyOK(key)||typeof text!=='string'||text.includes('\0')||!text.isWellFormed()||
          Buffer.byteLength(text)>256*1024||typeof revision!=='string'||!/^[0-9a-f]{64}$/.test(revision)) {
        throw new Error('草稿须为 256 KiB 内的完整 UTF-8 文本')
      }
      const existing=rows.find(d=>d.key===key)
      if(existing&&!same(ref,existing))throw new Error('该草稿属于其他文件')
      const {id,version,authorizationId,path}=ref
      const s=(await this.store.read()).servers.find(s=>s.id===id)
      const entry={key,id,version,authorizationId,path,revision,name:s.name,at:Date.now(),text,size:Buffer.byteLength(text)}
      return [entry,...rows.filter(d=>d.key!==key)]
    })
  }
  discard({key,at}){
    return this.update(rows=>{
      if(!keyOK(key))throw new Error('无效的草稿编号')
      const found=rows.find(d=>d.key===key)
      if(!found)return null
      if(at!==undefined && at!==found.at)throw new Error('草稿已更新，请重新核对')
      return rows.filter(d=>d.key!==key)
    })
  }
}
module.exports={LocalDrafts}
