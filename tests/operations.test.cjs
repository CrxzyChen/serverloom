const { test } = require('node:test')
const assert = require('node:assert/strict')
const { mkdtemp } = require('node:fs/promises')
const { tmpdir } = require('node:os')
const { join } = require('node:path')
const { Operations, boundHistory } = require('../electron/operations.cjs')
const { cachedInspection, fleetRows, incidentKey, pin, assessReview, describeReview, workflow } = require('../electron/operations.mjs')
const { Store, forRenderer } = require('../electron/store.cjs')
const { InspectionWatch } = require('../electron/inspection-watch.cjs')
const { Inspections } = require('../electron/inspection.cjs')
const { incidentEvidence } = require('../electron/watch-incidents.cjs')

const start = 1797249600
const storage = {
  isEncryptionAvailable: () => true,
  encryptString: s => Buffer.from(s),
  decryptString: b => b.toString()
}
async function setup() {
  const directory = await mkdtemp(join(tmpdir(),'nodetern-ops-'))
  const store = new Store(join(directory,'ledger.json'))
  const server = forRenderer(await store.saveServer({ id:'test', name:'测试主机', host:'node.invalid', user:'tester', port:22, authType:'sshAgent' }))
  const f = { store, server, now:start, value:93, disk:'/data', other:56, calls:0 }
  function status() {
    const at = f.sample || f.now
    return { installed:true, status:{
      protocol:1, schema:2, lastSample:at, config:{intervalSeconds:30,modules:['system']},
      modules:{system:{available:true,collectedAt:at}},
      resources:{sampledAt:at,disks:[{mount:f.disk,usedPercent:f.value},{mount:'/backup',usedPercent:f.other}],diskPartial:f.partial}
    } }
  }
  const inspections = f.inspections = new Inspections(store,{
    workbench:{available:3},
    async lightStatus(id) { assert.equal(id,server.id); f.calls++; return f.read ? f.read() : status() }
  },()=>{})
  const clock = () => f.now
  const watch = f.watch = new InspectionWatch(store,inspections,{clock, automatic:false})
  store.beforeCommit = data => watch.prepare(data)
  store.onInventoryCommitted = (servers,data) => { inspections.inventoryChanged(servers); watch.committed(data) }
  await watch.init()
  await watch.save({ name:'巡检', desktop:false, intervalMinutes:1, targets:[server], thresholds:{ disk:{ high:90,clear:80 } } })
  await watch.tick()
  f.now += 60
  await watch.tick()
  f.event = watch.snapshot().events[0]
  f.key = incidentKey(f.event)
  assert.ok(f.key)
  f.ops = new Operations(store,inspections,watch,storage,clock)
  f.input = () => ({ key:f.key, revision:watch.state.plans[0].revision, head: workflow(watch.state,f.key).head, requestId:'probe' })
  f.target = () => watch.snapshot().plans[0].targets[0]
  return f
}

test('home counts each target once, prioritizes live incidents and separates missing evidence from fresh health',async()=>{
  const f = await setup()
  const s = i => ({...f.server,id:'s'+i,name:'s'+i,connectionVersion:'v'+i})
  const manual = new Map([1,2,3,4,5].map(i=>[pin(s(i)),{state:'ok',lastSample:f.now,checkedAt:f.now,maxAge:30}]))
  manual.get(pin(s(2))).state='timeout'
  manual.get(pin(s(3))).lastSample-=180
  manual.get(pin(s(4))).state='fault'
  manual.get(pin(s(5))).checkedAt+=10
  const rows = fleetRows([s(1),s(2),s(3),s(4),s(5),f.server],f.watch.snapshot(),manual,new Set([pin(s(3))]),f.now)
  assert.equal(rows[0].server.id,'test')
  assert.equal(rows[0].issues[0].stage,'open')
  assert.deepEqual(rows.map(r=>r.bucket),['alert','alert','review','review','review','ok'])
  assert.equal(rows[2].status,'结果已过时')
  assert.equal(rows.find(r=>r.server.id==='s5').status,'时钟待核对')
  const changed={...f.server,authorizationId:'different',connectionVersion:'new'}
  assert.equal(fleetRows([changed],f.watch.snapshot(),manual,new Set([pin(f.server)]),f.now)[0].issues.length,0)
})

test('home restart keeps only numeric readings, never reuses old tickets or claims freshness', async()=>{
  const f=await setup()
  const raw={...f.server,state:'ok',checkedAt:f.now,lastSample:f.now,requestId:'private-ticket',reason:'private-error',
    readings:{cpu:{value:34.5},disk:{value:89.2,source:'/private'},strange:{value:10}}}
  const safe=cachedInspection(raw)
  assert.deepEqual(safe,{state:'ok',checkedAt:f.now,lastSample:f.now,cached:true,
    readings:{cpu:{value:34.5,partial:false},disk:{value:89.2,partial:false}}})
  assert.equal(cachedInspection({state:'running',checkedAt:f.now}),null)
  const manual=new Map([[pin(f.server),safe]])
  const [row]=fleetRows([f.server],{plans:[],events:[]},manual,new Set(),f.now)
  assert.equal(row.bucket,'review')
  assert.equal(row.health.state,'expired')
  assert.equal(row.useManual,true)
  const other={...f.server,authorizationId:'later'}
  assert.equal(fleetRows([other],{plans:[],events:[]},manual,new Set(),f.now)[0].health,undefined)
})

test('a cached pre-intervention sample and a reverted authorization cannot pass a new check',async()=>{
  const f=await setup()
  f.now+=10
  await f.ops.save({...f.input(),stage:'review',text:'just completed'})
  f.sample=f.now-1
  f.value=34
  assert.equal((await f.ops.recheck(f.input())).verdict,'repeated')
  const req={members:[f.server],ids:[f.server.id],groupId:null,requestId:'i1'}
  await f.store.saveServer({...f.server,host:'another.invalid'})
  await f.store.saveServer(f.server)
  const calls=f.calls
  assert.ok((await f.inspections.run(req)).cancelled)
  assert.equal(f.calls,calls)
})

test('encrypted notes and phases persist separately from acknowledgement and typed diagnostic output',async()=>{
  const f = await setup()
  const initial = f.input()
  await f.ops.save({...initial,stage:'working',text:'  private note  '})
  await assert.rejects(f.ops.save({...initial,stage:'open',text:'old edit'}),/重新打开/)
  assert.doesNotMatch(JSON.stringify(await f.store.read()),/private note/)
  assert.ok((await f.store.read()).inspectionWatch.actions[0].sealed)
  assert.equal(f.watch.snapshot().actions[0].sealed, undefined)
  assert.doesNotMatch(incidentEvidence(f.event,f.watch.state.events),/private note/)
  assert.equal(f.target().rules.disk.acknowledgedAt,undefined)
  const fresh = new Operations(f.store,f.inspections,f.watch,storage)
  const history=await fresh.timeline(f.key)
  assert.equal(history.stage,'working')
  assert.equal(history.actions[0].text,'private note')
  assert.equal(history.actions[0].sealed,undefined)
  await assert.rejects(f.ops.save({...f.input(),stage:'recovered',text:''}))
  await assert.rejects(f.ops.save({...f.input(),stage:'working',text:'x'.repeat(361)}))
  await assert.rejects(f.ops.save({...f.input(),stage:'review',text:'\u202E'}))
  const unavailable = new Operations(f.store,f.inspections,f.watch,{isEncryptionAvailable:()=>false})
  await assert.rejects(unavailable.save({...f.input(),stage:'working',text:'hidden'}),/加密/)
  assert.equal((await unavailable.timeline(f.key)).actions[0].unreadable,true)
  await f.ops.save({...f.input(),stage:'review',text:''})
  assert.equal((await fresh.timeline(f.key)).stage,'review')
})

test('single-target recheck respects watermarks, the original volume and the highest other volume, without changing counters',async()=>{
  const f = await setup()
  const before = (await f.store.read()).inspectionWatch.plans[0].targets[0]
  async function check(verdict,step=6) {
    f.now+=step
    const record=await f.ops.recheck(f.input())
    assert.equal(record.verdict,verdict)
    assert.ok(describeReview(record,'disk'))
    assert.deepEqual(f.target(),before)
    assert.equal(f.watch.state.events.length,1)
  }
  await check('repeated',0)
  await check('high')
  f.value=84
  await check('between')
  f.value=72
  f.other=95
  await check('high')
  f.other=55
  f.disk='/other'
  await check('missing')
  f.disk='/data'
  f.partial=true
  await check('missing')
  f.partial=false
  await check('clear')
  await check('repeated',0)
  f.read=()=>{throw Error('private failure')}
  await check('unknown')
  assert.doesNotMatch(JSON.stringify(f.watch.state.actions),/private failure/)
  f.read=null
  f.now+=60
  await f.watch.tick()
  assert.equal(f.target().rules.disk.count,1)
  f.now+=60
  await f.watch.tick()
  assert.equal(f.watch.state.events[0].kind,'recovery')
  assert.equal(incidentKey(f.watch.state.events[0]),f.key)
  assert.equal((await f.ops.timeline(f.key)).active,false)
  await assert.rejects(f.ops.recheck(f.input()),/已变化/)
})

test('cancel, changed authorization, stale revisions and late results cannot write on a detached incident', async()=>{
  const f=await setup()
  const calls=f.calls
  await assert.rejects(f.ops.recheck({...f.input(),key:'other'}))
  await assert.rejects(f.ops.recheck({...f.input(),revision:'old'}))
  const pending=f.ops.recheck(f.input())
  f.inspections.cancel('probe')
  await assert.rejects(pending,/取消/)
  assert.equal(f.calls,calls)
  let started
  const ready=new Promise(resolve=>started=resolve)
  f.read=()=>new Promise(()=>started())
  const delayed=assert.rejects(f.ops.recheck(f.input()),/变化/)
  await ready
  await assert.rejects(f.ops.recheck(f.input()),/手动巡检/)
  await f.store.saveServer({...f.server,host:'updated.invalid'})
  await delayed
  await f.store.saveServer(f.server)
  await assert.rejects(f.ops.save({...f.input(),stage:'working',text:'should not follow'}))
  assert.equal((await f.ops.timeline(f.key)).active,false)
  assert.equal(f.watch.state.actions,undefined)
})

test('active cases survive the event retention limit and closed cases are bounded',async()=>{
  const f=await setup()
  await f.ops.save({...f.input(),stage:'working',text:'keep'})
  await f.watch.edit(state=>{state.events=[]})
  for(let i=0;i<13;i++){ f.now++;await f.ops.recheck(f.input()) }
  const timeline=await f.ops.timeline(f.key)
  assert.equal(timeline.actions.length,12)
  assert.equal(timeline.actions[0].text,'keep')
  const rows=fleetRows([f.server],f.watch.snapshot(),new Map(),new Set(),f.now)
  assert.equal(incidentKey(rows[0].issues[0]),f.key)
  assert.equal(rows[0].issues[0].stage,'working')
  await f.watch.remove(f.watch.state.plans[0])
  assert.deepEqual(f.watch.state.actions,[])
})

test('timeline accepts only pinned, nearby tool actions and no arbitrary command detail',()=>{
  const e={serverId:'a',connectionVersion:'v',authorizationId:'auth',since:start,recoveredAt:start+10}
  const row={kind:'tool',at:new Date(start*1000).toISOString(),title:'命令 · 完成',targets:[{id:'a',version:'v',authorizationId:'auth'}],detail:'hidden'}
  assert.deepEqual(boundHistory([row,{...row,kind:'command'},{...row,at:new Date((start+3600)*1000).toISOString()},
    {...row,targets:[{id:'a',version:'v',authorizationId:'old'}]}],e,start+4000),[{at:start,label:row.title}])
  const file = {...row, kind:'command', activity:'file', title:'不要显示路径'}
  const shell = {...row, kind:'connection', activity:'terminal', title:'不要显示地址'}
  assert.deepEqual(boundHistory([file,shell],e,start+4000).map(x=>x.label),['已完成文件操作','已连接 SSH 终端'])
  assert.equal(assessReview({state:'ok',checks:{query:{stamp:start,failed:false}}},'query',{}).verdict,'clear')
  assert.equal(assessReview({state:'fault',checks:{}},'query',{}).verdict,'unknown')
})
