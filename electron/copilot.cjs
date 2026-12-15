const { sessionId } = require('./attachments.cjs')
const { READONLY: PLAN_TOOLS } = require('./schedule-approvals.cjs')
const staleSettings = '会话设置已变化，请核对当前权限和模式后重新发送'
function preferences(session) {
 const settings = session?.settings
 return {
  settings: settings ? {permissionMode: 'default', ...settings} : null,
  settingsVersion: session?.settingsVersion ?? 0
 }
}
function manualSettings(session, value) {
 const {settings: saved, settingsVersion} = preferences(session)
 const selected = value.settings
 // Validate the displayed settings in the same store transaction that queues the turn.
 if ((value.settingsVersion ?? 0) !== settingsVersion ||
     (selected?.permissionMode ?? 'approval') !== (saved?.permissionMode ?? 'approval') ||
     (selected?.mode ?? 'default') !== (saved?.mode ?? 'default') ||
     (saved && (value.settingsVersion === undefined || selected?.model !== saved.model || selected?.effort !== saved.effort))) {
  throw new Error(staleSettings)
 }
 return {...(saved || selected), permissionMode:saved?.permissionMode ?? selected?.permissionMode ?? 'approval'}
}
function validateSettings(value, models) {
 const model=models.find(m=>m.model===value.model); if(!model)throw new Error('所选模型不在当前模型列表，请刷新后选择')
 const effort=value.effort||model.defaultReasoningEffort
 if(!model.supportedReasoningEfforts.some(e=>e.reasoningEffort===effort))throw new Error('该模型不支持所选推理强度')
 if(!['default','plan'].includes(value.mode))throw new Error('模式无效')
 const { permissionMode = 'default' } = value
 if (!['default', 'approval', 'readonly', 'full'].includes(permissionMode)) throw new Error('权限模式无效')
 return {model:model.model,effort,mode:value.mode,permissionMode}
}
function turnOptions(settings) {
 const permissionMode = settings.mode === 'plan' ? 'readonly' : settings.permissionMode
 return {
  model: settings.model, effort: settings.effort,
  approvalPolicy: ['readonly', 'full'].includes(permissionMode) ? 'never' : 'untrusted',
  sandboxPolicy: permissionMode === 'full' ? { type: 'dangerFullAccess' } : { type: 'readOnly', networkAccess: false },
  collaborationMode: { mode: settings.mode, settings: { model: settings.model, reasoning_effort: settings.effort, developer_instructions: null } }
 }
}
class Copilot {
 constructor(runtime,store,attachments) {this.runtime=runtime;this.store=store;this.attachments=attachments;this.models=[];this.modes=[];this.threadModes=new Map();this.states=new Map();this.catalogJob=null}
 async catalog(refresh=false) {
  if(this.catalogJob)return this.catalogJob
  if(this.models.length&&!refresh)return {models:this.models,modes:this.modes}
  this.catalogJob=(async()=>{const models=[],seen=new Set();let cursor;do {const result=await this.runtime.request('model/list',{limit:100,includeHidden:false,...(cursor?{cursor}:{})});models.push(...result.data.filter(m=>!m.hidden));cursor=result.nextCursor;if(cursor&&seen.has(cursor))throw new Error('模型分页重复');seen.add(cursor)}while(cursor);const modes=await this.runtime.request('collaborationMode/list',{});this.models=models;this.modes=modes.data;return {models,modes:this.modes}})().finally(()=>{this.catalogJob=null});return this.catalogJob
 }
 validated(value) {
  const settings = validateSettings(value, this.models)
  if (!this.modes.some(m => m.mode === settings.mode)) throw new Error('运行时暂不支持此模式')
  return settings
 }
 async preferences(id) {
  sessionId(id)
  return preferences((await this.store.read()).copilotSessions?.[id])
 }
 async settings(id,value,expectedVersion) {
  sessionId(id)
  await this.catalog()
  return this.store.update(data => {
   data.copilotSessions ||= {}
   const session = data.copilotSessions[id]
   const {settingsVersion} = preferences(session)
   if (expectedVersion !== undefined && expectedVersion !== settingsVersion) throw new Error(staleSettings)
   const {permissionMode = session?.settings ? session.settings.permissionMode || 'default' : 'approval'} = value
   const settings = this.validated({...value, permissionMode})
   data.copilotSessions[id] = {...session, settings, settingsVersion: settingsVersion + 1}
   return {...settings, settingsVersion: settingsVersion + 1}
  })
 }
 async resolveSettings(id,value,scheduledOperations) {
  sessionId(id)
  await this.catalog()
  const model = this.models.find(m => m.isDefault) || this.models[0]
  if (!model) throw new Error('没有可用模型')
  const requested = value || (await this.store.read()).copilotSessions?.[id]?.settings || {permissionMode:'approval'}
  return this.validated({
   model: model.model, mode: 'default', ...requested,
   ...(scheduledOperations === undefined ? {} : {permissionMode: scheduledOperations})
  })
 }
 checkTool(threadId,name) {if(this.threadModes.get(threadId)==='plan'&&!PLAN_TOOLS.has(name))throw new Error('Plan 模式仅允许查询台账及固定只读检查；请切换 Agent 后执行此操作')}
 async event(event,conversationId) {
  const p=event.params||{};if(!conversationId)return
  let patch
  if(event.method==='turn/plan/updated')patch={plan:p.plan,planTurnId:p.turnId,explanation:p.explanation}
  if(event.method==='thread/goal/updated')patch={goal:p.goal,goalError:null}
  if(event.method==='thread/goal/cleared')patch={goal:null,goalError:null}
  if(event.method==='item/completed'&&p.item?.type==='plan')patch={proposal:p.item.text,proposalTurnId:p.turnId,proposalComplete:true}
  if(!patch)return
  const next={...this.states.get(conversationId),...patch};this.states.set(conversationId,next)
  await this.store.update(data=>{data.copilotSessions||={};data.copilotSessions[conversationId]={...data.copilotSessions[conversationId],...patch}})
 }
 async snapshot(id) {
  sessionId(id);const data=await this.store.read();const cached={...data.copilotSessions?.[id],...this.states.get(id)},threadId=data.chatThreads?.[id]?.threadId
  if(threadId&&this.runtime.state==='ready') {
   try {cached.goal=(await this.runtime.request('thread/goal/get',{threadId})).goal;cached.goalError=null}catch(e){cached.goalError=e.message}
   try {const result=await this.runtime.request('thread/read',{threadId,includeTurns:true});const turn=[...(result.thread.turns||[])].reverse().find(t=>t.items?.some(i=>i.type==='plan'));if(turn){cached.proposal=turn.items.filter(i=>i.type==='plan').at(-1).text;cached.proposalTurnId=turn.id}}catch(e){cached.restoreError=e.message}
  }
  const queuedAttachments=new Set((data.runs||[]).filter(r=>r.conversationId===id&&['queued','running','waiting'].includes(r.status)).flatMap(r=>r.value?.attachments||[]))
  if (cached.settings) cached.settings = {permissionMode:'default', ...cached.settings}
  return {...cached,attachments:(await this.attachments.list(id)).filter(a=>!queuedAttachments.has(a.id)),questions:[...this.runtime.questions.values()].filter(q=>q.params.threadId===threadId),running:!!threadId && this.runtime.currentTurn?.threadId===threadId,activeConversationId:Object.entries(data.chatThreads||{}).find(([,v])=>v.threadId===this.runtime.currentTurn?.threadId)?.[0]||''}
 }
}
module.exports={Copilot,validateSettings,turnOptions,PLAN_TOOLS,manualSettings}
