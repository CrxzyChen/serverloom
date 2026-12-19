const test = require('node:test')
const assert = require('node:assert/strict')
const { randomUUID } = require('node:crypto')
const { forRenderer, pinTarget } = require('../electron/store.cjs')
const { ServiceFollows, pruneFollows } = require('../electron/service-follows.cjs')
const { ServiceWatch, advance, configure, manage } = require('../electron/service-watch.cjs')
const { category, readingTime, interrupted, activeIncident, matchesBatch,
  serviceTimeline, maintenance, validHealth } = require('../electron/service-health.mjs')
const { historicalState, validateLedger } = require('../electron/backup-center.cjs')
const commands = require('../mobilecore/internal/serviceview/commands.json')
const cases = require('../android/app/src/test/resources/service-watch.json')

const id = 'b'.repeat(64)
const row = kind => ({uid:randomUUID(), kind, id:kind === 'docker'?id:'web.service', name:'web', history:[]})
const source = (entry, sample) => {
  if (sample === 'offline') return
  if (sample === 'denied') return {state:'denied'}
  const map = {
    healthy:['running','healthy'], gapHealthy:['running','healthy'], exit:['exited','',137],
    stopped:['exited','',0], restart:['restarting'], running:['running']
  }
  const [state,health,exit] = map[sample] || ['running','unhealthy']
  const good = ['active','done','ambiguous','wrong','masked'].includes(sample)
  const unit = {state:good?'active':sample === 'inactive'?'inactive':'failed',
    load:sample === 'masked'?'masked':'loaded', result:sample === 'wrong'?'exit-code':'success',
    sub:sample === 'loop'?'auto-restart':sample === 'done'?'exited':sample === 'ambiguous'?'other':'running'}
  return {state:'ok', partial:sample === 'partial', skew:sample === 'skew',
    items:sample === 'missing'?[]:[{id:sample === 'replaced'?'c'.repeat(64):entry.id,name:entry.name,
      ...(entry.kind === 'docker'?{state,health,exit}:unit)}]}
}
for (const {label,kind,samples,expected} of cases) test('service monitor: '+label, () => {
  let time=10000
  const r={...row(kind),watch:configure(null,'on',time)}
  for (const sample of samples.split(' ')) {
    time+={sameBad:0,quickBad:59,backBad:-5,gapBad:1811,gapHealthy:1811}[sample]??900
    r.watch=advance(r,source(r,sample),time,randomUUID())
    // WorkManager and the main process can both restart between reads.
    r.watch=JSON.parse(JSON.stringify(r.watch))
  }
  assert.equal(r.watch.events.map(e=>e.kind === 'alert'?'A':'R').reverse().join(''), expected)
  assert.equal(!!r.watch.since, expected.endsWith('A'))
})

function setup(options={}) {
  const server={id:'host',name:'test',user:'demo',authType:'sshAgent',host:'example.invalid',
    configStatus:'configured',port:22,authorizationId:'original'}
  const f={time:10000, data:{servers:[server],history:[]}, calls:[], notices:[], online:true}
  const store=f.store={read:async()=>structuredClone(f.data), update(fn) {
    const job=this.queue.then(async()=>{
      const data=structuredClone(f.data)
      const result=await fn(data)
      pruneFollows(data)
      f.monitor.prepare(data)
      if (f.failWrite) throw Error('disk')
      f.data=data
      f.monitor.committed(data)
      return result
    })
    this.queue=job.catch(()=>{})
    return job
  }, queue:Promise.resolve()}
  const storage=f.storage={isEncryptionAvailable:()=>true,encryptString:s=>Buffer.from(s),decryptString:b=>b.toString()}
  const book=f.book=new ServiceFollows(store,storage,()=>f.time)
  const target=pinTarget(server)
  const docker=row('docker'), systemd=row('systemd')
  book.save(f.data,target,[docker,systemd])
  const collector={workbench:{available:4,command:async(_,cmd)=>{
    f.calls.push(cmd)
    if (f.disconnect) throw new Error('sensitive')
    return {code:0,stdout:'NT6 '+Math.floor(Date.now()/1000)+'\n'+(cmd===commands.docker?
      id+'|web|running|Up 1 hour ('+(f.ok?'healthy':'unhealthy')+')\n':
      'Id=web.service\nLoadState=loaded\nActiveState=failed\nSubState=failed\nResult=exit-code\n')}
  }},connected:async(host,version,query,settings)=>{
    f.links=(f.links||0)+1
    assert.equal(settings.execOnly,true)
    return query({id:host})
  }}
  f.monitor=new ServiceWatch(book,collector,{automatic:false,clock:()=>f.time,online:()=>f.online,
    notify:(events,batch,fail)=>{
      assert.ok(book.decode(f.data.serviceFollows[0]).some(r=>matchesBatch(r.watch,batch)))
      f.notices.push({events,batch,fail})
    },...options})
  f.settings=(mode='on',kind='docker')=>{
    const r=book.decode(f.data.serviceFollows[0]).find(x=>x.kind===kind)
    return {...forRenderer(server),uid:r.uid,revision:r.watch?.revision||'',mode}
  }
  f.toggle=(...args)=>f.monitor.change(f.settings(...args))
  f.watch=(kind='docker')=>book.decode(f.data.serviceFollows[0]).find(x=>x.kind===kind)?.watch
  f.run=async (delta=900)=>{f.time+=delta;await f.monitor.tick()}
  return f
}

test('upgrade is off, settings are pinned, scheduled checks never replace the foreground picker',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.run(0)
  assert.equal(f.calls.length,0)
  const settings=f.settings()
  await assert.rejects(f.monitor.change({...settings,mode:'bad'}))
  await assert.rejects(f.monitor.change({...settings,authorizationId:'stale'}))
  await assert.rejects(f.monitor.change({...settings,uid:'missing'}))
  await f.monitor.change({...settings,events:['forged'],since:1,command:'ignored'})
  await assert.rejects(f.monitor.change(settings))
  f.book.latest={requestId:'manual'}
  await f.run(0)
  await f.run(899)
  assert.deepEqual(f.calls,[commands.docker])
  assert.equal(f.watch().events.length,0)
  assert.equal(f.book.latest.requestId,'manual')
  await f.run(1)
  await f.run()
  assert.equal(f.notices.length,1)
  assert.deepEqual(f.notices[0].events,['alert'])
  const opened=f.watch().since
  assert.equal(f.watch().events[0].delivery,'posted')
  await f.monitor.init()
  await f.run(0)
  assert.equal(f.calls.length,3)
  f.ok=true
  await f.run()
  await f.run()
  assert.equal(f.notices.length,2)
  assert.equal(f.watch().events[0].since,opened)
  assert.equal(f.watch().since,0)
  assert.equal(f.watch().events[0].kind,'recovery')
  assert.equal(f.monitor.snapshot().open,0)
})

test('both opted sources share one connection and a single privacy-preserving notification',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  await f.toggle('on','systemd')
  await f.run(0)
  await f.run()
  assert.equal(f.links,2)
  assert.deepEqual(f.calls,[commands.docker,commands.systemd,commands.docker,commands.systemd])
  assert.equal(f.monitor.snapshot().open,2)
  assert.equal(f.notices.length,1)
  assert.deepEqual(f.notices[0].events,['alert','alert'])
  assert.doesNotMatch(JSON.stringify(f.monitor.snapshot()),/web|host|example|authorizationId|sealed/)
  f.notices[0].fail()
  await f.store.queue
  assert.equal(f.watch().events[0].delivery,'failed')
  await f.run()
  assert.equal(f.notices.length,1)
})

test('pausing drops a pending change but preserves incidents, silence records without replay',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle('silent')
  await f.run(0)
  await f.toggle('pause')
  await f.run()
  assert.equal(f.calls.length,1)
  await f.toggle('silent')
  await f.run(0)
  assert.equal(f.watch().since,0)
  await f.run()
  assert.equal(f.watch().events[0].delivery,'muted')
  await f.toggle('pause')
  assert.ok(f.watch().since)
  await f.toggle()
  await f.run()
  assert.equal(f.notices.length,0)
  const restored=historicalState(f.data,100)
  assert.equal(f.book.decode(restored.serviceFollows[0])[0].watch.enabled,false)
})

test('stopping, auth changes and unfollowing cancel in-flight work and discard late responses',async()=>{
  for(const op of ['pause','remove','inventory','suspend','shutdown','scheduler']){
    let entered, request
    const start=new Promise(resolve=>{entered=resolve})
    const f=setup({probe:(_,target,signal)=>{
      request=signal
      entered()
      return new Promise(()=>{})
    }})
    await f.monitor.init()
    await f.toggle()
    const work=f.run(0)
    await start
    if (op==='pause') await f.toggle('pause')
    if (op==='remove') await f.book.change({...f.settings(),serviceId:id,kind:'docker',remove:f.settings().uid})
    if (op==='inventory') await f.store.update(d=>{d.servers[0].authorizationId='changed'})
    if (op==='suspend') f.monitor.suspend('sleep')
    if (op==='shutdown') f.monitor.shutdown()
    if (op==='scheduler') await f.store.update(d=>{d.scheduler={paused:true}})
    assert.equal(request.aborted,true,op)
    await work
    assert.equal(f.notices.length,0)
    assert.equal(f.monitor.snapshot().running,0)
    if (op==='inventory') assert.equal(f.data.serviceFollows.length,0)
    else assert.ok(!f.watch()?.checkedAt)
  }
})

test('storage and network failures, unavailable slots and timeouts do not imply recovery',async()=>{
  const f=setup({timeout:15})
  await f.monitor.init()
  await f.toggle()
  f.online=false
  await f.run(0)
  assert.equal(f.monitor.snapshot().offline,true)
  f.online=true
  f.monitor.collector.workbench.available=0
  await f.run(0)
  assert.equal(f.calls.length,0)
  f.monitor.collector.workbench.available=1
  await f.run()
  f.failWrite=true
  await f.run()
  assert.equal(f.notices.length,0)
  assert.match(f.monitor.snapshot().error,/保存/)
  f.failWrite=false
  await f.run(30)
  assert.equal(f.notices.length,1)
  f.ok=true
  await f.run()
  f.monitor.probe=()=>new Promise(()=>{})
  await f.run()
  assert.equal(f.watch().status,'查询超时')
  assert.ok(f.watch().since)
  assert.equal(f.watch().pendingAt,0)
  f.storage.decryptString=()=>{throw Error('private')}
  await f.monitor.init()
  assert.match(f.monitor.snapshot().error,/解密/)
  assert.equal(f.monitor.snapshot().count,0)
})

test('bounded history, matched opening, muted and unsupported desktop delivery',()=>{
  const r={...row('docker'),watch:configure(null,'on',1000)}
  for(let i=0;i<40;i++)r.watch=advance(r,source(r,i%4<2?'bad':'healthy'),2000+i*900,randomUUID(),false)
  assert.equal(r.watch.events.length,12)
  assert.equal(r.watch.events[0].since,r.watch.events[1].at)
  assert.equal(r.watch.events[0].delivery,'unsupported')
  assert.equal(r.watch.events[0].batch,'')
})

test('a malformed or incomplete record cannot grant access or repeatedly arm a timer',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  const group=f.data.serviceFollows[0]
  const rows=f.book.decode(group)
  delete rows[0].watch.due
  f.book.save(f.data,group.target,rows)
  await f.monitor.init()
  await f.run()
  assert.equal(f.calls.length,0)
  assert.equal(f.monitor.snapshot().count,0)
  assert.match(f.monitor.snapshot().error,/解密/)
})

test('a clock rollback schedules the next sample normally without spin or false confirmation',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  await f.run(0)
  await f.run(-3600)
  assert.equal(f.watch().status,'本机时间待核对')
  assert.equal(f.watch().due,f.time+900)
  await f.run(1)
  assert.equal(f.calls.length,2)
  assert.equal(f.notices.length,0)
})

test('enrolling a second service does not force a premature confirmation on the first',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  await f.run(0)
  await f.run(120)
  await f.toggle('on','systemd')
  await f.run(0)
  assert.deepEqual(f.calls,[commands.docker,commands.systemd])
  assert.equal(f.notices.length,0)
  await f.run(780)
  assert.deepEqual(f.calls,[commands.docker,commands.systemd,commands.docker])
  assert.equal(f.notices.length,1)
  await f.run(120)
  assert.equal(f.notices.length,2)
})

for (const c of require('../android/app/src/test/resources/service-health.json')) test('monitor health: '+c.label, () => {
  const start=100000
  const r={...row('docker'),watch:configure(null,'on',start)}
  let now=start, gapCount=0
  for (const step of c.steps.split(' ')) {
    const [sample,t]=step.split('@')
    now=start+Number(t)
    const batch=randomUUID()
    if(sample==='quiet') r.watch=manage(r.watch,'maintenance',60,now)
    else if(sample==='mute') r.watch=manage(r.watch,'mute',0,now)
    else if(sample==='pause') r.watch=configure(r.watch,'pause',now)
    else if(sample==='resume') r.watch=configure(r.watch,'on',now)
    else if(sample!=='wait') r.watch=advance(r,source(r,sample),now,batch)
    if(r.watch.health.gap?.batch===batch) gapCount++
    r.watch=JSON.parse(JSON.stringify(r.watch))
    assert.ok(validHealth(r.watch))
  }
  const w=r.watch
  assert.equal(category(w,now),c.category)
  assert.equal(readingTime(w),c.valid<0?0:start+c.valid)
  assert.equal(interrupted(w,now),c.interrupted)
  assert.equal(w.health.gap?.delivery||'',c.gap)
  assert.equal(w.health.gap?.end||0,c.end?start+c.end:0)
  assert.equal(gapCount,c.gap==='pending'?1:0)
  assert.equal(!!activeIncident(w),c.open)
  const bins=serviceTimeline(w,now)
  assert.equal(bins.length,24)
  assert.equal(serviceTimeline(w,now,7).length,28)
  assert.equal(bins.some(b=>b.gaps.length),!!c.gap || c.interrupted)
})

test('a single offline interruption is persisted, acknowledged and never replayed on restart',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  await f.run(0)
  f.online=false
  await f.run(1810)
  assert.equal(f.notices.length,0)
  await f.run(1)
  const entry=f.watch(), serial=f.monitor.snapshot().serial
  assert.equal(entry.checkedAt,11811)
  assert.equal(readingTime(entry),10000)
  assert.equal(f.monitor.snapshot().health.lost,1)
  assert.equal(entry.pendingAt,0)
  assert.equal(entry.health.gap.delivery,'posted')
  assert.equal(f.monitor.snapshot().health.interrupted,1)
  assert.deepEqual(f.notices.map(n=>n.events),[['gap']])
  await f.run(120)
  assert.equal(f.monitor.snapshot().serial,serial)
  await f.monitor.init()
  await f.run(1800)
  assert.equal(f.notices.length,1)
  assert.equal(f.calls.length,1)
  f.online=true
  await f.run(30)
  assert.equal(f.watch().since,0)
  assert.equal(f.watch().health.gap.end,f.time)
  assert.ok(matchesBatch(f.watch(),f.notices[0].batch))
  await f.run()
  assert.deepEqual(f.notices.map(n=>n.events),[['gap'],['alert']])
  assert.equal(f.monitor.snapshot().health.interrupted,0)
})

test('handling stays bound to one confirmed alert across recovery and recurrence',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  await f.run(0)
  await f.run()
  const since=f.watch().since
  const edit=(value,at=since)=>f.monitor.manage({items:[{...f.settings(),since:at}],action:'stage',value})
  await assert.rejects(edit('closed'))
  await assert.rejects(edit('working',since-1))
  for(const stage of ['acknowledged','working','review']) {
    await edit(stage)
    assert.equal(activeIncident(f.watch()).stage,stage)
    assert.equal(f.watch().since,since)
  }
  f.ok=true
  await f.run()
  await f.run()
  assert.equal(f.watch().since,0)
  assert.equal(f.watch().events[1].stage,'review')
  await assert.rejects(edit('working'))
  f.ok=false
  await f.run()
  await f.run()
  await assert.rejects(edit('working'))
  assert.equal(activeIncident(f.watch()).stage,undefined)
  assert.equal(f.notices.length,3)
})

test('maintenance keeps all evidence and expiry and early cancellation only allow new events',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  const quiet=value=>f.monitor.manage({items:[f.settings()],action:'maintenance',value})
  await assert.rejects(quiet(1))
  await quiet(30)
  await f.run(0)
  await f.run()
  assert.equal(f.watch().events[0].delivery,'maintenance')
  assert.equal(f.notices.length,0)
  assert.equal(f.monitor.snapshot().health.quiet,1)
  await f.run()
  assert.equal(f.notices.length,0)
  assert.equal(f.monitor.snapshot().health.quiet,0)
  f.ok=true
  await quiet(60)
  await f.run()
  await quiet(0)
  assert.ok(!maintenance(f.watch(),f.time))
  await f.run()
  assert.deepEqual(f.notices.map(n=>n.events),[['recovery']])
  assert.equal(f.watch().events[1].delivery,'maintenance')
})

test('a multi-host preview rejects changed pins, duplicate IDs and stale settings atomically',async()=>{
  const f=setup()
  const other={...f.data.servers[0],id:'second',authorizationId:'different'}
  f.data.servers.push(other)
  const another=row('docker')
  f.book.save(f.data,pinTarget(other),[another])
  await f.monitor.init()
  const first=f.settings()
  const last={...forRenderer(other),uid:another.uid,revision:''}
  const submit=(items,action='enable')=>f.monitor.manage({items,action})
  const before=structuredClone(f.data)
  for(const list of [[],[first,first],[first,{...last,revision:'expired'}],[first,{...last,authorizationId:'other'}],
    [first,{...last,connectionVersion:'old'}],Array(257).fill(first)]) {
    await assert.rejects(submit(list))
    assert.deepEqual(f.data,before)
  }
  f.failWrite=true
  await assert.rejects(submit([first,last]))
  assert.deepEqual(f.data,before)
  f.failWrite=false
  const saved=await submit([first,last])
  assert.equal(f.monitor.snapshot().count,2)
  const selected=[first,last].map(item=>({...item,revision:saved.rows.find(r=>r.uid===item.uid).watch.revision}))
  await assert.rejects(submit([selected[0],last],'pause'))
  assert.equal(f.monitor.snapshot().count,2)
  await submit(selected,'pause')
  assert.equal(f.monitor.snapshot().paused,2)
  await f.run()
  assert.equal(f.calls.length,0)
})

test('a full 256-service batch fits the backup and restores all histories with monitoring off',async()=>{
  const f=setup(), items=[]
  f.time=1797000000
  const sample={...row('docker'),watch:configure(null,'on',f.time)}
  // Fill the seven-day record, including 112 pairs of stop/start markers.
  for(let i=0;i<672;i++){
    if(i%6===0){
      sample.watch=configure(sample.watch,'pause',f.time+60)
      sample.watch=configure(sample.watch,'on',f.time+120)
    }
    f.time+=900
    sample.watch=advance(sample,source(sample,i%4<2?'exit':'healthy'),f.time,randomUUID())
  }
  assert.equal(sample.watch.health.trace.split(',').length,896)
  assert.equal(sample.watch.events.length,12)
  for(let h=0;h<8;h++){
    const server=h?{...f.data.servers[0],id:'host-'+h,authorizationId:randomUUID()}:f.data.servers[0]
    if(h) f.data.servers.push(server)
    const rows=Array.from({length:32},(_,n)=>{
      const uid=randomUUID(), revision=randomUUID()
      items.push({...forRenderer(server),uid,revision})
      return {...sample,uid,id:n.toString(16).padStart(64,'b'),watch:{...sample.watch,revision}}
    })
    f.book.save(f.data,pinTarget(server),rows)
  }
  await f.monitor.init()
  assert.equal(f.monitor.snapshot().count,256)
  const quiet=items=>f.monitor.manage({items,action:'maintenance',value:60})
  await assert.rejects(quiet([...items.slice(0,-1),{...items.at(-1),revision:'expired'}]))
  assert.equal(f.monitor.snapshot().health.quiet,0)
  const result=await quiet(items)
  assert.equal(f.monitor.snapshot().health.quiet,256)
  assert.equal(result.rows.length,256)
  const backup=historicalState(validateLedger(f.data,process.cwd()),f.time*1000)
  const restored=backup.serviceFollows.flatMap(group=>f.book.decode(group))
  assert.equal(restored.length,256)
  assert.ok(restored.every(r=>!r.watch.enabled && r.watch.health.trace===sample.watch.health.trace &&
    r.watch.events.length===12))
  assert.equal(f.calls.length,0)
})

test('bounded traces and migration do not turn missing observations into successful checks',()=>{
  const legacy={...configure(null,'on',10000),checkedAt:10001,verdict:'unknown'}
  delete legacy.health
  assert.equal(readingTime(legacy),0)
  assert.equal(readingTime({...legacy,verdict:'bad'}),10001)
  assert.equal(category(legacy,10001),'uncertain')
  const r={...row('docker'),watch:legacy}
  for(let i=0;i<930;i++)r.watch=advance(r,source(r,'healthy'),10002+i,'')
  assert.equal(r.watch.health.trace.split(',').length,896)
  assert.equal(validHealth({...r.watch,health:{...r.watch.health,trace:'credential'}}),false)
  r.watch=advance(r,source(r,'healthy'),999999,'')
  assert.equal(r.watch.health.trace,'999999g')
  assert.equal(serviceTimeline(r.watch,999999,7).filter(b=>b.gaps.length).length,28)
})

test('global pause breaks both confirmation streaks without forgetting open incidents',async()=>{
  const f=setup()
  await f.monitor.init()
  await f.toggle()
  const pause=async()=>{
    await f.store.update(d=>{d.scheduler={paused:true}})
    assert.equal(f.watch().pendingAt,0)
    await f.run(400)
    await f.store.update(d=>{d.scheduler.paused=false})
  }
  await f.run(0)
  await pause()
  await f.run(500)
  assert.equal(f.notices.length,0)
  await f.run()
  assert.equal(f.notices.length,1)
  f.ok=true
  await f.run()
  await pause()
  assert.ok(f.watch().since)
  await f.run(500)
  assert.equal(f.notices.length,1)
  await f.run()
  assert.equal(f.notices.length,2)
})
