const test=require('node:test'),assert=require('node:assert/strict')
const {ScheduleApprovals}=require('../electron/schedule-approvals.cjs')
const {executeScheduleTool}=require('../electron/schedule-tools.cjs')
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
