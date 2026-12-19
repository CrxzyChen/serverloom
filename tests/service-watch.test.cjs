const test = require('node:test')
const assert = require('node:assert/strict')
const { randomUUID } = require('node:crypto')
const { forRenderer, pinTarget } = require('../electron/store.cjs')
const { ServiceFollows, pruneFollows } = require('../electron/service-follows.cjs')
const { ServiceWatch, advance, configure } = require('../electron/service-watch.cjs')
const { historicalState } = require('../electron/backup-center.cjs')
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
      assert.ok(book.decode(f.data.serviceFollows[0]).some(r=>r.watch?.events.some(e=>e.batch===batch)))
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
