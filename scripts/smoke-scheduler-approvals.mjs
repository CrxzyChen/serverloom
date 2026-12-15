import {_electron as electron} from 'playwright'
import {mkdir,mkdtemp,readFile} from 'node:fs/promises'
import {resolve} from 'node:path'
import assert from 'node:assert/strict'
await mkdir('artifacts',{recursive:true})
const data=await mkdtemp(resolve('artifacts/scheduler-approval-'))
const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
async function until(page,fn){for(let i=0;i<450;i++){if(await page.evaluate(fn))return;await new Promise(r=>setTimeout(r,100))}throw new Error('Expected scheduler state not reached: '+JSON.stringify(await page.evaluate(()=>window.servers.schedulerSnapshot())))}
let closed=false
try{
 const page=await app.firstWindow();await until(page,async()=>(await window.servers.load()).runtime.state==='ready')
 // Simulate only the external model and remote command. All app queue, IPC,
 // approval, persistence, notification routing and renderer code remain real.
 await app.evaluate(({Notification})=>{
  const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
  const {Runtime}=require(process.cwd()+'/electron/runtime.cjs'),{ServerTools}=require(process.cwd()+'/electron/server-tools.cjs'),{randomUUID}=require('node:crypto')
  global.testCalls=0;global.testNotifications=[];let firstScheduledTurn=true
  Notification.prototype.show=function(){global.testNotifications.push(this)}
  const originalExecute = ServerTools.prototype.execute
  ServerTools.prototype.execute = async function(params, signal, task) {
   if (params.tool === 'servers_list') return originalExecute.call(this, params, signal, task)
   if (params.tool !== 'servers_exec') throw new Error('unexpected fixture tool')
   global.testCalls++
   return {stdout:'MOCK_COMMAND_OK'}
  }
  const original=Runtime.prototype.request
  Runtime.prototype.request=async function(method,p){
   if(method==='model/list')return{data:[{model:'mock-model',displayName:'Mock',isDefault:true,defaultReasoningEffort:'low',supportedReasoningEfforts:[{reasoningEffort:'low'}]}],nextCursor:null}
   if(method==='collaborationMode/list')return{data:[{mode:'default'},{mode:'plan'}]}
   if(method==='account/read')return{account:{type:'chatgpt',email:'test@example.invalid'}}
   if(method==='thread/start')return{thread:{id:randomUUID()}}
   if(method==='thread/resume')return{thread:{id:p.threadId}}
   if(method==='thread/read')return{thread:{turns:[]}}
   if(method==='thread/goal/get')return{goal:null}
   if(method==='turn/start'){
    global.lastTurnPermissions = { sandbox: p.sandboxPolicy, approval: p.approvalPolicy }
    const turnId=randomUUID(),threadId=p.threadId;global.testRuntime=this;this.currentTurn={threadId,turnId};this.emit('event',{method:'turn/started',params:{threadId,turn:{id:turnId}}})
    setTimeout(async()=>{const controller=new AbortController(),key=randomUUID();this.toolCalls.set(key,{controller,threadId,turnId})
     try{if(!p.input[0].text.startsWith('MANUAL_TEST')){
       if (p.input[0].text.startsWith('定时任务')) {
        const list = tool => this.toolHandler({threadId,turnId,tool,arguments:{}},controller.signal)
        global.lists = {servers:await list('servers_list'),schedules:await list('schedules_list')}
       }
       const commands=p.input[0].text.endsWith('READ_SCOPE_ONLY')?[]:firstScheduledTurn?['uptime','hostname']:['uptime'];firstScheduledTurn=false
       await Promise.all(commands.map(command=>this.toolHandler({threadId,turnId,tool:'servers_exec',arguments:{id:global.testServer,command,purpose:'mock approval test'}},controller.signal)))
      }
      if(controller.signal.aborted)return
      this.emit('event',{method:'item/completed',params:{threadId,item:{id:randomUUID(),type:'agentMessage',text:'MOCK_RESULT'}}})
      this.emit('event',{method:'turn/completed',params:{threadId,turn:{id:turnId,status:'completed'}}})
     }catch(e){if(!controller.signal.aborted)this.emit('event',{method:'turn/completed',params:{threadId,turn:{id:turnId,status:'failed',error:{message:e.message}}}})}finally{this.toolCalls.delete(key);this.currentTurn=null}
    },20)
    return{turn:{id:turnId}}
   }
   if(method==='turn/interrupt'){this.cancelTools();this.emit('event',{method:'turn/completed',params:{threadId:p.threadId,turn:{id:p.turnId,status:'interrupted'}}});this.currentTurn=null;return{}}
   return original.call(this,method,p)
  }
 })
 const server=await page.evaluate(()=>window.servers.saveServer({name:'Mock server',host:'example.invalid',user:'test',port:22,authType:'sshAgent',notes:'fixture-private-notes'}))
 await page.evaluate(()=>window.servers.saveServer({name:'fixture-private-server',host:'other.invalid'}))
 await app.evaluate((_,id)=>{global.testServer=id},server.id)
 const task=await page.evaluate(serverId=>window.servers.saveSchedule({name:'审批测试',prompt:'APPROVAL_TEST',timezone:'UTC',rule:{type:'daily',time:'09:00'},serverIds:[serverId],conversationMode:'new',operations:'approval',missedPolicy:'once',notification:'attention',timeoutMinutes:5,enabled:false}),server.id)
 await page.evaluate(id=>window.servers.runSchedule(id),task.id)
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs[0]?.status==='waiting')
 assert.equal(await app.evaluate(()=>global.testCalls),0)
 const lists = await app.evaluate(()=>global.lists)
 assert.deepEqual(lists.servers.servers.map(s=>s.id),[server.id])
 assert.deepEqual(lists.schedules.tasks.map(t=>t.id),[task.id])
 assert.doesNotMatch(JSON.stringify(lists),/fixture-private|APPROVAL_TEST/)
 await page.evaluate(()=>window.servers.windowControl('close'))
 const manual=await page.evaluate(()=>window.servers.send({conversationId:'manual-test',text:'MANUAL_TEST'}))
 assert.equal((await page.evaluate(()=>window.servers.schedulerSnapshot())).runs[1].status,'queued')
 assert.ok(manual.runId)
 await until(page,async()=>{const s=await window.servers.schedulerSnapshot();return s.runs[0]?.status==='waiting'})
 const cards=page.locator('.approval')
 assert.equal(await cards.count(),0)
 await app.evaluate(()=>global.testNotifications.at(-1).emit('click'))
 const uptime=cards.filter({has:page.getByText('uptime',{exact:true})})
 const hostname=cards.filter({has:page.getByText('hostname',{exact:true})})
 await uptime.waitFor();await hostname.waitFor()
 await page.reload()
 await uptime.waitFor();await hostname.waitFor()
 await page.screenshot({path:resolve(data,'scheduler-approval.png')})
 const stale=await page.evaluate(async()=>(await window.servers.load()).approvalSnapshot)
 await uptime.getByRole('button',{name:'批准本次',exact:true}).click()
 await uptime.waitFor({state:'detached'});await hostname.waitFor()
 await app.evaluate(({BrowserWindow},snapshot)=>BrowserWindow.getAllWindows()[0].webContents.send('runtime:event',{method:'test/delayedSnapshot',approvalSnapshot:snapshot}),stale)
 await page.getByRole('button',{name:'新建对话',exact:true}).click()
 assert.equal(await cards.count(),0)
 await app.evaluate(()=>global.testNotifications.at(-1).emit('click'))
 await hostname.waitFor();assert.equal(await cards.count(),1)
 // Feed native command/file requests through the same JSONL parser as the bundled app-server.
 await app.evaluate(()=>{
  const {rpc,currentTurn}=global.testRuntime
  const ids=new Set([781,'mock-native-file'])
  const send=rpc.send
  global.nativeAnswers=[]
  rpc.send=function(message){
   if(!message.result||!ids.delete(message.id))return send.call(this,message)
   global.nativeAnswers.push([message.id,message.result.decision])
   if(!ids.size)rpc.send=send
  }
  const feed=message=>rpc.feed(JSON.stringify(message)+'\n')
  const commandItem={id:'mock-command-item',type:'commandExecution',command:'echo native-approval'}
  feed({method:'item/started',params:{...currentTurn,item:commandItem}})
  feed({id:781,method:'item/commandExecution/requestApproval',params:{...currentTurn,itemId:commandItem.id}})
  feed({id:'mock-native-file',method:'item/fileChange/requestApproval',params:{...currentTurn,itemId:'mock-file-item',reason:'mock file approval'}})
 })
 const command=cards.filter({hasText:'echo native-approval'}),file=cards.filter({hasText:'mock file approval'})
 await command.getByRole('button',{name:'批准本次',exact:true}).click()
 await command.waitFor({state:'detached'});await hostname.waitFor()
 await file.getByRole('button',{name:'拒绝',exact:true}).click()
 await file.waitFor({state:'detached'})
 assert.deepEqual(await app.evaluate(()=>global.nativeAnswers),[[781,'accept'],['mock-native-file','decline']])
 await hostname.getByRole('button',{name:'批准本次',exact:true}).click()
 await cards.waitFor({state:'detached'})
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.every(r=>r.status==='completed'))
 assert.equal(await app.evaluate(()=>global.testCalls),2)
 await page.evaluate(id=>window.servers.runSchedule(id),task.id)
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='waiting')
 await app.evaluate(()=>global.testNotifications.at(-1).emit('click'))
 await page.getByRole('button',{name:'拒绝',exact:true}).click()
 await cards.waitFor({state:'detached'})
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='failed')
 assert.equal(await app.evaluate(()=>global.testCalls),2)
 await page.evaluate(id=>window.servers.runSchedule(id),task.id)
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='waiting')
 await app.evaluate(()=>global.testNotifications.at(-1).emit('click'))
 await uptime.waitFor()
 await page.evaluate(async()=>{const s=await window.servers.schedulerSnapshot();await window.servers.cancelRun(s.runs.at(-1).id)})
 await cards.waitFor({state:'detached'})
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='interrupted')
 assert.equal(await app.evaluate(()=>global.testCalls),2)
 await page.getByRole('button',{name:'新建对话',exact:true}).click()
 const permissions=page.getByRole('button',{name:'选择权限模式',exact:true})
 const input=page.getByRole('textbox',{name:'发送给 Codex 的任务',exact:true})
 const send=page.getByRole('button',{name:'发送任务',exact:true})
 await permissions.click()
 await page.getByRole('menuitemradio',{name:/^逐次审批/}).click()
 await input.fill('MOCK_APPROVED_COMMAND')
 await send.click()
 await uptime.waitFor()
 assert.equal(await app.evaluate(()=>global.testCalls),2)
 await uptime.getByRole('button',{name:'批准本次',exact:true}).click()
 await cards.waitFor({state:'detached'})
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='completed')
 const approvedRun=await page.evaluate(async()=>(await window.servers.schedulerSnapshot()).runs.at(-1))
 assert.equal(approvedRun.source,'manual');assert.equal(approvedRun.value.settings.permissionMode,'approval')
 assert.equal(await app.evaluate(()=>global.testCalls),3)
 await input.fill('MOCK_TURN_ENDS_BEFORE_DECISION')
 await send.click()
 await uptime.waitFor()
 const expiredId=await page.evaluate(async()=>(await window.servers.load()).approvalSnapshot.requests[0].id)
 await app.evaluate(()=>{
  const {rpc,currentTurn}=global.testRuntime
  rpc.feed(JSON.stringify({method:'turn/completed',params:{threadId:currentTurn.threadId,turn:{id:currentTurn.turnId,status:'completed'}}})+'\n')
 })
 await cards.waitFor({state:'detached'})
 await assert.rejects(page.evaluate(id=>window.servers.approve(id,'accept'),expiredId),/审批已失效/)
 assert.equal(await app.evaluate(()=>global.testCalls),3)
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='completed')
 await permissions.click()
 await page.getByRole('menuitemradio',{name:/^完全访问权限/}).click()
 await input.fill('MOCK_FULL_ACCESS_COMMAND')
 await send.click()
 await until(page,async()=>{
  const run = (await window.servers.schedulerSnapshot()).runs.at(-1)
  return run?.name === 'MOCK_FULL_ACCESS_COMMAND' && run.status === 'completed'
 })
 assert.deepEqual(await app.evaluate(()=>global.lastTurnPermissions),{sandbox:{type:'dangerFullAccess'},approval:'never'})
 assert.equal(await cards.count(),0);assert.equal(await app.evaluate(()=>global.testCalls),4)
 // Hold a real settings save while a user presses Enter immediately after
 // selecting Plan. The old Agent permission must not be used for that draft.
 await app.evaluate(()=>{
  const require = process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
  const {Copilot} = require('./electron/copilot.cjs')
  const save = Copilot.prototype.settings
  const gate = new Promise(resolve=>{global.allowPlan=resolve})
  Copilot.prototype.settings = async function(...args){
   Copilot.prototype.settings=save
   await gate
   return save.apply(this,args)
  }
 })
 const mode=page.getByLabel('选择工作模式',{exact:true})
 await input.fill('MANUAL_TEST_PLAN')
 await mode.click()
 await page.getByRole('menuitemradio',{name:'Plan · 先研究并制定计划'}).click()
 assert.equal(await send.isDisabled(),true)
 await input.press('Enter')
 assert.equal(await input.inputValue(),'MANUAL_TEST_PLAN')
 assert.equal((await page.evaluate(()=>window.servers.schedulerSnapshot())).runs.at(-1).name,'MOCK_FULL_ACCESS_COMMAND')
 await app.evaluate(()=>global.allowPlan())
 await send.click()
 await until(page,async()=>{
  const r=(await window.servers.schedulerSnapshot()).runs.at(-1)
  return r?.name==='MANUAL_TEST_PLAN' && r.status==='completed'
 })
 assert.deepEqual(await app.evaluate(()=>global.lastTurnPermissions),{sandbox:{type:'readOnly',networkAccess:false},approval:'never'})
 await mode.click()
 await page.getByRole('menuitemradio',{name:'Agent · 执行任务'}).click()
 await permissions.click()
 await page.getByRole('menuitemradio',{name:/^只读检查/}).click()
 await input.fill('MOCK_READONLY_COMMAND')
 await send.click()
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='failed')
 const readonlyRun=await page.evaluate(async()=>(await window.servers.schedulerSnapshot()).runs.at(-1))
 assert.equal(readonlyRun.conversationId,approvedRun.conversationId)
 assert.equal(readonlyRun.value.settings.permissionMode,'readonly');assert.match(readonlyRun.error,/只读/)
 assert.equal(await cards.count(),0);assert.equal(await app.evaluate(()=>global.testCalls),4)
 assert.deepEqual(await app.evaluate(()=>global.lastTurnPermissions),{sandbox:{type:'readOnly',networkAccess:false},approval:'never'})
 const failed = page.locator('article.user').filter({hasText:'MOCK_READONLY_COMMAND'})
 await failed.locator('.form-error').filter({hasText:'任务执行失败'}).waitFor()
 await input.fill('MANUAL_TEST_AFTER_FAILURE')
 await send.click()
 await until(page,async()=>{
  const r=(await window.servers.schedulerSnapshot()).runs.at(-1)
  return r.name==='MANUAL_TEST_AFTER_FAILURE' && r.status==='completed'
 })
 const successful = page.locator('article.user').filter({hasText:'MANUAL_TEST_AFTER_FAILURE'})
 await successful.waitFor()
 await page.waitForFunction(()=>JSON.parse(localStorage.getItem('servers-workbench')).messages?.some(m=>m.text==='MANUAL_TEST_AFTER_FAILURE' && m.runId))
 await page.reload()
 await successful.waitFor()
 await failed.locator('.form-error').filter({hasText:'任务执行失败'}).waitFor()
 assert.equal(await successful.locator('.form-error').count(),0)
 const stored = await page.evaluate(()=>JSON.parse(localStorage.getItem('servers-workbench')).messages)
 assert.equal(stored.find(m=>m.text==='MOCK_READONLY_COMMAND').runId,readonlyRun.id)
 assert.notEqual(stored.find(m=>m.text==='MANUAL_TEST_AFTER_FAILURE').runId,readonlyRun.id)
 assert.equal(await app.evaluate(()=>global.testCalls),4)
 await page.getByRole('button',{name:'操作记录',exact:true}).click()
 await page.getByLabel('记录类型',{exact:true}).selectOption('tool')
 await page.getByLabel('搜索操作记录').fill(approvedRun.id)
 await page.locator('.history-row').filter({hasText:'已批准'}).getByRole('button',{name:'查看操作过程'}).click()
 await page.getByRole('button',{name:'返回记录列表'}).waitFor()
 assert.equal(await page.locator('.history-row').count(),4)
 assert.doesNotMatch(await page.locator('.history-page').innerText(),/mock approval test|uptime|MOCK_APPROVED_COMMAND/)
 await page.screenshot({path:resolve(data,'operation-history.png')})
 await page.getByRole('button',{name:'运维工作台',exact:true}).click()
 const globalChat=approvedRun.conversationId
 const snapshot=await page.evaluate(()=>window.servers.schedulerSnapshot())
 assert.equal(snapshot.bindings[globalChat],'')
 const reuse={...task,id:undefined,operations:'readonly',conversationMode:'existing',conversationId:globalChat,prompt:'READ_SCOPE_ONLY'}
 await assert.rejects(page.evaluate(value=>window.servers.saveSchedule(value),{...reuse,conversationId:snapshot.runs[0].conversationId,serverIds:[]}),/授权范围/)
 const scopedTask=await page.evaluate(value=>window.servers.saveSchedule(value),reuse)
 await page.evaluate(id=>window.servers.runSchedule(id),scopedTask.id)
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='completed')
 const checked=await page.evaluate(()=>window.servers.schedulerSnapshot())
 assert.equal(checked.runs.at(-1).conversationId,globalChat)
 assert.equal(checked.bindings[globalChat],'')
 assert.deepEqual(await app.evaluate(()=>global.lists.schedules.tasks.map(t=>t.id)),[scopedTask.id])
 assert.equal(await app.evaluate(()=>global.testCalls),4)
 await page.evaluate(id=>window.servers.runSchedule(id),task.id)
 await until(page,async()=>(await window.servers.schedulerSnapshot()).runs.at(-1)?.status==='waiting')
 const latestLists=await app.evaluate(()=>global.lists)
 assert.ok(latestLists.schedules.runs.every(run=>run.scheduleId===task.id))
 assert.doesNotMatch(JSON.stringify(latestLists),/fixture-private|MANUAL_TEST|MOCK_RESULT|APPROVAL_TEST/)
 await app.evaluate(({dialog})=>{global.quitChoice=0;dialog.showMessageBox=async(_,options)=>{global.quitMessage=options.message;return{response:global.quitChoice}}})
 await page.evaluate(()=>window.servers.quit());assert.match(await app.evaluate(()=>global.quitMessage),/1 个任务/);assert.equal((await page.evaluate(()=>window.servers.schedulerSnapshot())).runs.at(-1).status,'waiting')
 await app.evaluate(()=>{global.quitChoice=1});const exit=app.waitForEvent('close');await page.evaluate(()=>window.servers.quit()).catch(()=>{});await exit;closed=true
 const persisted=JSON.parse(await readFile(resolve(data,'servers.json'),'utf8'));assert.equal(persisted.runs.at(-1).status,'interrupted')
 console.log('PASS quit confirmation cancels or stops active work and persists interruption')
 console.log('PASS renderer: concurrent native command/file and tool approvals, stale snapshots, chat switching, reload, accept/decline/cancel')
 console.log('PASS manual composer: approval waits, full access, pending Plan save, readonly sandbox on the same thread')
 console.log('PASS global chat reuse with one target, rejection of out-of-scope threads')
 console.log('PASS hidden approval, notification navigation, scoped lists, serial manual queue, failures stay with their run after reload')
}finally{if(!closed)await app.close()}
