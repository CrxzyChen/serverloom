<script setup>
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ArrowLeft, Box, ChevronDown, ChevronRight, RefreshCw, Search, ServerCog, Square, Star } from 'lucide-vue-next'
import { matchesEvent, pin } from '../../electron/operations.mjs'
import { localDate, titles } from '../../electron/service-view.mjs'
import ServiceWatchPanel from './ServiceWatchPanel.vue'
import ServiceHealthBar from './ServiceHealthBar.vue'
import ServiceBatch from './ServiceBatch.vue'
import { category, categoryNames, healthCounts, interrupted, maintenance, matchesBatch } from '../../electron/service-health.mjs'
import { watchRules } from '../../electron/inspection-alerts.mjs'

const props=defineProps({active:Boolean,servers:Array,groups:Array,snapshot:Object,initialGroup:String,monitor:Object,request:Object})
const emit=defineEmits(['back','services','incident'])
const api=window.servers
const records=shallowRef([]), group=ref(props.initialGroup??'*'), query=ref('')
const filter=ref(props.request?.batch?'batch':props.request?.open?'open':props.request?.health?'h-'+props.request.health:'all')
const preview=shallowRef(null)
const board=ref(null)
const loading=ref(true), notice=ref(''), error=ref(''), running=ref(false), progress=ref('')
const opened=ref(''), removing=ref(''), saving=ref(false)
const clock=()=>Math.floor(Date.now()/1000), now=ref(clock())
const hosts=computed(()=>new Map(props.servers.map(s=>[pin(s),s])))
const identity=computed(()=>JSON.stringify(props.servers.map(s=>[pin(s),s.groupId]).sort()))
const target=s=>({id:s.id,connectionVersion:s.connectionVersion,authorizationId:s.authorizationId||''})
const clean=e=>e.message.replace(/^.*Error: /,'')
const rows=computed(()=>{
  const result=[], word=query.value.trim().toLowerCase()
  for (const entry of records.value) {
    const host=hosts.value.get(entry.key)
    if (!host || (group.value!=='*' && (host.groupId||'')!==group.value)) continue
    if (word && ![host.name,host.host,entry.name,entry.id,entry.kind].some(v=>v.toLowerCase().includes(word))) continue
    const stale=!entry.live || now.value-entry.at>90 || now.value-entry.at< -5
    const status=entry.failed?'查询中断':stale?'待刷新':entry.status
    const bucket=stale || entry.tone==='unknown' || entry.tone==='warn'?'review':entry.tone==='bad'?'bad':'other'
    result.push({...entry,host,stale,bucket,label:status})
  }
  const rank={bad:0,review:1,other:2}
  return result.sort((a,b)=>Number(!!b.watch?.since)-Number(!!a.watch?.since) || rank[a.bucket]-rank[b.bucket] || a.host.name.localeCompare(b.host.name,'zh-CN') ||
    a.name.localeCompare(b.name))
})
function matches(row, option) {
  if (option==='open') return !!row.watch?.since
  if (option==='active') return row.watch?.enabled
  if (option==='batch') return matchesBatch(row.watch,props.request?.batch)
  if (option==='h-interrupted') return interrupted(row.watch,now.value)
  if (option==='h-quiet') return row.watch?.enabled && maintenance(row.watch,now.value)
  if (option.startsWith('h-')) return row.watch && category(row.watch,now.value)===option.slice(2)
  return option==='all' || row.bucket===option
}
function monitorLabel(w) {
  const state=category(w,now.value)
  const labels=[w.enabled?'监控中':'监控已暂停']
  if(w.enabled && !(state==='pending' && w.pendingAt)) labels.push(categoryNames[state])
  if(w.since) labels.push('未恢复')
  if(w.pendingAt) labels.push(w.since?'恢复待确认':'异常待确认')
  if(interrupted(w,now.value)) labels.push('检查中断')
  if(w.enabled && maintenance(w,now.value)) labels.push('静默中')
  return labels.join(' · ')
}
const visible=computed(()=>rows.value.filter(row=>matches(row,filter.value)))
const health=computed(()=>healthCounts(rows.value.map(r=>r.watch),now.value))
const monitorHint=computed(()=>{
  const m=props.monitor
  if(m?.error) return m.error
  if(m?.count && m.held) return '调度已暂停，服务监控暂不执行'
  if(m?.offline) return '当前离线，联网后继续检查服务'
  if(m?.count && !m.supported) return '系统不支持桌面通知，后台检查结果仍保留在此处'
  if(m?.running) return '正在后台检查 '+m.running+' 台主机'
  return m?.count?'后台计划间隔 15 分钟。检查中断和静默可能与其他状态重叠。手动刷新不会触发提醒。':'展开服务可开启后台监控。手动读数超过 90 秒需重新核对。'
})
const targets=computed(()=>[...new Set(visible.value.map(r=>r.host))])
const tabs=computed(()=>[['all','全部'],['bad','异常'],['review','待核对'],['active','监控中'],['open','未恢复'],
  ...(props.request?.batch?[['batch','本次通知']]:[])].map(([id,label])=>({
  id,label,count:rows.value.filter(r=>matches(r,id)).length
})))
function nearby(row,event) {
  return props.snapshot.events.filter(e=>e.kind==='alert' && matchesEvent(e,row.host) && Math.abs(e.at-event.at)<=600)
    .sort((a,b)=>Math.abs(a.at-event.at)-Math.abs(b.at-event.at))
}
let epoch=0, pending='', pendingHost=''
function apply(data) {
  records.value=data.rows
  error.value=data.error
  now.value=clock()
  if (loading.value && filter.value==='batch') {
    opened.value=visible.value[0]?.uid || ''
    nextTick(()=>board.value?.querySelector('.notice.match')?.scrollIntoView({block:'center'}))
  }
}
async function load() {
  const token=++epoch
  try {
    const data=await api.followedServices()
    if (token===epoch) apply(data)
  } catch(e) { if(token===epoch) error.value=clean(e) }
  finally { if(token===epoch) loading.value=false }
}
function stop() {
  epoch++
  if (pending) {
    records.value=records.value.map(r=>r.key===pendingHost?{...r,failed:true,live:false}:r)
    void api.cancelServiceStatus(pending).catch(()=>{})
  }
  if (running.value) notice.value='已停止刷新，未完成的主机请重新核对'
  pending=''
  running.value=false
}
function hide() { if(document.hidden) stop();else if(props.active) load() }
async function refresh() {
  if (!props.active || running.value || saving.value || document.hidden) return
  const list=targets.value, token=++epoch
  running.value=true
  error.value=notice.value=removing.value=''
  let failed=0
  try {
    for (const [i,host] of list.entries()) {
      if (epoch!==token || document.hidden || !props.active) return
      pending=crypto.randomUUID()
      pendingHost=pin(host)
      progress.value=(i+1)+' / '+list.length+' · '+host.name
      try {
        const next=await api.refreshFollowed({...target(host),requestId:pending})
        if (epoch!==token) return
        records.value=records.value.filter(r=>r.key!==pendingHost).concat(next.rows)
        if(next.error) error.value=next.error
        now.value=clock()
      } catch(e) {
        if(epoch!==token) return
        failed++
        records.value=records.value.map(r=>r.key===pin(host)?{...r,failed:true,live:false}:r)
        error.value=clean(e)
      }
    }
    notice.value='已查询 '+list.length+' 台'+(failed?' · '+failed+' 台连接或查询中断':'')
  } finally { if(epoch===token){ pending='';running.value=false } }
}
async function configure(row,mode) {
  if(running.value || saving.value) return
  saving.value=true
  const token=++epoch
  try {
    const data=await api.watchService({...target(row.host),uid:row.uid,revision:row.watch?.revision||'',mode})
    if (token===epoch) {
      apply(data)
      notice.value=mode==='pause'?'监控已暂停，保留原记录':mode==='silent'?'监控中，仅记录变化':'服务监控和通知已开启'
      if(filter.value==='active' && mode==='pause') filter.value='all'
    }
  } catch(e) { if(token===epoch) error.value=clean(e) }
  finally {saving.value=false}
}
function plan(anchor) {
  const list=anchor ? records.value.filter(r=>r.key===anchor.key && r.watch?.enabled)
    .map(r=>({...r,host:anchor.host})) : visible.value
  if(list.length) preview.value={rows:list,anchor,at:clock()}
}
async function manage({rows,action,value,label}) {
  if(running.value || saving.value || !props.active || document.hidden) return
  saving.value=true
  notice.value=''
  const token=++epoch
  const items=rows.map(r=>({...target(r.host),uid:r.uid,revision:r.watch?.revision||'',since:r.watch?.since||0}))
  try {
    const data=await api.manageServiceWatches({items,action,value})
    if(token===epoch) {
      apply(data)
      notice.value=action==='stage'?'已更新处理状态，仍需后台检查确认恢复':label+' · 已更新 '+items.length+' 项'
      if(!visible.value.length && filter.value!=='batch') filter.value='all'
    }
  } catch(e) { if(token===epoch) error.value=clean(e) }
  finally {preview.value=null;saving.value=false}
}
async function remove(row) {
  if(running.value||saving.value) return
  if(removing.value!==row.uid){removing.value=row.uid;return}
  saving.value=true
  const token=++epoch
  try {
    const data=await api.followService({...target(row.host),kind:row.kind,serviceId:row.id,remove:row.uid})
    if (token===epoch) {apply(data);opened.value=removing.value='';notice.value='已取消关注'}
  } catch(e) { if(token===epoch) error.value=clean(e) }
  finally {saving.value=false}
}
watch([()=>props.active,identity],([active])=>{
  stop()
  preview.value=null
  if (group.value && group.value!=='*' && !props.groups.some(g=>g.id===group.value)) group.value='*'
  if(active) load()
},{immediate:true})
watch([group,query],()=>{filter.value='all';removing.value='';if(running.value) stop()},{flush:'sync'})
watch(filter,()=>{removing.value='';if(running.value) stop()},{flush:'sync'})
watch(()=>props.monitor?.serial,()=>{
  if(props.active && !saving.value && !running.value && !document.hidden) load()
})
const timer=setInterval(()=>{if(props.active) now.value=clock()},1000)
document.addEventListener('visibilitychange',hide)
onBeforeUnmount(()=>{stop();clearInterval(timer);document.removeEventListener('visibilitychange',hide)})
</script>
<template>
  <section ref="board" class="service-board" aria-label="关注服务总览">
    <header>
      <button class="icon" aria-label="返回运维总览" @click="emit('back')"><ArrowLeft :size="18"/></button>
      <h1>关注服务</h1>
      <button :disabled="!visible.length || running || saving || snapshot.held" @click="plan()">批量管理</button>
      <button v-if="running" @click="stop"><Square :size="14"/>停止刷新</button>
      <button v-else class="primary" :disabled="!targets.length || saving || snapshot.held" @click="refresh">
        <RefreshCw :size="14"/>刷新关注 · {{targets.length}} 台
      </button>
    </header>
    <div class="scope">
      <select v-model="group" aria-label="服务分组">
        <option value="*">全部分组</option><option v-for="g in groups" :key="g.id" :value="g.id">{{g.name}}</option><option value="">未分组</option>
      </select>
      <label><Search :size="15"/><input v-model="query" type="search" placeholder="搜索主机、服务或容器 ID" aria-label="搜索关注服务"/></label>
    </div>
    <div class="filters" role="group" aria-label="按服务状态筛选">
      <button v-for="tab in tabs" :key="tab.id" :aria-pressed="tab.id===filter" @click="filter=tab.id">
        {{tab.label}} <b :class="tab.id">{{tab.count}}</b>
      </button>
    </div>
    <ServiceHealthBar :counts="health" title="后台监控" :selected="filter.startsWith('h-')?filter.slice(2):''"
      @select="filter=filter==='h-'+$event?'all':'h-'+$event"/>
    <p role="status">{{running?progress:notice||monitorHint}}</p>
    <p v-if="notice && (monitor?.error || monitor?.held || monitor?.offline)" class="review">{{monitorHint}}</p>
    <p v-if="error" class="review" role="alert">{{error}}</p>
    <div v-if="!visible.length" class="blank">
      <Star :size="23"/>
      <strong>{{loading?'读取关注记录…':filter==='batch'?'此通知的监控记录已不在本机':records.length?'当前范围没有匹配的服务':'还没有关注服务'}}</strong>
      <p v-if="!loading && !records.length">打开主机的服务状态，点击星标即可关注。</p>
      <button v-if="!records.length" @click="emit('back')">选择主机</button>
      <button v-else @click="group='*';query='';filter='all'">查看全部关注</button>
    </div>
    <article v-for="r of visible" :key="r.uid" :data-bucket="r.bucket">
      <div class="line">
        <button class="expand" :aria-expanded="opened===r.uid" :aria-label="'变化记录 '+r.name+' '+r.host.name"
          @click="opened=opened===r.uid?'':r.uid;removing=''">
          <component :is="opened===r.uid?ChevronDown:ChevronRight" :size="15"/>
          <component :is="r.kind==='docker'?Box:ServerCog" :size="17"/>
          <span><strong>{{r.name}}</strong><small>{{r.host.name}} · {{titles[r.kind]}}{{r.kind==='docker'?' · '+r.id.slice(0,12):''}}</small>
            <small v-if="r.watch" :class="{bad:r.watch.since}">
              {{monitorLabel(r.watch)}}
            </small>
          </span>
        </button>
        <div class="status">
          <strong :class="r.bucket">{{r.label}}</strong>
          <small>{{r.stale?'上次 · '+r.status+' · ':''}}{{localDate(r.at)}}</small>
        </div>
        <button class="open" :disabled="running||snapshot.held||r.host.configStatus!=='configured'" @click="emit('services',r.host)">服务状态</button>
      </div>
      <div v-if="opened===r.uid" class="history">
        <ServiceWatchPanel :row="r" :busy="running||saving||snapshot.held" :now="now" :batch="request?.batch"
          @change="configure(r,$event)" @quiet="plan(r)" @stage="manage({rows:[r],action:'stage',value:$event})"/>
        <strong>变化记录</strong><p>按本机观察时间记录。同一主机前后 10 分钟的告警仅供对照。</p>
        <p v-if="r.status==='同名容器已更换'" class="review">已保留原容器的关注记录。请在服务状态里核对新 ID 后单独关注。</p>
        <div class="event" v-for="(event,i) in r.history" :key="i">
          <time>{{localDate(event.at)}}</time><span>{{event.text}}</span>
          <button v-for="e of nearby(r,event)" :key="e.seq" class="open" :disabled="running" @click="emit('incident',e)">
            同期告警 · {{watchRules[e.rule]}} · {{localDate(e.at)}} <ChevronRight :size="13"/>
          </button>
        </div>
        <div class="actions">
          <span v-if="removing===r.uid">将停止监控并清除这项服务的本机变化和告警记录。</span>
          <button :disabled="saving||running" @click="remove(r)">{{removing===r.uid?'确认取消关注':'取消关注'}}</button>
          <button v-if="removing===r.uid" @click="removing=''">保留</button>
        </div>
      </div>
    </article>
    <ServiceBatch v-if="preview" :preview="preview" :busy="saving" @cancel="preview=null" @apply="manage"/>
  </section>
</template>
<style scoped>
.service-board{container-type:inline-size}
header,.scope,.filters,label,.expand,.line,.actions,.event{display:flex;align-items:center;gap:9px}
header,.scope,.filters,.actions,.event{flex-wrap:wrap}
header h1{margin:0 auto 0 0;font-size:20px;font-weight:550}
button,select,input{font:inherit;min-height:34px;gap:6px}
button.icon,.expand,.filters button,.open{border-color:transparent;background:transparent}
.open,.filters button[aria-pressed=true]{color:var(--accent)}
.filters button[aria-pressed=true]{background:var(--accent-soft)}
button:hover:not(:disabled){background:var(--overlay)}
.scope{margin:17px 0 12px}
select{max-width:44%;text-overflow:ellipsis}
label{flex:1 1 190px;min-width:0;padding:0 11px;border:1px solid var(--line-strong);border-radius:6px;color:var(--secondary);background:var(--canvas)}
label:focus-within{border-color:var(--accent)}
input{padding:0;border:0;outline:none;background:transparent;flex:1;min-width:0}
p,small,time,.actions span{font-size:12px;color:var(--secondary);line-height:1.6}
p{margin:9px 0 14px}
article{border-top:1px solid var(--line)}
.line{padding:10px 0;display:grid;grid-template-columns:minmax(0,1.3fr) minmax(0,1fr) auto}
.expand{text-align:left;justify-content:flex-start;padding:5px 2px;white-space:normal;min-width:0}
.expand svg{color:var(--secondary);flex:none}
.expand span,.status{display:grid;gap:4px;min-width:0;overflow-wrap:anywhere}
.bad{color:var(--danger)}.review{color:var(--warning)}
.history{background:var(--raised);border-radius:7px;padding:14px 16px;margin-bottom:12px}
.history p{margin:3px 0 10px}
.event{padding:7px 0;border-top:1px solid var(--line);gap:6px 16px}
.event button{white-space:normal;text-align:left;max-width:100%;overflow-wrap:anywhere}
.actions{margin-top:9px;justify-content:flex-end}
.blank{display:grid;justify-items:center;text-align:center;gap:8px;padding:34px 10px}
.blank svg{color:var(--secondary)}
@container(max-width:570px){
 .line{grid-template-columns:minmax(0,1fr) auto;gap:2px 6px}
 .status{grid-column:1;grid-row:2;margin-left:26px;gap:1px}
 .open{padding:4px}
 .line>.open{grid-column:2;grid-row:1/3}
 .filters{gap:0}
 .filters button{padding-inline:7px}
}
</style>
