const {randomUUID}=require('node:crypto')
const {watchRules}=require('./inspection-alerts.mjs')
const {resourceKeys,formatReading}=require('./resource-alerts.mjs')
const {targetsCurrent}=require('./store.cjs')

function validScope(plan,window) {
  return (!window.serverId || plan.targets.some(t=>!t.invalid && t.id===window.serverId &&
    t.connectionVersion===window.connectionVersion)) && (!window.rule ||
    (Object.hasOwn(watchRules,window.rule) && (!resourceKeys.includes(window.rule)||!!plan.thresholds?.[window.rule])))
}
function pruneSilences(plan,now) {
  if(Array.isArray(plan.silences)) plan.silences=plan.silences.filter(w=>w.end>now && validScope(plan,w))
}
function setSilence(plan,input,now) {
  pruneSilences(plan,now)
  const list=plan.silences ||= []
  if(input.cancel) {
    if(!list.some(w=>w.id===input.cancel))throw new Error('静默已结束或已变更')
    plan.silences=list.filter(w=>w.id!==input.cancel)
    return
  }
  if(list.length>=64)throw new Error('此计划最多同时设置 64 个静默窗口')
  const {serverId='',rule='',start=now,end}=input
  const target=plan.targets.find(t=>t.id===serverId)
  const window={id:randomUUID(),serverId,rule,start,end}
  if(typeof serverId!=='string'||typeof rule!=='string' ||
    (serverId&&(!target||target.invalid||target.connectionVersion!==input.connectionVersion)))
    throw new Error('静默目标已变更，请核对连接和规则')
  if(serverId)window.connectionVersion=target.connectionVersion
  if(!validScope(plan,window))throw new Error('请先启用对应的告警规则')
  if(!Number.isSafeInteger(start)||!Number.isSafeInteger(end)||start<0||end<=Math.max(now,start)||
    !Number.isFinite(new Date(end*1000).getTime()))throw new Error('请设置有效的起止时间，结束时间必须晚于当前时间和开始时间')
  window.start=Math.max(start,now)
  window.maintenance=input.maintenance===true
  list.push(window)
  return window.id
}
function silenceAt(plan,target,key,at) {
  const windows=(plan.silences||[]).filter(w=>w.start<=at&&at<w.end&&
    (!w.serverId||(target.id===w.serverId&&target.connectionVersion===w.connectionVersion))&&(!w.rule||w.rule===key))
  return windows.some(w=>w.maintenance)?'maintenance':windows.length?'quiet':undefined
}

function acknowledge(state,seq,now) {
  const event=state.events.find(e=>e.seq===seq && e.kind==='alert')
  if(!event||!Number.isSafeInteger(seq))throw new Error('未找到异常告警')
  if(event.acknowledgedAt)return
  event.acknowledgedAt=now
  const plan=state.plans.find(p=>p.id===event.planId)
  const target=plan?.targets.find(t=>t.id===event.serverId&&t.connectionVersion===event.connectionVersion)
  const rule=target?.rules[event.rule]
  if(rule?.since===event.since && (!rule.openSeq||rule.openSeq===seq))rule.acknowledgedAt=now
  for(const recovery of state.events) if(recovery.openSeq===seq && recovery.kind==='recovery') recovery.acknowledgedAt=now
}

function pointFor(row,key,source) {
  const check=row.checks?.[key]
  const value=source?check?.values?.get(source):check?.value
  if(!Number.isFinite(value) || !Number.isSafeInteger(check.stamp))return null
  return {at:row.checkedAt,stamp:check.stamp,value}
}
function append(points,point) {
  if(point && (!points.length || point.stamp>points.at(-1).stamp))points.push(point)
}
// Retain a bounded, typed window, including samples received after an event.
// A busier device may take over: never silently substitute its measurements.
function sampleHistory(target,row,events,planId) {
  for(const key of resourceKeys) {
    const rule=target.rules?.[key],check=row.checks?.[key]
    if(!rule||!check)continue
    const source=rule.source||check.source
    const point=pointFor(row,key,source)
    if(!point)continue
    if(rule.trail?.source!==source || !Array.isArray(rule.trail?.points))rule.trail={source,points:[]}
    append(rule.trail.points,point)
    rule.trail.points=rule.trail.points.slice(-4)
  }
  for(const event of events) {
    if(event.serverId!==target.id||event.planId!==planId||event.connectionVersion!==target.connectionVersion||
       !event.samples || row.checkedAt<=event.at || event.samples.filter(p=>p.at>event.at).length>=3)continue
    append(event.samples,pointFor(row,event.rule,event.source))
  }
}
function enrich(state,event,plan,target,row,server,now) {
  const {seq,kind,rule:key}=event,rule=target.rules[key]
  event.authorizationId=server.authorizationId||''
  event.intervalMinutes=plan.intervalMinutes
  const muted=silenceAt(plan,target,key,now)
  if(muted)event.silenced=muted
  if(resourceKeys.includes(key)) {
    event.samples=rule.trail?.source===event.source ? (rule.trail?.points||[]).map(p=>({...p})) : []
    append(event.samples,pointFor(row,key,event.source))
  }
  if(kind==='alert'){
    rule.openSeq=seq
    delete rule.acknowledgedAt
    if(Number.isFinite(event.value))rule.trigger={at:event.at,value:event.value,high:event.high,clear:event.clear}
    return
  }
  const opening=state.events.find(e=>e.kind==='alert' && e.planId===event.planId && e.serverId===event.serverId &&
    e.connectionVersion===event.connectionVersion && e.rule===key && e.since===event.since && (!rule.openSeq||rule.openSeq===e.seq))
  if(opening){
    opening.recoveredAt=event.at
    opening.recoverySeq=seq
    if(Number.isFinite(event.value))opening.recovery={at:event.at,value:event.value,high:event.high,clear:event.clear}
  }
  if(rule.openSeq||opening)event.openSeq=rule.openSeq||opening.seq
  if(rule.trigger)event.trigger=rule.trigger
  if(rule.acknowledgedAt || opening?.acknowledgedAt)event.acknowledgedAt=rule.acknowledgedAt||opening.acknowledgedAt
  delete rule.openSeq
  delete rule.trigger
  delete rule.acknowledgedAt
}
function currentEvent(data,seq) {
  const event=data.inspectionWatch?.events.find(e=>e.seq===seq)
  if(!event||!Number.isSafeInteger(seq))throw new Error('告警记录已失效')
  const pin={id:event.serverId,version:event.connectionVersion,authorizationId:event.authorizationId||''}
  const plan=data.inspectionWatch.plans.find(p=>p.id===event.planId)
  if(!targetsCurrent(data,[pin])||plan?.targets.some(t=>t.id===event.serverId&&t.invalid))
    throw new Error('原连接已变更，请仅查看留存的告警记录')
  return event
}
// The diagnostic is built exclusively from typed fields and static labels.
// Never interpolate source labels, hosts, errors or text supplied by a collector.
function linkedIncidents(event, events) {
  if (!event.serverId || !event.planId || !event.connectionVersion || !Number.isSafeInteger(event.at)) return []
  return events.filter(row => row.seq !== event.seq && row.serverId === event.serverId &&
    row.planId === event.planId && row.connectionVersion === event.connectionVersion &&
    row.authorizationId === event.authorizationId && Number.isSafeInteger(row.at) && row.at > 0 &&
    Math.abs(row.at - event.at) <= 1800 && Object.hasOwn(watchRules, row.rule) &&
    ['alert', 'recovery'].includes(row.kind))
    .sort((a, b) => Math.abs(a.at - event.at) - Math.abs(b.at - event.at) || a.seq - b.seq)
    .slice(0, 6).sort((a, b) => a.at - b.at || a.seq - b.seq)
}

function incidentEvidence(event, events = null, counts = null) {
  if(!Object.hasOwn(watchRules,event.rule)||!['alert','recovery'].includes(event.kind))throw new Error('告警信息无效')
  const date=n=>Number.isSafeInteger(n)&&n>0&&n<=8640000000000?new Date(n*1000).toISOString():'未知'
  const metric=resourceKeys.includes(event.rule),read=n=>formatReading(event.rule,n)
  const lines=['请只依据以下历史告警分析可能原因、证据缺口和只读排查建议。不要连接主机、执行操作或调用工具。',
    '这是留存的历史记录，不能据此断定主机当前状态。缺少样本不代表健康或恢复。',
    '#1 · '+watchRules[event.rule]+' · '+(event.kind==='recovery'?'恢复记录':'触发记录')+' · '+date(event.at),
    '触发于 '+date(event.since)+' · '+(event.kind==='recovery'||event.recoveredAt?'恢复于 '+date(event.recoveredAt||event.at):'尚无关联恢复记录')]
  if(metric){
    const trigger=event.kind==='alert'?event:event.trigger
    const recovery=event.kind==='recovery'?event:event.recovery
    if(trigger)lines.push('触发读数 '+read(trigger.value)+' · 告警值 '+read(trigger.high)+' · 恢复值 '+read(trigger.clear))
    if(recovery)lines.push('恢复读数 '+read(recovery.value)+' · 恢复值 '+read(recovery.clear))
    const points=(event.samples||[]).slice(0,7).filter(p=>Number.isFinite(p.value))
    if(points.length)lines.push('同一指标的留存样本（UTC）',...points.map(p=>date(p.stamp)+' · '+read(p.value)))
    else lines.push('缺少事件前后读数')
  }
  if (events) {
    const related = linkedIncidents(event, events)
    lines.push(related.length ? '前后 30 分钟内同一目标和计划的相关事件（最多 6 条）' : '前后 30 分钟无其他符合条件的留存事件')
    for (const row of related) {
      const val = resourceKeys.includes(row.rule) && Number.isFinite(row.value) ? ' · ' + formatReading(row.rule, row.value) : ''
      lines.push(date(row.at) + ' · ' + watchRules[row.rule] + (row.kind === 'alert' ? '触发' : '恢复') + val)
    }
  }
  if (counts != null) {
    lines.push(require('./incident-context.mjs').countSummary(counts))
    lines.push('关键词只表示命中行数，同一行可重复计类，时间和因果关系未经核实。')
  }
  lines.push('请区分事实与推测，并说明如何用只读检查验证恢复。')
  return lines.join('\n')
}
module.exports={incidentEvidence,setSilence,pruneSilences,acknowledge,sampleHistory,enrich,currentEvent}
