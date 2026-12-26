<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Activity, AlarmClock, Bell, ChevronRight, CircleAlert, CircleCheck, CircleHelp, RefreshCw, Search, Sparkles, Square, Star, Terminal } from 'lucide-vue-next'
import { cachedInspection, fleetRows, incidentKey, matchesEvent, pin, stages, describeReview } from '../../electron/operations.mjs'
import { watchRules } from '../../electron/inspection-alerts.mjs'
import { VeilIcon } from '@veil-kit/ui/vue'
import ResourceReadings from './ResourceReadings.vue'
import { formatReading } from '../../electron/resource-alerts.mjs'
import WatchEvent from './WatchEvent.vue'
import ServiceStatus from './ServiceStatus.vue'
import ServiceBoard from './ServiceBoard.vue'
import ServiceHealthBar from './ServiceHealthBar.vue'
import { Boxes } from 'lucide-vue-next'
import DiagnosticReview from './DiagnosticReview.vue'

const props = defineProps({ servers:Array, groups:Array, snapshot:Object, active:Boolean, monitor:Object, serviceRequest:Object })
const emit = defineEmits(['open','watch','inspect','service-seen'])
const api=window.servers
const now=ref(Math.floor(Date.now()/1000))
const manual=ref(new Map()), query=ref(''), group=ref('*'), favoriteOnly=ref(false), filter=ref('all')
const favorites=ref(new Set()), running=ref(''), pending=ref(new Set()), notice=ref(''), error=ref('')
const selected=ref(null), draft=ref(null), preparing=ref(false)
const servicePin=ref('')
const board=ref(false), requested=ref(null)
const serviceServer=computed(()=>servicePin.value && props.servers.find(s=>pin(s)===servicePin.value))
watch([()=>props.active,serviceServer],([active,server])=>{if(!active||!server)servicePin.value=''})
const storageKey='nodetern.fleet.favorites'
const cacheKey='nodetern.fleet.lastInspections'
try {
  const saved=JSON.parse(localStorage.getItem(cacheKey) || '[]')
  const keys=new Set(props.servers.map(pin))
  for (const [key,row] of saved) {
    const value=cachedInspection(row)
    if (value && keys.has(key)) manual.value.set(key,value)
  }
} catch { error.value='上次检查记录无法读取，请重新刷新' }
let pendingSave
function persistCache() {
  clearTimeout(pendingSave)
  try {
    const saved=[]
    for (const [key,row] of manual.value) {
      const value=cachedInspection(row)
      if(value) saved.push([key,value])
    }
    localStorage.setItem(cacheKey,JSON.stringify(saved))
  } catch { error.value='上次检查未能保留，请检查本机存储空间' }
}
window.addEventListener('pagehide',persistCache)
try {
  const saved=JSON.parse(localStorage.getItem(storageKey) || '[]')
  if (Array.isArray(saved)) favorites.value=new Set(saved.filter(s=>typeof s==='string'))
} catch { error.value='无法读取本机收藏' }
const inventory = computed(()=> new Map(props.servers.map(s=>[s.id, s])))
const pins=computed(()=>JSON.stringify(props.servers.map(s=>[pin(s),s.groupId]).sort()))
const rows=computed(()=>fleetRows(props.servers,props.snapshot,manual.value,favorites.value,now.value))
const scope=computed(()=>rows.value.filter(row=>{
  const s=row.server
  return (group.value==='*' || (s.groupId||'')===group.value) && (!favoriteOnly.value||row.favorite)
    && [s.name,s.group,s.host].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())
}))
const stats=computed(()=>[
  { id:'all',name:'主机', count:scope.value.length },
  { id:'alert',name:'需关注', count:scope.value.filter(r=>r.bucket==='alert').length },
  { id:'review',name:'待核对', count:scope.value.filter(r=>r.bucket==='review').length },
  { id:'ok',name:'采集正常', count:scope.value.filter(r=>r.bucket==='ok').length }
])
const metricIcons={ all:'B163', alert:'B140', review:'B128', ok:'B137' }
const distribution = computed(() => {
  const [total, alert, review] = stats.value.map(item => item.count)
  if (!total) return 'var(--line)'
  const a = alert / total * 100
  const b = (alert + review) / total * 100
  return `conic-gradient(var(--danger) ${a}%, var(--warning) ${a}% ${b}%, var(--success) ${b}% 100%)`
})
const visible=computed(()=>scope.value.filter(r=>filter.value==='all'||r.bucket===filter.value))
const recent=computed(()=>{
  const servers=new Set(scope.value.map(r=>r.server.id))
  const keys=new Map()
  const events=[]
  for (const e of props.snapshot.events) {
    const s=inventory.value.get(e.serverId)
    if (!servers.has(e.serverId) || !matchesEvent(e,s)) continue
    keys.set(incidentKey(e),e)
    events.push({ at:e.at, event:e, name:s.name, title:e.kind==='alert'?'触发告警':'已恢复', kind:e.kind })
  }
  for (const row of scope.value) for (const e of row.issues) keys.set(incidentKey(e), e)
  for (const a of [...(props.snapshot.actions||[])].reverse()) {
    const e=keys.get(a.key)
    if (e) events.push({at:a.at,event:e,name:inventory.value.get(e.serverId).name,title:a.stage?stages[a.stage]:'手动复查',kind:'action'})
  }
  return events.sort((a,b)=>b.at-a.at).slice(0,6)
})
const incident=computed(()=>{
  const chosen=selected.value
  if (!chosen) return
  const id=incidentKey(chosen)
  const row=rows.value.find(r=>matchesEvent(chosen,r.server))
  const original=props.snapshot.events.find(e=>e.seq===chosen.seq && incidentKey(e)===id)
  const live=row?.issues.find(e=>incidentKey(e)===id)
  const event=original || live || props.snapshot.events.find(e=>id && incidentKey(e)===id)
  if (!event) return
  const plan=props.snapshot.plans.find(p=>p.id===event.planId)
  const current=row && !plan?.targets.some(t=>t.id===row.server.id && t.invalid)
  const ackRef=live?.synthetic && plan ? { id:plan.id,revision:plan.revision,serverId:row.server.id,rule:live.rule,since:live.since,openSeq:live.seq } : undefined
  return {...event,ackRef,server:current?row.server:null,name:current?row.server.name:'原连接已变更',planName:plan?.name||'已移除的计划'}
})
const relative=at=>{
  if (!at) return '暂无记录'
  const delta=now.value-at
  if (delta < -5) return '时钟待核对'
  if (delta<60) return '刚刚'
  if (delta<3600) return Math.floor(delta/60)+' 分钟前'
  if (delta<86400) return Math.floor(delta/3600)+' 小时前'
  return Math.floor(delta/86400)+' 天前'
}
const fullDate=at=>at?new Date(at*1000).toLocaleString('zh-CN',{hour12:false}):''
// A plan can retain only the measurements that raised the active incidents.
// Do not repeat those exact numbers in a second strip. A newer measurement,
// a partial reading or any additional resource still gets its own row.
function extraSamples(row) {
  const samples = row.health?.readings
  if (!samples || !['ok', 'expired'].includes(row.health.state)) return false
  return row.health.state === 'expired' || !row.issues.length || Object.entries(samples).some(([key, sample]) =>
    sample && (sample.partial || !row.issues.some(issue =>
      issue.rule === key && issue.value === sample.value && (issue.source || '') === (sample.source || ''))))
}
const reading=event=>Number.isFinite(event.value)?formatReading(event.rule,event.value,event):''
function toggle(row) {
  const pins=new Set(favorites.value)
  if (pins.has(row.key)) pins.delete(row.key)
  else pins.add(row.key)
  try {
    localStorage.setItem(storageKey,JSON.stringify([...pins].filter(p=>rows.value.some(r=>r.key===p))))
    favorites.value=pins
  } catch { error.value='无法保存收藏，请检查本机存储空间' }
}
function tool(event,kind) {
  selected.value=null
  const s=inventory.value.get(event.serverId)
  if (!matchesEvent(event,s)) {error.value='连接已变更，请重新核对';return}
  const focus=kind==='bandwidth'&&!event.synthetic?{seq:event.seq,at:event.at,rule:event.rule,source:event.source,intervalMinutes:event.intervalMinutes}:undefined
  emit('open',kind,s,focus)
}
const clean=e=>e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
let epoch=0
async function diagnose(row) {
  const token=++epoch
  preparing.value=true
  error.value=''
  try {
    const e=row.issues.find(issue=>!issue.synthetic)
    const data=e ? await api.incidentEvidence(e.seq,{}) : await api.groupEvidence([{id:row.server.id,requestId:row.health.requestId}])
    if (epoch===token && props.active) draft.value=data
  } catch(e) { if (epoch===token) error.value=clean(e) }
  finally { preparing.value=false }
}
function cancel(reason='已取消刷新，保留已完成的结果') {
  const id=running.value
  if (!id) return
  running.value=''
  pending.value.clear()
  notice.value=reason
  void api.cancelInspection(id).catch(e=>{ error.value=clean(e) })
}
function accept(row) {
  if (row.state==='running') return
  const s=inventory.value.get(row.id)
  if (!s || pin(row)!==pin(s)) return
  const key=pin(s)
  const old=manual.value.get(key)
  if (old && !old.cached && old.checkedAt>row.checkedAt && old.checkedAt<=now.value+5) return
  manual.value.set(key,row)
  if (running.value===row.requestId) pending.value.delete(row.id)
  clearTimeout(pendingSave)
  pendingSave=setTimeout(persistCache,150)
}
const off=api.onEvent(e=>{
  if(e.method==='inspection/row')accept(e.params)
  if(e.method==='inspection/invalidated'){
    cancel()
    manual.value.clear()
    persistCache()
    notice.value='休眠已中断更新，请重新刷新'
  }
})
async function refresh(targets) {
  if (running.value || !targets.length) return
  const requestId=crypto.randomUUID()
  const groupId=group.value==='*'?null:group.value
  const members=props.servers.filter(s=>groupId===null || (s.groupId||'')===groupId).map(s=>({ id:s.id, connectionVersion:s.connectionVersion,authorizationId:s.authorizationId||'' }))
  const ids=targets.map(r=>r.server.id)
  running.value=requestId
  pending.value=new Set(ids)
  notice.value=error.value=''
  try {
    const result=await api.inspectGroup({requestId,groupId,members,ids})
    if (requestId!==running.value) return
    if (result.cancelled) { notice.value=result.reason||'已取消';return }
    for (const row of result.rows) accept(row)
    now.value=Math.floor(Date.now()/1000)
    notice.value='已检查 '+result.rows.length+' 台 · 手动刷新不累计告警或恢复次数'
  } catch(e) { if (requestId===running.value) error.value=clean(e) }
  finally { if (running.value===requestId) {running.value='';pending.value.clear()} }
}
watch(pins,()=>{
  epoch++
  cancel('连接或分组已变化，请重新刷新')
  const valid=new Set(props.servers.map(pin))
  for(const id of manual.value.keys()) if(!valid.has(id))manual.value.delete(id)
  const remaining=[...favorites.value].filter(id=>valid.has(id))
  if (remaining.length!==favorites.value.size) {
    favorites.value=new Set(remaining)
    try { localStorage.setItem(storageKey,JSON.stringify(remaining)) }
    catch { error.value='无法更新本机收藏' }
  }
  persistCache()
  if(group.value && group.value!=='*' && !props.groups.some(g=>g.id===group.value))group.value='*'
})
watch([group,query,favoriteOnly],()=>{filter.value='all';cancel('筛选范围已变化，未完成的刷新已取消')},{flush:'sync'})
watch(()=>props.active, active=>{
  now.value=Math.floor(Date.now()/1000)
  if (!active) { epoch++; cancel('已离开首页，未完成的刷新已取消'); selected.value=draft.value=null }
})
watch(()=>props.serviceRequest, value=>{
  if (!value) return
  cancel()
  requested.value=value
  board.value=true
  emit('service-seen')
},{immediate:true})
const timer=setInterval(()=>{if(props.active)now.value=Math.floor(Date.now()/1000)},5000)
onBeforeUnmount(()=>{
  epoch++;cancel();off();clearInterval(timer)
  window.removeEventListener('pagehide',persistCache)
  if(!props.servers.length)manual.value.clear()
  persistCache()
})
</script>
<template>
  <section class="ops-home" aria-label="运维首页">
    <div class="content">
      <ServiceBoard v-if="board" :active="active && !serviceServer && !incident" :servers="servers" :groups="groups"
        :snapshot="snapshot" :initial-group="requested?'*':group" :monitor="monitor"
        :key="requested?.id" :request="requested" @back="board=false;requested=null" @services="servicePin=pin($event)" @incident="selected=$event"/>
      <template v-else>
      <header>
        <h1>运维总览</h1>
        <div class="commands">
          <button :disabled="!!running" @click="board=true"><Boxes :size="15"/>关注服务</button>
          <button v-if="monitor?.open" class="service-issues" :disabled="!!running"
            @click="requested={open:true};board=true"><Bell :size="15"/>服务未恢复 {{monitor.open}}</button>
          <button title="打开定时巡检" @click="emit('watch',{groupId:group==='*'?undefined:group})"><AlarmClock :size="15"/>巡检计划</button>
          <button v-if="running" @click="cancel()"><Square :size="14"/>取消刷新</button>
          <button v-else class="primary" :disabled="!scope.length || snapshot.held" @click="refresh(scope)">
            <RefreshCw :size="14"/>{{scope.length===servers.length?'刷新全部':'刷新范围'}} · {{scope.length}}
          </button>
        </div>
      </header>
      <ServiceHealthBar v-if="monitor?.count || monitor?.paused" :counts="monitor.health" :disabled="!!running"
        title="本机服务监控 · 全部分组" @select="requested={health:$event};board=true"/>
      <div class="tools">
        <select aria-label="总览分组" v-model="group">
          <option value="*">全部分组</option>
          <option v-for="item in groups" :key="item.id" :value="item.id">{{item.name}}</option>
          <option value="">未分组</option>
        </select>
        <label><Search :size="15"/><input v-model="query" type="search" aria-label="筛选首页主机" placeholder="搜索主机或地址"/></label>
        <button aria-label="仅看收藏" :aria-pressed="favoriteOnly" @click="favoriteOnly=!favoriteOnly">
          <Star :size="15" :fill="favoriteOnly?'currentColor':'none'"/>收藏
        </button>
      </div>
      <div class="counts" role="group" aria-label="按采集状态筛选">
        <button v-for="metric in stats" :key="metric.id" :data-kind="metric.id" :aria-pressed="filter===metric.id"
          :aria-label="metric.name+' '+metric.count+' 台'" @click="filter=metric.id">
          <span class="metric-label">{{metric.name}}</span>
          <VeilIcon :icon="metricIcons[metric.id]" :size="17"/>
          <strong>{{metric.count}}<small> 台</small></strong>
          <i v-if="metric.id==='all'" class="distribution" :style="{background:distribution}" aria-hidden="true"/>
          <span v-else class="ratio" aria-hidden="true">
            <i :style="{width:(scope.length ? metric.count/scope.length*100 : 0)+'%'}"/>
          </span>
        </button>
      </div>
      <div class="signal">
        <span v-if="error || snapshot.error" role="alert">{{error||snapshot.error}}</span>
        <span v-if="running" role="status">正在只读刷新 · 还剩 {{pending.size}} 台</span>
        <span v-else-if="notice" role="status">{{notice}}</span>
        <span v-else>显示最近检查与未恢复告警 · 采集状态不代表业务可用性</span>
        <button class="link" @click="emit('inspect',group==='*'?null:group,false)">详细巡检<ChevronRight :size="13"/></button>
      </div>
      <div v-if="!visible.length" class="empty">
        <Star v-if="favoriteOnly" :size="22"/><Search v-else :size="22"/>
        <strong>{{favoriteOnly&&!favorites.size?'尚未收藏主机':'没有匹配的主机'}}</strong>
        <span v-if="favoriteOnly&&!favorites.size">点击主机旁的星标，方便下次快速查看。</span>
        <button @click="group='*';favoriteOnly=false;filter='all';query=''">显示全部主机</button>
      </div>
      <ul v-else class="hosts" aria-label="主机状态">
        <li v-for="row in visible" :key="row.key" :data-bucket="row.bucket" class="host-row">
          <div class="host-info">
            <div class="host-line">
              <button class="star" :aria-pressed="row.favorite" :aria-label="'收藏 '+row.server.name" @click="toggle(row)">
                <Star :size="16" :fill="row.favorite?'currentColor':'none'"/>
              </button>
              <button class="server" :aria-label="'主机概览 '+row.server.name" @click="emit('open','overview',row.server)">
                <strong>{{row.server.name}}</strong><span>{{row.server.host}} · {{row.server.group||'未分组'}}</span>
              </button>
              <div class="health">
                <strong v-if="pending.has(row.server.id)">检查中…</strong>
                <strong v-else>
                  <CircleAlert v-if="row.bucket==='alert'" :size="15"/>
                  <CircleHelp v-else-if="row.bucket==='review'" :size="15"/>
                  <CircleCheck v-else :size="15"/>
                  {{row.issues.length?row.issues.length+' 项未恢复':row.status}}
                </strong>
                <span v-if="row.health?.checkedAt" :title="fullDate(row.health.checkedAt)">{{row.useManual?'手动':'巡检'}} · {{relative(row.health.checkedAt)}}</span>
              </div>
            </div>
            <div v-if="row.planProblem||row.issues.length||row.lastGood" class="sub">
              <span v-if="row.planProblem" class="warning">{{row.planProblem}}</span>
              <span v-if="row.issues.length">{{row.status}}</span>
              <span v-if="row.lastGood" :title="fullDate(row.lastGood)">最近成功采样 {{relative(row.lastGood)}}</span>
            </div>
          </div>
          <div class="host-data">
            <div class="incidents" v-if="row.issues.length">
              <button v-for="issue in row.issues" :key="issue.rule" class="case" @click="selected=issue">
                <span><strong>{{watchRules[issue.rule]}}</strong> {{reading(issue)}} <code>{{issue.source}}</code>
                  <small>{{relative(issue.since)}}触发{{issue.progress?' · 恢复确认 1/2':''}}</small>
                  <small v-if="issue.result">复查 · {{describeReview(issue.result,issue.rule)}} · {{relative(issue.result.at)}}</small>
                </span>
                <span class="stage">{{stages[issue.stage]}}<ChevronRight :size="15"/></span>
              </button>
            </div>
            <div v-if="extraSamples(row)"
              class="metrics" :class="{old:row.health.state==='expired'}">
              <span v-if="row.health.state==='expired'" class="old-label">旧读数</span>
              <ResourceReadings :readings="row.health.readings" :thresholds="row.limits" />
            </div>
            <div class="row-actions">
              <button v-if="row.server.configStatus!=='configured'" @click="emit('open','overview',row.server)">补全连接</button>
              <template v-else>
                <button class="link" :disabled="!!running||snapshot.held" @click="row.issues.length?selected=row.issues[0]:refresh([row])">
                  <RefreshCw :size="13"/>{{row.issues.length?'处理与复查':'检查一次'}}
                </button>
                <button class="link" @click="emit('open','bandwidth',row.server)"><Activity :size="14"/>趋势</button>
                <button class="link" :disabled="snapshot.held" @click="servicePin=row.key"><Boxes :size="14"/>服务状态</button>
                <button class="link" @click="emit('open','ssh',row.server)"><Terminal :size="14"/>终端</button>
                <button v-if="row.issues.some(e=>!e.synthetic) || (row.useManual && row.health?.requestId && row.health.state!=='expired')"
                  class="link" :disabled="preparing||!!running" @click="diagnose(row)"><Sparkles :size="14"/>AI 预览</button>
              </template>
            </div>
          </div>
        </li>
      </ul>
      <section class="recent" aria-label="最近动态">
        <header><h2>最近动态</h2><button class="link" @click="emit('watch',{history:true})"><Bell :size="14"/>全部告警</button></header>
        <p v-if="!recent.length">当前范围暂无告警或处理记录。</p>
        <button v-for="(item,i) in recent" :key="i" @click="selected=item.event">
          <time :title="fullDate(item.at)">{{relative(item.at)}}</time>
          <span class="title" :class="item.kind">{{item.title}}</span>
          <span class="topic">{{item.name}} · {{watchRules[item.event.rule]}}</span>
          <ChevronRight :size="14"/>
        </button>
      </section>
      </template>
    </div>
    <ServiceStatus v-if="serviceServer && active" :server="serviceServer" @close="servicePin=''"/>
    <WatchEvent v-if="incident && active" :key="incidentKey(incident)||incident.seq" :event="incident" :snapshot="snapshot"
      @close="selected=null" @monitor="tool(incident,'bandwidth')" @terminal="tool(incident,'ssh')"/>
    <DiagnosticReview v-if="draft && active" :draft="draft" @close="draft=null"/>
  </section>
</template>
<style scoped>
.ops-home { flex: 1; min-width: 0; min-height: 0; overflow: auto; container: fleet / inline-size }
.content { max-width: 1450px; margin: auto; padding: 20px clamp(13px,2.5cqw,28px) 28px; overflow-wrap: anywhere }
header,.commands,.tools,.tools label,.signal,.row-actions,.host-line,.health strong,.stage,.sub {
  display: flex; align-items: center; gap: 8px;
}
header,.signal,.tools,.row-actions,.sub,.commands { flex-wrap: wrap }
header,.signal { justify-content: space-between }
h1 { font-size: 23px; font-weight: 650 }
h2 { font-size: 15px; font-weight: 600 }
.commands button,.tools button { padding-inline: 11px; gap: 6px; min-height: 35px }
.tools { margin: 15px 0 }
.tools label { flex: 1 1 130px; max-width: 420px; position: relative; min-width: 0 }
.tools svg { color: var(--muted) }
.tools label svg { position: absolute; left: 11px; pointer-events: none }
select,input { height: 35px; padding: 5px 10px; font-size: 13px; min-width: 0; border-color: var(--line) }
select { width: clamp(110px,21%,200px) }
.tools input { width: 100%; padding-left: 34px }
.tools button[aria-pressed=true],.star[aria-pressed=true],.tools button[aria-pressed=true] svg,.warning,.host-row[data-bucket=review] .health strong { color: var(--warning) }
.tools button[aria-pressed=true] { background: var(--warning-fill); border-color: currentColor }
.counts { display: grid; grid-template-columns: repeat(4,minmax(0,1fr)); gap: 11px }
.counts button {
  --tone: var(--accent);
  display: grid; grid-template-columns: auto 1fr; align-items: center;
  min-width: 0; gap: 6px 8px; padding: 12px 14px; text-align: left;
  color: var(--secondary); box-shadow: var(--shine); border-radius: var(--round-block);
  background: var(--layer); font-size: 13px;
}
.counts [data-kind=alert] { --tone: var(--danger) }
.counts [data-kind=review] { --tone: var(--warning) }
.counts [data-kind=ok] { --tone: var(--success) }
.counts button[aria-pressed=true] { background: var(--accent-soft); border-color: var(--v-accent) }
.counts button:hover { background: var(--v-hover) }
.counts strong { font: 600 27px/1.18 "Segoe UI",sans-serif; color: var(--tone); white-space: nowrap }
.counts [data-kind=all] strong { color: var(--text) }
.counts small { color: var(--muted); font-size: 11px; font-weight: 400 }
.metric-label { white-space: nowrap }
.counts veil-icon,.distribution,.ratio { justify-self: end; color: var(--tone) }
.distribution { border-radius: 50%; width: 31px; height: 31px; mask: radial-gradient(transparent 46%, black 50%) }
.ratio { width: min(100%, 95px); height: 5px; border-radius: 4px; background: var(--line); overflow: hidden }
.ratio i { display: block; height: 100%; border-radius: inherit; background: currentColor }
.signal { margin: 10px 0; gap: 5px; font-size: 12px; color: var(--muted); line-height: 1.55 }
.signal > span { flex: 1 1 160px }
.hosts { list-style: none; padding: 0; margin: 0; border: 1px solid var(--line); border-radius: var(--round-block); overflow: hidden; background: var(--control) }
.host-row { padding: 9px 12px; display: grid; grid-template-columns: minmax(0,1fr); gap: 6px 15px; align-items: center }
.host-row + .host-row { border-top: 1px solid var(--line) }
.host-row[data-bucket=alert] { box-shadow: inset 3px 0 var(--danger); background: var(--danger-fill) }
.host-row:hover { background-color: var(--v-hover) }
.host-info,.host-data { min-width: 0 }
.host-data { display: grid; gap: 4px; align-content: center }
.host-line { gap: 5px; min-width: 0 }
.star,.server,.link,.recent > button { border: 0; background: transparent; min-width: 0 }
.star { color: var(--muted); width: 29px; padding: 4px; flex: none }
.server { padding: 3px 4px; display: flex; align-items: flex-start; flex-direction: column; gap: 3px; line-height: 1.45; text-align: left; overflow-wrap: anywhere }
.server strong { font-size: 14px; font-weight: 600 }
.server span,.health span,.sub,.case small,.recent time,.recent p,.empty { color: var(--muted); font-size: 12px }
.health { margin-left: auto; text-align: right; flex-shrink: 0; max-width: 47% }
.health strong { font-weight: 500; font-size: 12px; gap: 5px; justify-content: flex-end; margin-bottom: 3px; color: var(--success) }
.health strong svg { flex: none }
.service-issues,.host-row[data-bucket=alert] .health strong,[role=alert],.title.alert { color: var(--danger) }
.sub { margin-top: 4px; gap: 3px 10px; line-height: 1.55 }
.sub,.metrics,.incidents,.row-actions { margin-left: 38px; min-width: 0 }
.metrics { font-size: 12px; font-variant-numeric: tabular-nums }
.metrics.old { color: var(--muted) }
.metrics.old .resource-readings { opacity: .78 }
.old-label { color: var(--warning) }
.case { width: 100%; justify-content: space-between; line-height: 1.65; text-align: left; padding: 6px 10px; background: var(--layer); gap: 6px }
.case + .case { margin-top: 5px }
.case span:first-child { min-width: 0 }
.case strong { font-weight: 600 }
.case small { display: block }
.case code { overflow-wrap: anywhere }
.stage { flex: none; gap: 2px; color: var(--accent) }
.row-actions { gap: 2px 4px }
.link { color: var(--secondary); font-size: 12px; gap: 5px; padding: 5px 7px; min-height: 29px }
.row-actions button:first-child,.signal .link,.recent .link { color: var(--accent) }
.recent { margin-top: 18px; padding-top: 12px; border-top: 1px solid var(--line) }
.recent header { margin-bottom: 6px }
.recent p { padding-block: 8px }
.recent > button { display: grid; grid-template-columns: 78px 64px minmax(0,1fr) 14px; gap: 6px; text-align: left; padding: 8px 4px; width: 100% }
.topic { overflow: hidden; text-overflow: ellipsis; white-space: nowrap }
.title.action { color: var(--accent) }
.empty { padding: 35px 8px; display: flex; align-items: center; text-align: center; flex-direction: column; gap: 10px }
.empty strong { color: var(--text); font-size: 15px }
@container fleet (min-width: 555px) {
  .host-row { grid-template-columns: minmax(164px,29%) minmax(0,1fr); gap: 15px }
  .metrics,.incidents,.row-actions { margin-left: 0 }
  .host-line { display: grid; grid-template-columns: 29px minmax(0,1fr); gap: 0 5px }
  .server { width: 100%; align-items: flex-start }
  .server strong,.server span { width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap }
  .health { grid-column: 2; margin-left: 4px; max-width: none; text-align: left; display: flex; flex-wrap: wrap; gap: 3px 9px }
  .health strong { justify-content: flex-start; margin: 0 }
  .metrics :deep(.resource-readings) { grid-template-columns: repeat(5,minmax(0,1fr)); gap: 8px; margin: 0 }
  .row-actions { gap: 3px; margin-left: -4px }
  .row-actions button { padding-inline: 5px }
  .case { padding: 5px 9px }
  .case small:first-of-type { display: inline; margin-left: 5px }
  .sub { margin-top: 3px }
}
@container fleet (min-width: 555px) and (max-width: 734px) {
  .host-row { padding: 8px; gap: 11px }
  .metrics :deep(.resource-readings) { gap: 5px }
  .metrics :deep(dd) { font-size: 12px }
  .health span,.server span,.case small { font-size: 11px }
  .row-actions button { padding-inline: 4px; font-size: 11px; gap: 4px }
  .row-actions { gap: 1px }
}
@container fleet (max-width: 734px) {
  h1 { font-size: 20px }
  .content { padding-top: 15px }
  .commands button,.tools button { font-size: 12px; padding-inline: 9px }
  .counts { gap: 8px }
  .counts button { padding: 10px; gap: 6px 4px }
  .counts strong { font-size: 24px }

}
@container fleet (max-width: 554px) {
  .metrics :deep(.resource-readings) { grid-template-columns: repeat(auto-fit,minmax(min(100%,84px),1fr)); gap: 7px }
}
@container fleet (max-width: 510px) {
  .counts { gap: 5px }
  .counts button { grid-template-columns: 1fr; gap: 3px; padding: 9px 5px; text-align: center; font-size: 11px }
  .counts strong { font-size: 21px }
  .counts veil-icon,.ratio,.distribution { display: none }
  .signal { margin-bottom: 8px }
  .sub,.incidents,.row-actions,.metrics { margin-left: 4px }
  .row-actions { column-gap: 0 }
  .row-actions .link { font-size: 11px; padding-inline: 6px }
  .recent > button { grid-template-columns: 66px 52px minmax(0,1fr) 14px }
  .health span,.case small,.sub,.recent time { font-size: 11px }
}
</style>
