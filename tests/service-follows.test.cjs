const assert = require('node:assert/strict')
const test = require('node:test')
const { forRenderer,pinTarget } = require('../electron/store.cjs')
const { ServiceStatus,parseSource } = require('../electron/service-status.cjs')
const { ServiceFollows,pruneFollows,observe } = require('../electron/service-follows.cjs')
const commands = require('../mobilecore/internal/serviceview/commands.json')

const id='a'.repeat(64)
const api={name:'api',state:'running',id,health:'unhealthy',age:'10小时'}
const source=(...items)=>({state:'ok',items})
const row=(item=api,kind='docker')=>({kind,id:item.id,name:item.name,history:[]})
function fixture() {
  const hosts=Array.from({length:9},(_,i)=>({id:'node'+i,host:'host'+i+'.invalid',port:22,
    name:'server'+i,authType:'sshAgent',user:'u',configStatus:'configured',authorizationId:'auth'+i}))
  const data={servers:hosts}
  const store={read:async()=>data,update:async fn=>{const value=fn(data);pruneFollows(data);return value}}
  const storage={isEncryptionAvailable:()=>true,encryptString:s=>Buffer.from(s),decryptString:b=>b.toString()}
  const f={now:1000,data,storage,store,calls:[],input:(index=0)=>({...forRenderer(hosts[index]),requestId:'read'+index,serviceId:id,kind:'docker'})}
  const monitor=f.monitor=new ServiceStatus(store,{
    connected:async(host,version,run)=>{f.calls.push(host);return run({id:host})},
    workbench:{command:async(_,cmd)=>cmd===commands.docker?
      {code:0,stdout:'NT6 '+Math.floor(Date.now()/1000)+'\n'+id+'|api|running|Up 10 hours (unhealthy)\n'}:
      {code:126,stderr:'not allowed private details'}}
  })
  f.book=monitor.follows=new ServiceFollows(store,storage,()=>f.now)
  f.record=async (i,items,partial=false)=>f.book.record(data,
    {id:'read'+i,target:pinTarget(hosts[i]),abort:new AbortController()},
    {at:f.now,docker:{...source(...items),partial}},false)
  return f
}

test('only explicitly selected IDs from a current full read can be saved, on the right host',async()=>{
  const f=fixture(), a=f.input(), b=f.input(1)
  await assert.rejects(f.book.change(a),/重新查询/)
  await f.record(0,[api],true)
  await assert.rejects(f.book.change(a),/重新查询/)
  await f.record(0,[api])
  for(const patch of [{requestId:'old'}, {serviceId:'other'}, {kind:'systemd'}, {authorizationId:'other'}, b])
    await assert.rejects(f.book.change({...a,...patch}),/重新查询/)
  f.now+=91
  await assert.rejects(f.book.change(a),/重新查询/)
  await f.record(0,[api])
  const r=(await f.book.change({...a,name:'untrusted',history:['untrusted']})).rows[0]
  assert.equal(r.name,'api')
  assert.equal(r.live,true)
  assert.doesNotMatch(JSON.stringify(f.book.decode(f.data.serviceFollows[0])),/untrusted|小时/)
  await assert.rejects(f.book.change(a),/重新查询/)
  await f.record(1,[{...api,health:'healthy'}])
  const both=await f.book.change(b)
  assert.deepEqual(both.rows.map(x=>x.tone),['bad','ok'])
  await assert.rejects(f.book.change({...b,remove:r.uid}),/重新查询/)
  const next=await f.book.change({...a,remove:r.uid})
  assert.equal(next.rows.length,1)
  assert.equal(next.rows[0].tone,'ok')
})

test('recreated containers, stopped lists, stale time and missing health never imply a recovery',()=>{
  const start=observe(row(),source(api),1000,false)
  const ok={...api,health:'healthy'}
  assert.match(observe(start,source(ok),1001,true).history[0].text,/观察到恢复/)
  for (const s of [{state:'denied'}, {...source(ok),partial:true}, source(),source({...ok,id:'b'.repeat(64)})]) {
    const missing=observe(start,s,1001,true)
    assert.equal(missing.tone,'unknown')
    assert.equal(missing.id,id)
    assert.equal(missing.last,null)
    if(s.state==='denied'||s.partial)assert.equal(missing.history.length,1)
    if(s.items?.[0]?.id!==id && s.items?.length) assert.equal(missing.status,'同名容器已更换')
    const returned=observe(missing,source(ok),1002,true)
    assert.match(returned.history[0].text,/重新观察/)
  }
  for (const r of [observe(start,source(ok),1301,true),observe(start,source(ok),980,true),
    observe(start,source(ok),1001,false),observe(start,source({...api,health:''}),1001,true)])
    assert.doesNotMatch(r.history[0].text,/恢复/)
})

test('compact history tracks restart counters, deduplicates stable readings and stays bounded',()=>{
  const unit={id:'a.service',name:'a.service',state:'failed',load:'loaded',sub:'failed',restarts:1}
  let record=observe(row(unit,'systemd'),source(unit),1000,false)
  assert.equal(observe(record,source(unit),1001,true).history.length,1)
  for(let i=2;i<=25;i++) record=observe(record,source({...unit,restarts:i}),1000+i,true)
  assert.equal(record.history.length,12)
  assert.equal(record.history[0].text,'重启计数 24 → 25')
  const ok=observe(record,source({...unit,state:'active',sub:'running',restarts:0}),1026,true)
  assert.match(ok.history[0].text,/观察到恢复.*重启计数 25 → 0/)
})

test('a board refresh never connects to a host without a selection and never authorizes new selections',async()=>{
  const f=fixture(),input=f.input()
  f.now=Math.floor(Date.now()/1000)
  await assert.rejects(f.monitor.read(input,true),/关注/)
  assert.deepEqual(f.calls,[])
  await f.monitor.read(input)
  await f.book.change(input)
  const updated=await f.monitor.read(input,true)
  assert.equal(updated.rows[0].live,true)
  assert.equal(f.book.latest,null)
  assert.doesNotMatch(JSON.stringify(updated),/private details|小时/)
  f.monitor.cancel()
  assert.equal((await f.book.list()).rows[0].live,false)
  const reboot=new ServiceFollows(f.store,f.storage)
  assert.equal((await reboot.list()).rows[0].live,false)
  f.data.servers[0].name='renamed'
  pruneFollows(f.data)
  assert.equal((await reboot.list()).rows.length,1)
  f.data.servers[0].authorizationId='new'
  f.monitor.changed(f.data.servers)
  pruneFollows(f.data)
  assert.equal(f.data.serviceFollows.length,0)
  assert.equal(f.book.live.size,0)
  await assert.rejects(f.monitor.read(input,true),/变化/)
})

test('unavailable local protection or wrong record identity does not erase the saved selection',async()=>{
  const f=fixture()
  await f.record(0,[api])
  f.storage.isEncryptionAvailable=()=>false
  await assert.rejects(f.book.change(f.input()),/加密/)
  assert.equal(f.data.serviceFollows,undefined)
  f.storage.isEncryptionAvailable=()=>true
  await f.book.change(f.input())
  const group=f.data.serviceFollows[0]
  group.target=pinTarget(f.data.servers[1])
  const result=await f.book.list()
  assert.match(result.error,/加密/)
  assert.deepEqual(result.rows,[])
  const saved=group.sealed
  await assert.rejects(f.record(1,[api]),/加密/)
  assert.equal(group.sealed,saved)
})

test('stopping a detail view revokes its selection and batch replies contain only the queried host',async()=>{
  const f=fixture()
  f.now=Math.floor(Date.now()/1000)
  for(const i of [0,1]) {
    const input=f.input(i)
    await f.monitor.read(input)
    f.monitor.cancel(input.requestId)
    await assert.rejects(f.book.change(input),/重新查询/)
    await f.monitor.read(input)
    await f.book.change(input)
  }
  assert.equal((await f.monitor.read(f.input(),true)).rows.length,1)
  assert.equal((await f.book.list()).rows.length,2)
  f.monitor.cancel()
  f.monitor.collector.connected=async()=>{throw Error('offline')}
  await assert.rejects(f.monitor.read(f.input(),true),/只读连接/)
  const stopped=await f.book.list()
  assert.equal(stopped.rows.filter(row=>row.failed).length,1)
  assert.equal(stopped.rows.some(row=>row.live),false)
})

test('backup validation rejects duplicate or oversized follow records without requiring the old schema to have any',async()=>{
  const {validateLedger}=require('../electron/backup-center.cjs')
  const f=fixture()
  f.data.history=[]
  assert.equal(validateLedger(f.data),f.data)
  await f.record(0,[api])
  await f.book.change(f.input())
  assert.equal(validateLedger(f.data),f.data)
  const group=f.data.serviceFollows[0]
  for (const records of [[group,group],[{...group,count:33}],[{...group,sealed:''}],
    f.data.servers.map(s=>({...group,target:pinTarget(s),count:32}))]) {
    assert.throws(()=>validateLedger({...f.data,serviceFollows:records}),/台账/)
  }
})

test('limits apply to large lists and across many independent hosts',async()=>{
  const f=fixture()
  const items=Array.from({length:513},(_,i)=>({...api,id:i.toString(16).padStart(64,'0'),name:'app'+i}))
  const raw='NT6 1000\n'+items.map(i=>i.id+'|'+i.name+'|running|Up a minute').join('\n')
  const large=parseSource('docker',{code:0,stdout:raw},1000)
  assert.equal(large.partial,true)
  assert.equal(large.items.length,512)
  for(let host=0;host<9;host++) {
    await f.record(host,items.slice(0,512))
    const add=i=>f.book.change({...f.input(host),serviceId:items[i].id})
    if(host<8) for(let i=0;i<32;i++) await add(i)
    await assert.rejects(add(32),/32.*256/)
  }
  assert.equal((await f.book.list()).rows.length,256)
})
