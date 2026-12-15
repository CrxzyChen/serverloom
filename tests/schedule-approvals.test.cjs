const test=require('node:test'),assert=require('node:assert/strict')
const {ScheduleApprovals}=require('../electron/schedule-approvals.cjs')
const {executeScheduleTool}=require('../electron/schedule-tools.cjs')
const {ServerTools}=require('../electron/server-tools.cjs')
test('scheduled lists expose only authorized targets and this schedule’s lifecycle', async () => {
 const task = { id:'allowed', serverIds:['a'], operations:'readonly', name:'check', prompt:'private prompt', enabled:true }
 const servers = [
  {id:'a', name:'alpha', host:'alpha.invalid', notes:'private notes', privateKeyPath:'private key', knownHostsPath:'private hosts', lastHardware:{message:'private result'}},
  {id:'b', name:'private server'}
 ]
 const tools = new ServerTools({read: async () => ({servers})})
 const list = {tool:'servers_list', arguments:{}, task:{serverIds:['b']}}
 const result = await tools.execute(list, undefined, task)
 assert.deepEqual(result.servers.map(s => s.id), ['a'])
 assert.equal(result.servers[0].host, 'alpha.invalid')
 assert.doesNotMatch(JSON.stringify(result), /private/)
 assert.deepEqual((await tools.execute(list, undefined, {...task,serverIds:[]})).servers, [])
 assert.deepEqual((await tools.execute(list)).servers, servers)
 await assert.rejects(tools.execute({tool:'servers_test_connection',arguments:{id:'b'}}, undefined, task), /授权范围/)
 const snapshot = {
  tasks:[task, {id:'other',name:'private task'}], current:'private manual', paused:true,
  runs:[
   {id:'one',scheduleId:'allowed',status:'completed',result:'private result',task,error:'private error',conversationId:'private thread'},
   {id:'two',scheduleId:'other',status:'queued',task:{prompt:'private task'}},
   {id:'private manual',source:'manual',value:{text:'private message',attachments:['private file']}}
  ]
 }
 const scheduler = { snapshot: async () => snapshot }
 const schedules = {tool:'schedules_list', arguments:{}}
 const scoped = await executeScheduleTool(scheduler, schedules, task)
 assert.deepEqual(scoped.tasks.map(t => t.id), ['allowed'])
 assert.deepEqual(scoped.runs.map(r => r.id), ['one'])
 assert.equal(scoped.runs[0].status, 'completed')
 assert.equal(scoped.current, null)
 assert.doesNotMatch(JSON.stringify(scoped), /private/)
 assert.deepEqual(await executeScheduleTool(scheduler, schedules), snapshot)
 await assert.rejects(executeScheduleTool(scheduler, {tool:'schedules_run',arguments:{id:'allowed'}}, task), /后台任务/)
})
test('scheduled tools enforce server scope, readonly mode and one-shot approval',async()=>{
 const events=[],guard=new ScheduleApprovals(e=>events.push(e)),controller=new AbortController()
 const run={conversationId:'chat',task:{serverIds:['home'],operations:'readonly'}}
 await assert.rejects(()=>guard.check(run,{tool:'servers_exec',arguments:{id:'home'}},controller.signal),/只读/)
 await assert.rejects(()=>guard.check(run,{tool:'servers_inspect_hardware',arguments:{id:'other'}},controller.signal),/授权范围/)
 await assert.rejects(()=>guard.check(run,{tool:'schedules_save',arguments:{}},controller.signal),/自行修改/)
 run.task.operations='approval'
 const pending=guard.check(run,{threadId:'thread',tool:'servers_exec',arguments:{id:'home',command:'uptime'}},controller.signal)
 assert.equal(guard.pending.size,1);guard.answer(events[0].id,'accept');await pending
 assert.equal(guard.pending.size,0);assert.throws(()=>guard.answer(events[0].id,'accept'),/失效/)
 const rejected=guard.check(run,{threadId:'thread',tool:'servers_exec',arguments:{id:'home'}},controller.signal)
 guard.answer(events.at(-1).id,'decline');await assert.rejects(()=>rejected,/拒绝/)
})
test('canceling queued approval removes it and rejects command',async()=>{
 const guard=new ScheduleApprovals(()=>{}),c=new AbortController()
 const p=guard.check({task:{serverIds:['home'],operations:'approval'}},{tool:'servers_exec',arguments:{id:'home'}},c.signal)
 c.abort(new Error('cancel'));await assert.rejects(()=>p,/cancel/);assert.equal(guard.pending.size,0)
})
test('manual permissions restrict remote commands, client writes and schedule changes', async () => {
 const events = [], guard = new ScheduleApprovals(event => events.push(event)), {signal} = new AbortController()
 const run = {id:'job', conversationId:'chat', permissionMode:'readonly'}
 const change = {threadId:'thread', tool:'servers_upsert', arguments:{name:'updated'}}
 for (const tool of ['servers_list', 'servers_inspect_hardware', 'servers_monitor_query', 'schedules_list']) {
  await guard.check(run, {tool, arguments:{id:'home'}}, signal)
 }
 for (const tool of [change.tool, 'servers_exec', 'servers_select_private_key', 'servers_open_panel', 'schedules_save', 'schedules_run']) {
  await assert.rejects(guard.check(run, {...change, tool}, signal), /只读/)
 }
 for (const mode of ['default', 'full']) {
  run.permissionMode = mode
  await guard.check(run, change, signal)
 }
 assert.equal(events.length, 0)
 run.permissionMode = 'approval'
 const pending = guard.check(run, change, signal)
 const [approval] = events
 assert.equal(approval.conversationId, 'chat')
 assert.deepEqual(approval.params.arguments, change.arguments)
 guard.answer(approval.id, 'accept')
 await pending
 const next = guard.check(run, change, signal)
 assert.notEqual(events.at(-1).id, approval.id)
 guard.answer(events.at(-1).id, 'decline')
 await assert.rejects(next, /拒绝/)
 run.permissionMode = 'full'
 run.task = {serverIds:['home'], operations:'readonly'}
 await assert.rejects(guard.check(run, {...change, arguments:{id:'home'}}, signal), /只读/)
})
test('schedule tool supplies defaults and rejects extra fields',async()=>{
 let saved;const scheduler={save:async v=>{saved=v;return v}}
 await executeScheduleTool(scheduler,{tool:'schedules_save',arguments:{config:JSON.stringify({name:'test',prompt:'hello'})}})
 assert.equal(saved.operations,'readonly');assert.equal(saved.enabled,true)
 await assert.rejects(()=>executeScheduleTool(scheduler,{tool:'schedules_list',arguments:{unexpected:true}}),/字段/)
})
