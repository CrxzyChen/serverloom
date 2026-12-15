const { randomUUID } = require('node:crypto')
const { pinTarget, targetsCurrent } = require('./store.cjs')

const labels = {
  servers_monitor_query:'只读监控',servers_list:'查看台账',servers_open_panel:'打开工具面板',
  servers_exec:'远程命令',servers_upsert:'保存服务器配置',servers_select_private_key:'选择私钥',
  servers_bind_private_key:'绑定私钥',servers_test_connection:'测试连接',servers_inspect_hardware:'硬件检查',
  schedules_list:'查询调度',schedules_save:'保存任务',schedules_enable:'调整任务状态',
  schedules_run:'运行任务',schedules_remove:'移除任务'
}
const phases = { request:'已请求', approved:'已批准', start:'已开始', rejected:'已拒绝',
  interrupted:'已中止', failed:'执行失败', complete:'已完成', unknown:'结果待核对' }
const stale = () => { throw new Error('连接或任务在排队或审批期间已更改，本次授权已失效。请重新核对目标') }

function resolveAction(data,run,params) {
  const args = params.arguments || {}
  const bound = !run.task && run.value?.serverId
  const schedule = params.tool.startsWith('schedules_')
  const listing = params.tool === 'servers_list' || params.tool === 'schedules_list'
  let ids=[], task, creating=false, lookupName
  if (!listing && schedule) {
    const config = params.tool==='schedules_save' ? JSON.parse(args.config) : args
    task = config.id && data.schedules?.find(t=>t.id===config.id)
    if (config.id && !task) throw new Error('任务不存在')
    ids = [...new Set([...(task?.serverIds||[]),...(config.serverIds||[])])]
  } else if (!listing) {
    let id=args.id
    if (!id && params.tool==='servers_upsert') {
      lookupName=args.name
      id=data.servers.find(s=>s.name===lookupName)?.id
      creating=!id
    }
    if (id) ids=[id]
  }
  const targets = ids.map(id => {
    const t=run.targets?.find(t=>t.id===id)
    if (!t) stale()
    return t
  })
  const binding = bound && run.targets?.find(t=>t.id===bound)
  const expected = task && JSON.stringify(task)
  function check(current) {
    if (bound && !binding) stale()
    if (!targetsCurrent(current,binding ? [...targets,binding] : targets)) stale()
    if (task && JSON.stringify(current.schedules?.find(t=>t.id===task.id))!==expected) stale()
    if (lookupName && current.servers.find(s=>s.name===lookupName)?.id !== ids[0]) stale()
  }
  check(data)
  const hosts = ids.map(id=>data.servers.find(s=>s.id===id))
  const targetLabel = hosts.map(s=>s.name+' · '+(s.user?s.user+'@':'')+s.host+':'+s.port).join('，')
  const cross = !!bound && !listing && (creating || ids.some(id=>id!==bound) || (schedule && !ids.length))
  return { bound, check, targets, cross, creating, targetLabel, taskId:task?.id }
}

// Only store typed metadata in the audit record. Do not mirror commands,
// tool output, task prompts, connection strings or server-provided errors.
async function auditedTool({store,run,params,signal,approvals,execute}) {
  const tool = params.tool, operationId=randomUUID()
  if (!Object.hasOwn(labels,tool)) throw new Error('未知工具')
  const action=resolveAction(await store.read(),run,params)
  const ids=action.targets.map(t=>t.id)
  const audit = phase => store.record({kind:'tool',phase,operationId,runId:run.id,serverIds:ids,targets:action.targets,
    title:labels[tool]+' · '+phases[phase], detail:'任务 '+run.id.slice(0,8)+' · 操作 '+operationId.slice(0,8)})
  let started=false
  await audit('request')
  try {
    signal.throwIfAborted()
    const approved = await approvals.check(run,params,signal,action)
    if (approved) await audit('approved')
    action.check(await store.read())
    signal.throwIfAborted()
    await audit('start')
    action.check(await store.read())
    signal.throwIfAborted()
    started=true
    const result=await execute(action)
    // Only a server created by this very turn may join its original pin set.
    if (action.creating && result?.saved && result.server?.id) {
      run.targets.push(pinTarget(result.server))
    }
    const phase = tool==='servers_exec' && ['timeout','output_limit','canceled'].includes(result?.status)
      ? 'unknown' : result?.canceled ? 'interrupted' :
        [result?.status,result?.connectionTest?.status,result?.hardware?.status].includes('failed') ? 'failed' : 'complete'
    await audit(phase)
    return result
  } catch (error) {
    const phase = started && tool==='servers_exec' ? 'unknown' : signal.aborted ? 'interrupted' :
      !started && /拒绝|不在授权|只读|范围|禁止/.test(error.message) ? 'rejected' : started ? 'failed' : 'interrupted'
    await audit(phase)
    throw error
  }
}
function reconcileAudit(data,at) {
  if (!data.history) return
  const seen=new Set(), corrections=[]
  for (const entry of data.history) {
    if (entry.kind!=='tool' || !entry.operationId || seen.has(entry.operationId)) continue
    seen.add(entry.operationId)
    if (!['request','approved','start'].includes(entry.phase)) continue
    const phase=entry.phase==='start'?'unknown':'interrupted'
    corrections.push({...entry,id:randomUUID(),at,phase,title:'上次运行 · '+phases[phase]})
  }
  if (corrections.length) data.history=[...corrections,...data.history].slice(0,500)
}
module.exports = {resolveAction,auditedTool,reconcileAudit}
