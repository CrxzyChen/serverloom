const test = require('node:test')
const assert = require('node:assert/strict')
const { Scheduler, nextRun, validateTask } = require('../electron/scheduler.cjs')
const { Store } = require('../electron/store.cjs')
const { mkdtemp } = require('node:fs/promises')
const { tmpdir } = require('node:os')
const { join } = require('node:path')
class MemoryStore {
  constructor(data = {}) { this.data = { servers: [], schedules: [], runs: [], ...data }; this.queue = Promise.resolve() }
  async read() { await this.queue; return structuredClone(this.data) }
  update(fn) { const job = this.queue.then(() => { const copy = structuredClone(this.data); const result = fn(copy); this.data = copy; return result }); this.queue = job.catch(() => {}); return job }
}
const at = Date.parse('2026-09-14T10:00:00Z')
const task = (extra = {}) => ({ name:'巡检', prompt:'查看硬件', timezone:'Asia/Shanghai', rule:{type:'interval', at:new Date(at).toISOString(), minutes:5}, serverIds:[], conversationMode:'new', operations:'readonly', missedPolicy:'once', notification:'attention', timeoutMinutes:5, enabled:true, ...extra })
const until = async fn => { for(let i=0;i<100;i++) { if(await fn())return; await new Promise(r=>setTimeout(r,5)) }; throw new Error('condition timed out') }
test('calendar schedules use explicit timezone and handle DST gaps/folds', () => {
  assert.equal(nextRun({type:'daily',time:'09:00'},'Asia/Shanghai',at),'2026-09-15T01:00:00.000Z')
  assert.equal(nextRun({type:'weekly',time:'09:00',days:[1]},'Asia/Shanghai',at),'2026-09-21T01:00:00.000Z')
  assert.equal(nextRun({type:'daily',time:'02:30'},'America/New_York',Date.parse('2026-03-08T05:00Z')),'2026-03-09T06:30:00.000Z')
  assert.equal(nextRun({type:'daily',time:'01:30'},'America/New_York',Date.parse('2026-11-01T05:31Z')),'2026-11-02T06:30:00.000Z')
})
test('validation rejects missing targets and invalid timing', () => {
  assert.throws(()=>validateTask(task({serverIds:['missing']}),{servers:[]},at),/服务器/)
  assert.throws(()=>validateTask(task({rule:{type:'interval',minutes:0,at:new Date(at).toISOString()}}),{servers:[]},at),/间隔/)
})
test('only existing compatible threads may be bound to a schedule, including a global thread', async () => {
  const store = new MemoryStore({
    servers: [{id:'a'}, {id:'b'}],
    chatThreads: { global: {threadId:'thread-1',serverId:''}, bound: {threadId:'thread-2',serverId:'b'}, unsent: {} }
  })
  const scheduler = new Scheduler(store, async () => {}, undefined, undefined, () => at)
  const existing = task({serverIds:['a'], conversationMode:'existing', conversationId:'global'})
  const saved = await scheduler.save(existing)
  assert.equal(saved.conversationId, 'global')
  await assert.rejects(scheduler.save({...existing, conversationId:'bound'}), /授权范围/)
  await assert.rejects(scheduler.save({...existing, conversationId:'unsent'}), /发送一次/)
  await assert.rejects(scheduler.save({...existing, conversationId:'missing'}), /发送一次/)
  await assert.rejects(scheduler.save({...existing, conversationId:['global']}), /会话 ID/)
  await assert.rejects(scheduler.save({...existing, serverIds:'a'}), /列表无效/)
  await scheduler.save({...existing, conversationId:'bound',serverIds:['a','b']})
  assert.deepEqual((await scheduler.snapshot({includeBindings:true})).bindings, {global:'',bound:'b'})
  assert.equal((await scheduler.snapshot()).bindings, undefined)
})
test('missed intervals catch up only once and persist a future deadline', async () => {
  const store=new MemoryStore(), scheduler=new Scheduler(store,async()=>({text:'ok'}),undefined,undefined,()=>at)
  await scheduler.init(); const t=await scheduler.save(task()); scheduler.clock=()=>at+3600000
  await Promise.all([scheduler.tick(),scheduler.tick()]); await until(async()=>(await scheduler.snapshot()).runs[0]?.status==='completed')
  const s=await scheduler.snapshot(); assert.equal(s.runs.length,1); assert.equal(s.tasks[0].nextRunAt,'2026-09-14T11:05:00.000Z'); assert.equal(s.runs[0].scheduleId,t.id)
  await scheduler.shutdown()
})
test('manual and scheduled requests share one serial executor; cancellation advances queue', async () => {
  const store=new MemoryStore(); let concurrent=0,max=0
  const scheduler=new Scheduler(store,async(run,signal)=>{concurrent++;max=Math.max(max,concurrent);try{await new Promise((resolve,reject)=>{if(run.source==='manual')resolve();else signal.addEventListener('abort',()=>reject(signal.reason),{once:true})});return{text:'done'}}finally{concurrent--}},undefined,undefined,()=>at)
  await scheduler.init();const t=await scheduler.save(task());const first=await scheduler.runNow(t.id)
  await until(()=>scheduler.current?.id===first.id)
  await assert.rejects(()=>scheduler.runNow(t.id),/队列/)
  const second=await scheduler.manual({conversationId:'test',text:'hello'});await scheduler.cancel(first.id)
  await until(async()=>(await scheduler.snapshot()).runs.find(r=>r.id===second.runId)?.status==='completed')
  assert.equal(max,1);assert.equal((await scheduler.snapshot()).runs[0].status,'interrupted');await scheduler.shutdown()
})
test('restart marks uncertain runs interrupted without replay; skip policy records skipped', async () => {
  const t=validateTask(task({missedPolicy:'skip'}),{servers:[]},at)
  const store=new MemoryStore({schedules:[t],runs:[{id:'old',status:'running'}]});let calls=0
  const scheduler=new Scheduler(store,async()=>{calls++},undefined,undefined,()=>at+3600000)
  await scheduler.init();const s=await scheduler.snapshot();assert.equal(s.runs[0].status,'interrupted');assert.equal(s.runs[1].status,'skipped');assert.equal(calls,0);await scheduler.shutdown()
})
test('timeout interrupts a run and records the timeout reason',async t=>{
  t.mock.timers.enable({apis:['setTimeout']})
  const store=new MemoryStore(),scheduler=new Scheduler(store,async(run,signal)=>new Promise((resolve,reject)=>signal.addEventListener('abort',()=>reject(signal.reason),{once:true})),undefined,undefined,()=>at)
  await scheduler.init();const saved=await scheduler.save(task({timeoutMinutes:1}));await scheduler.runNow(saved.id)
  for(let i=0;i<10;i++)await new Promise(r=>setImmediate(r))
  t.mock.timers.tick(60000)
  for(let i=0;i<10;i++)await new Promise(r=>setImmediate(r))
  const run=(await scheduler.snapshot()).runs[0];assert.equal(run.status,'interrupted');assert.match(run.error,/超时/);await scheduler.shutdown()
})


test('update hold finishes current run, preserves queued work and resumes only proven queued runs', async () => {
  const store=new MemoryStore();let finish;const calls=[]
  const first=new Scheduler(store,async run=>{calls.push(run.id);await new Promise(r=>{finish=r});return{text:'done'}})
  await first.init();await first.manual({conversationId:'one',text:'first'})
  await until(()=>!!finish);const second=await first.manual({conversationId:'two',text:'second'})
  first.suspendForUpdate();await assert.rejects(()=>first.manual({conversationId:'three',text:'blocked'}),/更新/)
  finish();await until(()=>!first.draining);assert.equal(calls.length,1)
  await first.preserveForUpdate();clearInterval(first.timer)
  await store.update(d=>d.runs.push({id:'uncertain',status:'running'}))
  const restored=new Scheduler(store,async run=>{calls.push(run.id);return{text:'resumed'}})
  await restored.init();await until(async()=>(await restored.snapshot()).runs.find(r=>r.id===second.runId)?.status==='completed')
  assert.equal(calls.length,2);assert.equal((await restored.snapshot()).runs.find(r=>r.id==='uncertain').status,'interrupted')
  assert.equal((await store.read()).scheduler.updateResume,undefined);await restored.shutdown()
})

test('cancel update hold resumes queue without changing persistent scheduler pause', async()=>{
  const store=new MemoryStore({scheduler:{paused:true}}),scheduler=new Scheduler(store,async()=>({text:'ok'}))
  await scheduler.init();scheduler.suspendForUpdate();await assert.rejects(()=>scheduler.runNow('missing'),/更新/)
  await scheduler.resumeAfterUpdate();assert.equal((await scheduler.snapshot()).paused,true)
  const run=await scheduler.manual({conversationId:'manual',text:'resume'});await until(async()=>(await scheduler.snapshot()).runs.find(r=>r.id===run.runId)?.status==='completed');await scheduler.shutdown()
})
test('manual jobs reject stale choices and snapshot permissions when queued', async t => {
  const store = new MemoryStore({copilotSessions:{chat:{settings:{model:'one', mode:'default', permissionMode:'readonly'}}}})
  let release
  const executed = []
  const scheduler = new Scheduler(store, async run => {
    executed.push(run.value.settings.permissionMode)
    if (executed.length === 1) await new Promise(resolve => { release = resolve })
    return {text:'done'}
  })
  const confirmed = {conversationId:'chat', settings:store.data.copilotSessions.chat.settings, settingsVersion:0}
  await assert.rejects(scheduler.manual({conversationId:'chat', text:'unconfirmed'}), /设置已变化/)
  await scheduler.manual({...confirmed, text:'first'})
  await until(() => !!release)
  t.after(() => { release(); return scheduler.shutdown() })
  await scheduler.manual({...confirmed, text:'second'})
  const changed = {model:'one', mode:'default', permissionMode:'approval'}
  await assert.rejects(scheduler.manual({...confirmed, text:'stale', settings:changed}), /设置已变化/)
  await store.update(data => { data.copilotSessions.chat = {settings:changed, settingsVersion:1} })
  await scheduler.manual({conversationId:'chat', text:'third', settings:changed, settingsVersion:1})
  await store.update(data => { data.copilotSessions.chat.settings.permissionMode = 'default' })
  release()
  await until(() => !scheduler.draining)
  assert.deepEqual(executed, ['readonly', 'readonly', 'approval'])
})
test('a delayed preflight read cannot revive a canceled or paused queued run', async () => {
  for (const action of ['cancel', 'pause']) {
    const store = new MemoryStore({runs:[{id:'test', status:'queued', source:'schedule'}]})
    let release, calls = 0
    const scheduler = new Scheduler(store, async () => { calls++ })
    const read = store.read.bind(store)
    store.read = async () => {
      const data = await read()
      store.read = read
      await new Promise(resolve => { release = resolve })
      return data
    }
    const drain = scheduler.drain()
    await until(() => !!release)
    if (action === 'cancel') await scheduler.cancel('test')
    else await scheduler.pause(true)
    release()
    await drain
    assert.equal(calls, 0)
    assert.equal(store.data.runs[0].status, action === 'cancel' ? 'interrupted' : 'queued')
    assert.equal(scheduler.current, null)
  }
})
test('a stale disk snapshot cannot overwrite a committed cancellation or stall the next job', async () => {
  const file = join(await mkdtemp(join(tmpdir(), 'serverloom-dispatch-')), 'queue.json')
  const store = new Store(file)
  await store.update(data => {
    data.runs = ['first', 'next'].map(id => ({ id, status:'queued', source:'manual' }))
  })
  const calls = []
  const scheduler = new Scheduler(store, async run => { calls.push(run.id); return {text:'ok'} })
  const read = store.read.bind(store)
  const snapshot = Promise.withResolvers(), resume = Promise.withResolvers()
  store.read = async () => {
    const captured = await read()
    store.read = read
    snapshot.resolve()
    await resume.promise
    return captured
  }
  const dispatch = scheduler.drain()
  await snapshot.promise
  try {
    await scheduler.cancel('first')
    assert.equal((await new Store(file).read()).runs[0].status, 'interrupted')
  } finally { resume.resolve() }
  await dispatch
  const [first, next] = (await new Store(file).read()).runs
  assert.deepEqual(calls,['next'])
  assert.equal(first.status, 'interrupted')
  assert.equal(first.startedAt, undefined)
  assert.equal(next.status, 'completed')
})
test('cancel while a claim is being persisted stops before the executor starts', async () => {
  const store = new MemoryStore({runs:[{id:'test', status:'queued', source:'manual'}]})
  const update = store.update.bind(store)
  let release, calls = 0
  store.update = async fn => {
    const value = await update(fn)
    if (store.data.runs[0].status === 'running') await new Promise(resolve => { release = resolve })
    return value
  }
  const scheduler = new Scheduler(store, async () => { calls++ })
  const drain = scheduler.drain()
  await until(() => !!release)
  await scheduler.cancel('test')
  release()
  await drain
  assert.equal(calls, 0)
  assert.equal(store.data.runs[0].status, 'interrupted')
  assert.equal(scheduler.current, null)
})
test('saved permission or Plan changes require fresh confirmation at enqueue', async () => {
  const settings = {model:'one', effort:'low', mode:'default', permissionMode:'full'}
  const store = new MemoryStore({copilotSessions:{chat:{settings, settingsVersion:2}}})
  const scheduler = new Scheduler(store, async () => assert.fail('stale settings were executed'))
  const send = (patch, settingsVersion = 2) => scheduler.manual({conversationId:'chat', text:'test', settingsVersion, settings:{...settings,...patch}})
  await assert.rejects(send({permissionMode:'readonly'}), /设置已变化/)
  await assert.rejects(send({permissionMode:undefined}), /设置已变化/)
  await assert.rejects(send({}, 1), /设置已变化/)
  await assert.rejects(send({mode:'plan'}), /设置已变化/)
  assert.equal(store.data.runs.length, 0)
})
test('unversioned legacy full permissions are never inherited from a missing or incomplete selection', async () => {
  const settings = {model:'one', effort:'low', mode:'default', permissionMode:'full'}
  const store = new MemoryStore({copilotSessions:{legacy:{settings}}})
  const scheduler = new Scheduler(store, async () => assert.fail('legacy access was inherited'))
  const base = {conversationId:'legacy', text:'test'}
  for (const patch of [{}, {settings}, {settingsVersion:0}, {settingsVersion:0,settings:{...settings,permissionMode:'readonly'}}]) {
    await assert.rejects(scheduler.manual({...base,...patch}),/设置已变化/)
  }
  assert.equal(store.data.runs.length,0)
})
