const test=require('node:test'),assert=require('node:assert/strict'),{EventEmitter}=require('node:events')
const {createExecutor}=require('../electron/scheduled-executor.cjs')
class Runtime extends EventEmitter{constructor(){super();this.state='ready'}cancelTools(){}stop(){this.state='stopped';this.emit('event',{method:'runtime/status',params:{state:'stopped'}})}async request(method){if(method==='turn/interrupt'){setImmediate(()=>this.event('turn/completed',{turn:{id:'turn',status:'interrupted'}}));return{}}}event(method,params={}){this.emit('event',{method,params:{threadId:'thread',...params}})}}
const run={value:{text:'hello',conversationId:'chat'}},store={read:async()=>({})}
const tick=()=>new Promise(r=>setImmediate(r))
test('execution preserves global bindings and rechecks the real thread against the task allowlist', async () => {
 const r = new Runtime(), submissions = []
 const data = {chatThreads:{chat:{threadId:'thread',serverId:''}}}
 const exec = createExecutor(r, async value => {
  submissions.push(value)
  r.event('turn/completed',{turn:{id:'turn',status:'completed'}})
  return {threadId:'thread',turnId:'turn'}
 }, {read:async()=>data})
 const scheduled = {conversationId:'chat',task:{name:'check',prompt:'check',serverIds:['a'],conversationMode:'existing',operations:'readonly'}}
 const dispatch = () => exec(scheduled, new AbortController().signal, async()=>{})
 await dispatch()
 assert.equal(submissions[0].serverId, '')
 assert.match(submissions[0].text, /\["a"\]/)
 data.chatThreads.chat.serverId = 'b'
 await assert.rejects(dispatch(), /授权范围/)
 data.chatThreads.chat.serverId = 'a'
 await dispatch()
 assert.equal(submissions[1].serverId, 'a')
 delete data.chatThreads.chat
 await assert.rejects(dispatch(), /发送一次/)
 assert.equal(submissions.length, 2)
 assert.equal(r.listenerCount('event'), 0)
})
test('executor buffers events arriving before turn/start response and persists result',async()=>{
 const r=new Runtime(),states=[]
 const exec=createExecutor(r,async()=>{r.event('item/completed',{item:{id:'item',type:'agentMessage',text:'OK'}});r.event('turn/completed',{turn:{id:'turn',status:'completed'}});return{threadId:'thread',turnId:'turn'}},store)
 assert.deepEqual(await exec(run,new AbortController().signal,async(s,p)=>states.push([s,p])),{text:'OK'});assert.equal(states.at(-1)[1].result,'OK');assert.equal(r.listenerCount('event'),0)
})
test('executor waits through multiple approvals and releases only on turn completion',async()=>{
 const r=new Runtime(),states=[],exec=createExecutor(r,async()=>({threadId:'thread',turnId:'turn'}),store)
 let done=false;const p=exec(run,new AbortController().signal,async(s)=>states.push(s)).then(()=>{done=true})
 await tick();r.emit('event',{id:'a',method:'item/commandExecution/requestApproval',params:{threadId:'thread'}});r.emit('event',{id:'b',method:'item/tool/requestUserInput',params:{threadId:'thread'}})
 r.event('serverRequest/resolved',{requestId:'a'});await tick();assert.equal(states.at(-1),'waiting');assert.equal(done,false)
 r.event('serverRequest/resolved',{requestId:'b'});r.event('turn/completed',{turn:{id:'turn',status:'completed'}});await p;assert.equal(states.at(-1),'running')
})
test('executor cancellation waits for interruption and runtime loss fails without replay',async()=>{
 const r=new Runtime(),c=new AbortController(),exec=createExecutor(r,async()=>({threadId:'thread',turnId:'turn'}),store)
 const p=exec(run,c.signal,async()=>{});await tick();c.abort(new Error('cancel'));await assert.rejects(()=>p,/中断/)
 const second=exec(run,new AbortController().signal,async()=>{});await tick();r.stop();await assert.rejects(()=>second,/连接中断/)
})
