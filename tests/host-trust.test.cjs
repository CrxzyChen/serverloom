const {test}=require('node:test')
const assert=require('node:assert/strict')
const {tmpdir}=require('node:os')
const {join}=require('node:path')
const {mkdtemp,readFile}=require('node:fs/promises')
const {Server,utils}=require('ssh2')
const {HostTrust,readPresentedKey,publicKey}=require('../electron/host-trust.cjs')
const {checkRevocation}=require('../electron/ssh.cjs')
const {fingerprint,parseHostKeys,hostKeys}=require('../electron/migration.cjs')
const {Store,validateServer,connectionVersion}=require('../electron/store.cjs')
const {connectionCheck}=require('../electron/connection-check.cjs')
const {Workbench,trustedKeys}=require('../electron/workbench.cjs')
const key=n=>publicKey(Buffer.concat([Buffer.from('0000000b7373682d6564323535313900000020','hex'),Buffer.alloc(32,n)]))
const signal=new AbortController().signal

async function setup() {
  const root=await mkdtemp(join(tmpdir(),'trust-check-'))
  const store=new Store(join(root,'store.json'))
  const server=validateServer({id:'a',host:'[2001:db8::1]',port:2200,user:'dev',name:'mock',authType:'sshAgent'})
  await store.update(data=>data.servers.push(server))
  const wb=new Workbench(store,()=>{})
  const env={now:1,presented:key(1),known:[],count:0,wb,store}
  const trust=new HostTrust(wb,root,async()=>{
    assert.equal(wb.available,11)
    env.count++
    return env.presented
  },async s=>s.knownHostsPath?parseHostKeys(await readFile(s.knownHostsPath,'utf8')):env.known,()=>env.now)
  const request={serverId:'a',connectionVersion:connectionVersion(server)}
  env.inspect=()=>trust.inspect(request,signal)
  env.confirm=(result,fields={})=>trust.confirm({...request,token:result.token,expected:result.fingerprint,...fields},signal)
  env.trust=trust
  return env
}
test('trust requires exact independent confirmation, rechecks the host and writes only its scoped record',async()=>{
  const e=await setup()
  const first=await e.inspect()
  assert.equal(first.state,'new')
  assert.equal(first.fingerprint,fingerprint(key(1)))
  await assert.rejects(e.confirm(first,{expected:'SHA256:other'}),/不一致/)
  const saved=await e.confirm(first)
  assert.equal(e.count,2)
  assert.equal(e.wb.available,12)
  assert.equal(await readFile(saved.knownHostsPath,'utf8'),'[2001:db8::1]:2200 ssh-ed25519 '+key(1).data+'\n')
  await assert.rejects(e.confirm(first),/过期/)
  assert.equal((await e.trust.inspect({serverId:'a',connectionVersion:saved.connectionVersion},signal)).state,'trusted')
  await assert.rejects(e.inspect(),/已变化/)
})
test('changed, revoked and trusted keys cannot be silently replaced',async()=>{
  const e=await setup()
  e.known=[key(2)]
  const change=await e.inspect()
  assert.equal(change.state,'changed')
  await assert.rejects(e.confirm(change),/未确认/)
  e.known.push({...key(1),revoked:true})
  await assert.rejects(e.confirm(change,{rotate:true}),/已变化/)
  const result=await e.inspect()
  assert.equal(result.state,'revoked')
  assert.ok(!result.token)
  await assert.rejects(checkRevocation({knownHostsPath:'mock'},async s=>s.knownHostsPath?[key(1)]:e.known),/撤销/)
  e.known=[key(1)]
  assert.equal((await e.inspect()).state,'trusted')
  e.known=[key(2)]
  assert.ok((await e.confirm(await e.inspect(),{rotate:true})).knownHostsPath)
})
test('stale, swapped, expired, busy and edited sessions cannot confer trust',async()=>{
  const e=await setup()
  const first=await e.inspect()
  e.now+=120000
  await assert.rejects(e.confirm(first),/过期/)
  const next=await e.inspect()
  e.presented=key(2)
  await assert.rejects(e.confirm(next),/两次/)
  const before=await e.inspect()
  for (const host of ['changed.invalid','[2001:db8::1]']) await e.store.update(d=>{d.servers[0].host=host})
  await assert.rejects(e.confirm(before),/已更改/)
  for(let i=0;i<12;i++)e.wb.sessions.set(i,{})
  await assert.rejects(e.inspect(),/已满/)
  assert.equal((await e.store.read()).servers[0].knownHostsPath,'')
  assert.throws(()=>publicKey(Buffer.alloc(2)),/格式/)
})
test('loopback SSH host key inspection terminates before client authentication',async t=>{
  const pair=utils.generateKeyPairSync('ed25519')
  let attempts=0
  const server=new Server({hostKeys:[pair.private]},client=>{
    client.on('error',()=>{})
    client.on('authentication',ctx=>{attempts++;ctx.reject()})
  })
  await new Promise((resolve,reject)=>server.once('error',reject).listen(0,'127.0.0.1',resolve))
  t.after(()=>server.close())
  const actual=await readPresentedKey({host:'127.0.0.1',port:server.address().port,user:'fixture'},AbortSignal.timeout(3000))
  assert.equal(actual.data,pair.public.split(' ')[1])
  const {wb,store}=await setup()
  const target=await store.saveServer({id:'a',name:'test',host:'127.0.0.1',port:server.address().port,user:'fixture',authType:'sshAgent'})
  const dir=await mkdtemp(join(tmpdir(),'trust record 测试-'))
  const trust=new HostTrust(wb,dir,readPresentedKey,async value=>value.knownHostsPath ? hostKeys(value) : [])
  const request={serverId:'a',connectionVersion:connectionVersion(target)}
  const proposal=await trust.inspect(request,signal)
  const saved=await trust.confirm({...request,expected:fingerprint(actual),token:proposal.token},signal)
  const known=await readFile(saved.knownHostsPath,'utf8')
  assert.equal(trustedKeys(known)(Buffer.from(actual.data,'base64')),true)
  assert.equal(trustedKeys(known)(Buffer.from(key(1).data,'base64')),false)
  const result=await trust.inspect({serverId:'a',connectionVersion:saved.connectionVersion},signal)
  assert.equal(result.state,'trusted')
  assert.equal(attempts,0)
})
test('SFTP diagnostics separate browsing from safe upload support',async()=>{
  const {wb,store}=await setup()
  wb.connect=async slot=>({id:slot.id,uploadSupported:false})
  const result=await connectionCheck(wb,'a',connectionVersion((await store.read()).servers[0]),'files',signal)
  assert.equal(result.status,'passed')
  assert.equal(result.uploadSupported,false)
  assert.equal(wb.available,12)
})
test('reverting a connection cannot restore old streams or stale hardware and diagnostic results',async()=>{
  const {wb,store}=await setup()
  const [saved]=(await store.read()).servers
  let closed=0
  wb.sessions.set('shell',{server:saved,kind:'ssh',version:connectionVersion(saved),
    authorizationId:saved.authorizationId,stream:{close(){closed++}}})
  await store.saveServer({...saved,name:'display only'})
  wb.inventoryChanged((await store.read()).servers)
  assert.equal(closed,0)
  await store.saveServer({...saved,port:22})
  await store.saveServer(saved)
  wb.inventoryChanged((await store.read()).servers)
  assert.equal(closed,1)
  assert.throws(()=>wb.input('shell','do not forward'),/连接已关闭/)
  await assert.rejects(store.recordConnection(saved,{status:'passed'}),/发生变化/)
  await assert.rejects(store.recordHardware(saved,{status:'passed'}),/发生变化/)
})
