const test=require('node:test')
const assert=require('node:assert/strict')
const {mkdtemp}=require('node:fs/promises')
const {join}=require('node:path')
const {tmpdir}=require('node:os')
const {Store,pinTarget}=require('../electron/store.cjs')
const {manualSettings}=require('../electron/copilot.cjs')
const {ScheduleApprovals}=require('../electron/schedule-approvals.cjs')
const {Scheduler}=require('../electron/scheduler.cjs')
const {ServerTools}=require('../electron/server-tools.cjs')
const {auditedTool}=require('../electron/tool-policy.cjs')
const wait=async predicate=>{
  for(let i=0;i<200;i++){
    if(predicate())return
    await new Promise(resolve=>setTimeout(resolve,10))
  }
  throw Error('timeout')
}
async function setup(){
  const store=new Store(join(await mkdtemp(join(tmpdir(),'sl-tool-scope-')),'store.json'))
  const a=await store.saveServer({id:'a',name:'first',host:'a.invalid',user:'fixture',authType:'sshAgent'})
  const b=await store.saveServer({id:'b',name:'second',host:'b.invalid',user:'fixture',authType:'sshAgent'})
  const events=[],calls=[]
  const approvals=new ScheduleApprovals(e=>events.push(e))
  store.onInventoryCommitted=(_,data)=>approvals.invalidate(data)
  const tools=new ServerTools(store,null,()=>{},async s=>{calls.push(s.id);return {status:'passed',message:'test'}},undefined,
    async s=>{calls.push(s.id);return {status:'completed',stdout:'private-output',exitCode:0}})
  const run={id:'fixture-job',permissionMode:'approval',value:{serverId:'a'},targets:[a,b].map(pinTarget)}
  const {signal}=new AbortController()
  const call=(tool,args,exec)=>auditedTool({store,run,params:{tool,arguments:args},signal,approvals,
    execute:exec|| (action=>tools.execute({tool,arguments:args},signal,undefined,action))})
  const request=async()=>{
    await wait(()=>approvals.pending.size)
    return Array.from(approvals.pending.values())[0].event
  }
  return {store,a,b,run,call,request,approvals,calls}
}
test('new chats require approval, explicit old permissions survive and unsaved escalation is rejected',()=>{
  assert.equal(manualSettings(null,{}).permissionMode,'approval')
  const legacy={model:'one',mode:'default',effort:'low'}
  assert.equal(manualSettings({settings:legacy},{settingsVersion:0,settings:{...legacy,permissionMode:'default'}}).permissionMode,'default')
  for(const permissionMode of ['default','full']) assert.throws(()=>manualSettings(null,{settings:{permissionMode}}),/设置已变化/)
})
test('bound list and fixed queries are scoped. Other hosts require independent approval even in full mode',async()=>{
  const {call,run,approvals,request,calls}=await setup()
  assert.deepEqual((await call('servers_list',{})).servers.map(s=>s.id),['a'])
  await call('servers_test_connection',{id:'a'})
  run.permissionMode='full'
  const first=call('servers_test_connection',{id:'b'})
  const prompt=await request()
  assert.equal(prompt.params.cross,true)
  assert.match(prompt.params.targetLabel,/second.*b\.invalid/)
  assert.deepEqual(calls,['a'])
  approvals.answer(prompt.id,'accept')
  await first
  const again=call('servers_test_connection',{id:'b'})
  approvals.answer((await request()).id,'decline')
  await assert.rejects(again,/拒绝/)
  assert.deepEqual(calls,['a','b'])
})
test('connection changes expire live approvals and reverting a host cannot revive the issued pin',async()=>{
  const {store,a,call,request,approvals,calls}=await setup()
  const result=assert.rejects(call('servers_exec',{id:'a',command:'example',purpose:'test'}),/失效/)
  const prompt=await request()
  await store.saveServer({...a,host:'changed.invalid'})
  await result
  assert.throws(()=>approvals.answer(prompt.id,'accept'),/失效/)
  await store.saveServer(a)
  await assert.rejects(call('servers_test_connection',{id:'a'}),/失效/)
  assert.deepEqual(calls,[])
})
test('recorded operation has request, approval, dispatch and result with no command, purpose or output',async()=>{
  const {call,request,approvals,store}=await setup()
  const result=call('servers_exec',{id:'a',command:'synthetic-private-command',purpose:'private-purpose'})
  approvals.answer((await request()).id,'accept')
  await result
  const audit=(await store.read()).history.reverse()
  assert.deepEqual(audit.map(e=>e.phase),['request','approved','start','complete'])
  assert.equal(new Set(audit.map(e=>e.operationId)).size,1)
  assert.doesNotMatch(JSON.stringify(audit),/private|a\.invalid/)
  const operation=call('servers_exec',{id:'a',command:'test',purpose:'example'},async()=>({status:'timeout'}))
  approvals.answer((await request()).id,'accept')
  await operation
  assert.equal((await store.read()).history[0].phase,'unknown')
})
test('a queued change is interrupted before dispatch, the following job still runs',async()=>{
  const {store,a}=await setup()
  let finish
  const calls=[]
  const scheduler=new Scheduler(store,async job=>{
    calls.push(job.conversationId)
    if (calls.length===1) await new Promise(resolve=>{finish=resolve})
    return {text:'fixture'}
  })
  await scheduler.init()
  await scheduler.manual({conversationId:'first',text:'hold'})
  await wait(()=>finish)
  const queued=await scheduler.manual({conversationId:'second',serverId:'a',text:'queued'})
  await store.saveServer({...a,user:'changed'})
  await store.saveServer(a)
  await scheduler.manual({conversationId:'third',serverId:'a',text:'valid'})
  finish()
  await wait(()=>!scheduler.draining)
  assert.deepEqual(calls,['first','third'])
  assert.equal((await scheduler.snapshot()).runs.find(r=>r.id===queued.runId).status,'interrupted')
  await scheduler.shutdown()
})
test('a schedule is held on connection changes, not on renaming, until a user reviews and saves it',async()=>{
  const {a,store}=await setup()
  const scheduler=new Scheduler(store,async()=>{throw Error('not due')})
  await scheduler.init()
  const task=await scheduler.save({name:'Demo',prompt:'test',rule:{type:'daily',time:'09:00'},timezone:'UTC',serverIds:['a'],
    conversationMode:'new',operations:'readonly',missedPolicy:'skip',notification:'none',timeoutMinutes:1,enabled:true})
  await store.saveServer({...a,name:'renamed'})
  assert.equal((await scheduler.snapshot()).tasks[0].enabled,true)
  await store.saveServer({...a,port:2222})
  const pending=(await scheduler.snapshot()).tasks[0]
  assert.equal(pending.needsReview,true)
  assert.equal(pending.enabled,false)
  await assert.rejects(scheduler.runNow(task.id),/核对/)
  await scheduler.save({...pending,enabled:true})
  assert.equal((await scheduler.snapshot()).tasks[0].needsReview,false)
  await scheduler.shutdown()
})
