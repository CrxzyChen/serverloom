const {Client}=require('ssh2')
const {randomUUID}=require('node:crypto')
const {join}=require('node:path')
const {mkdir,readFile,writeFile}=require('node:fs/promises')
const {hostKeys,fingerprint,target}=require('./migration.cjs')
const {validateServer,checkConnectionVersion,pinTarget,targetsCurrent,forRenderer}=require('./store.cjs')

function publicKey(raw) {
  if(!Buffer.isBuffer(raw)||raw.length<24||raw.length>12000)throw new Error('主机公钥格式无效')
  const n=raw.readUInt32BE()
  if(n>80||n>raw.length-8)throw new Error('主机公钥长度无效')
  const type=raw.subarray(4,n+4).toString('utf8')
  if(!/^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(256|384|521))$/.test(type))throw new Error('请使用系统 SSH 核对该主机密钥类型')
  return {type,data:raw.toString('base64')}
}

// Inspect one configured host. Always end at the host key exchange, before
// authentication. No private key, agent, shell or remote command is involved.
async function readPresentedKey(server,signal) {
  signal.throwIfAborted()
  const client=new Client()
  let stop
  try {
    return await new Promise((resolve,reject)=>{
      stop=()=>reject(new Error('指纹核对已取消或超时'))
      signal.addEventListener('abort',stop,{once:true})
      const fail=()=>reject(new Error('无法取得主机指纹，请检查地址、端口及 SSH 服务'))
      client.on('error',fail)
      client.once('close',fail)
      client.connect({host:server.host.replace(/^\[|\]$/g,''),port:server.port,
        username:server.user,authHandler:()=>false,readyTimeout:9000,
        hostVerifier:raw=>{
          try{resolve(publicKey(raw))}catch(error){reject(error)}
          return false
        }})
    })
  } finally { signal.removeEventListener('abort',stop);client.destroy() }
}

class HostTrust {
  constructor(workbench,directory,probe=readPresentedKey,readKnown=hostKeys,clock=Date.now){
    this.workbench=workbench
    this.store=workbench.store
    this.directory=directory
    this.probe=probe
    this.readKnown=readKnown
    this.clock=clock
    this.pending=new Map()
  }
  async records(server) {
    const configured=await this.readKnown(server)
    const system=server.knownHostsPath?await this.readKnown({...server,knownHostsPath:''}):[]
    const keys=[...configured,...system]
    return { configured,keys,stamp:JSON.stringify(keys.map(k=>[fingerprint(k),!!k.revoked])) }
  }
  async exchange(server,signal) {
    if(!this.workbench.available)throw new Error('连接已满，请关闭闲置标签')
    const id=randomUUID()
    this.workbench.sessions.set(id,{id,kind:'fingerprint',opening:true})
    try {
      const key=await this.probe(server,AbortSignal.any([signal,AbortSignal.timeout(10000)]))
      signal.throwIfAborted()
      return key
    } finally { this.workbench.sessions.delete(id) }
  }
  async inspect({serverId,connectionVersion},signal){
    const data=await this.store.read(), server=data.servers.find(s=>s.id===serverId)
    checkConnectionVersion(server,connectionVersion)
    if(validateServer(server).configStatus!=='configured')throw new Error('请先补全 SSH 配置')
    const pin=pinTarget(server)
    this.pending.delete(serverId)
    const key=await this.exchange(server,signal)
    const known=await this.records(server)
    signal.throwIfAborted()
    if(!targetsCurrent(await this.store.read(),[pin]))throw new Error('连接已变更，请重新核对')
    const same=k=>k.data===key.data
    const match=known.configured.some(same)
    const revoked=known.keys.some(k=>same(k)&&k.revoked)
    const changed=!!server.knownHostsPath || known.keys.length>0
    const state=revoked?'revoked':match?'trusted':changed?'changed':'new'
    const result={state,type:key.type,fingerprint:fingerprint(key),previous:[...new Set(known.keys.map(fingerprint))].slice(0,12)}
    if(['changed','new'].includes(state)) {
      result.token=randomUUID()
      this.pending.set(serverId,{token:result.token,pin,key,stamp:known.stamp,state,expires:this.clock()+120000})
    }
    return result
  }
  async confirm({serverId,connectionVersion,token,expected,rotate},signal){
    const entry=this.pending.get(serverId)
    if(!entry||token!==entry.token||this.clock()>=entry.expires)throw new Error('核对已过期，请重新读取指纹')
    if((entry.state==='changed' && rotate!==true) || expected!==fingerprint(entry.key))throw new Error('指纹不一致或未确认主机变更，未保存')
    this.pending.delete(serverId)
    const data=await this.store.read(), server=data.servers.find(s=>s.id===serverId)
    checkConnectionVersion(server,connectionVersion)
    if(!targetsCurrent(data,[entry.pin]))throw new Error('连接已更改，请重新核对')
    validateServer(server)
    const again=await this.exchange(server,signal)
    if(again.data!==entry.key.data)throw new Error('两次读取的主机指纹不一致，未保存')
    return this.store.update(async current=>{
      if(!targetsCurrent(current,[entry.pin])||this.clock()>=entry.expires)throw new Error('核对已失效，请重新读取')
      const latest=current.servers.find(s=>s.id===serverId)
      const known=await this.records(latest)
      if(known.stamp!==entry.stamp||known.keys.some(k=>k.revoked&&k.data===again.data))throw new Error('信任记录已变化或主机密钥已撤销')
      signal.throwIfAborted()
      await mkdir(this.directory,{recursive:true,mode:0o700})
      const path=join(this.directory,'known_hosts-'+randomUUID())
      const text=target(latest)+' '+again.type+' '+again.data+'\n'
      await writeFile(path,text,{flag:'wx',mode:0o600})
      if(await readFile(path,'utf8')!==text)throw new Error('无法确认主机指纹记录')
      signal.throwIfAborted()
      latest.knownHostsPath=path
      delete latest.lastConnection
      delete latest.lastHardware
      current.history.unshift({id:randomUUID(),at:new Date().toISOString(),kind:'connection',
        title:entry.state==='changed'?'重新核验主机指纹':'首次确认主机指纹',detail:latest.name})
      current.history=current.history.slice(0,500)
      return latest
    }).then(forRenderer)
  }
}
module.exports={HostTrust,publicKey,readPresentedKey}
