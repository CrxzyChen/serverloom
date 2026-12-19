<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { Boxes, Star, Search, RefreshCw, Square, X, NotebookPen, CircleAlert, Timer } from 'lucide-vue-next'
import { compareServices, failures, localDate, serviceNote, sourceHint, sources, titles } from '../../electron/service-view.mjs'
import { pin } from '../../electron/operations.mjs'

const props=defineProps({server:{type:Object,required:true}, incidentAt:Number, allowNote:Boolean, remaining:Number})
const emit=defineEmits(['close','insert'])
const dialog=ref(), list=ref(), now=ref(Date.now()), auto=ref(false), error=ref(''), pending=ref('')
const source=ref(''), filter=ref('all'), search=ref('')
const current=shallowRef(), previous=shallowRef()
const follows=shallowRef([]), saving=ref(false), confirmRemove=ref(''), followError=ref('')
const selected=computed(()=>new Map(follows.value.map(row=>[row.kind+row.id,row.uid])))
const uid=row=>selected.value.get(row.kind+row.item.id)
let readingId=''
function applyFollows(data) {
  follows.value=data.rows.filter(r=>r.key===identity)
  followError.value=data.error||''
}
async function toggle(row) {
  if (saving.value || disposed || pending.value || identity!==pin(props.server)) return
  const remove=uid(row)
  if (remove && confirmRemove.value!==remove) { confirmRemove.value=remove;return }
  if (!remove && (stale.value || row.gone || current.value?.[row.kind].partial)) return
  const {id,connectionVersion,authorizationId=''}=props.server
  saving.value=true
  try {
    applyFollows(await window.servers.followService({id,connectionVersion,authorizationId,
      requestId:readingId,kind:row.kind,serviceId:row.item.id,remove}))
    confirmRemove.value=''
  } catch(e) { followError.value=e.message.replace(/^.*Error: /,'') }
  finally { saving.value=false }
}
const snapshot=computed(()=>compareServices(current.value,previous.value,props.incidentAt))
const stale=computed(()=>!!current.value && (error.value!=='' || now.value/1000-current.value.at>90 || now.value/1000<current.value.at-5))
const scope=computed(()=>{
  const needle=search.value.trim().toLowerCase()
  return snapshot.value.rows.filter(r=>(!source.value||source.value===r.kind) &&
    (!needle || [r.item.name,r.item.id,r.status,r.item.state,r.item.sub,r.item.result,r.item.health,r.kind]
      .some(s=>s?.toLowerCase().includes(needle)))).sort((a,b)=>Number(!!uid(b))-Number(!!uid(a)))
})
const filters=computed(()=>[
  {id:'all',name:'全部',rows:scope.value},
  {id:'bad',name:'异常',rows:scope.value.filter(r=>r.tone==='bad')},
  {id:'changed',name:'变化',rows:scope.value.filter(r=>r.change)},
  {id:'followed',name:'关注',rows:scope.value.filter(uid)}
])
const shown=computed(()=>filters.value.find(x=>x.id===filter.value).rows)
const hints=computed(()=>sources.map(k=>sourceHint(k,current.value?.[k])).filter(Boolean))
const compared=computed(()=>snapshot.value.compared.filter(k=>!source.value||k===source.value))
const identity=pin(props.server)
let timer, nextAt, disposed=false

function stop() {
  auto.value=false
  const id=pending.value
  pending.value=''
  if (id) {
    previous.value=undefined
    error.value='本次查询已取消'
    void window.servers.cancelServiceStatus(id).catch(()=>{})
  }
}
function close() {
  stop()
  dialog.value?.close()
  emit('close')
}
function visibility() {
  if (document.hidden) stop()
}
async function refresh() {
  if (disposed || saving.value || pending.value || document.hidden || pin(props.server)!==identity) return
  confirmRemove.value=''
  const requestId=pending.value=crypto.randomUUID()
  const {id,connectionVersion,authorizationId=''}=props.server
  try {
    const data=await window.servers.serviceStatus({id,connectionVersion,authorizationId,requestId})
    if (pending.value!==requestId || disposed || pin(props.server)!==identity) return
    previous.value=error.value?undefined:current.value
    current.value=data
    readingId=requestId
    error.value=''
    if (sources.every(k=>data[k].state!=='ok')) auto.value=false
    try {
      const records=await window.servers.followedServices()
      if (!disposed && requestId===pending.value) applyFollows(records)
    } catch { followError.value='无法读取关注列表' }
    if (data.followError) followError.value=data.followError
  } catch(e) {
    if (pending.value!==requestId || disposed) return
    auto.value=false
    previous.value=undefined
    error.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
  } finally {
    if (pending.value===requestId) {
      pending.value=''
      now.value=Date.now()
      nextAt=now.value+30000
    }
  }
}
function choose(kind) {
  source.value=source.value===kind?'':kind
  filter.value='all'
}
function insert(row) {
  now.value=Date.now()
  if (disposed || !props.allowNote || stale.value || pending.value || row.gone || pin(props.server)!==identity) return
  const text=serviceNote(row,current.value.at)
  if (text.length>props.remaining) return
  emit('insert',text)
  close()
}
function summary(kind) {
  const data=current.value?.[kind]
  if (!data) return pending.value?'查询中':'未取得'
  if (data.state!=='ok') return failures[data.state] || '查询失败'
  const issues=snapshot.value.rows.filter(row=>row.kind===kind && row.tone==='bad').length
  return data.items.length+' 项'+(issues?' · '+issues+' 异常':'')+(data.partial?' · 不完整':'')
}
watch(()=>pin(props.server),close)
watch([search,source,filter],()=>{ if(list.value)list.value.scrollTop=0 })
watch(auto,()=>{nextAt=Date.now()+30000})
onMounted(()=>{
  dialog.value.showModal()
  document.addEventListener('visibilitychange',visibility)
  timer=setInterval(()=>{
    now.value=Date.now()
    if (auto.value && !pending.value && now.value>=nextAt && !document.hidden && document.hasFocus()) refresh()
  },1000)
  refresh()
})
onBeforeUnmount(()=>{
  disposed=true
  stop()
  if (readingId) void window.servers.cancelServiceStatus(readingId).catch(()=>{})
  clearInterval(timer)
  document.removeEventListener('visibilitychange',visibility)
})
</script>
<template>
  <Teleport to="body">
    <dialog ref="dialog" class="service-dialog" aria-label="服务状态" @cancel.prevent="close">
      <header>
        <div class="heading"><Boxes :size="18"/><h2>服务状态</h2><strong>{{server.name}}</strong></div>
        <button class="close" aria-label="关闭服务状态" @click="close"><X :size="18"/></button>
      </header>
      <div class="controls">
        <span role="status">{{pending?'正在查询…':current?(stale?'上次结果 · 已过期 ':'查询于 ')+localDate(current.at):'按当前 SSH 账户只读查询'}}</span>
        <label title="仅在此窗口处于前台时刷新"><input v-model="auto" type="checkbox"/>每 30 秒刷新</label>
        <button v-if="pending" @click="stop"><Square :size="14"/>取消查询</button>
        <button v-else class="primary" @click="refresh"><RefreshCw :size="14"/>刷新状态</button>
      </div>
      <p v-if="incidentAt" class="context"><Timer :size="15"/>告警触发于 {{localDate(incidentAt)}} · 当前状态仅供对照</p>
      <div class="providers" aria-label="按来源筛选">
        <button v-for="k in sources" :key="k" :aria-pressed="source===k" :aria-label="titles[k]+' 来源'" @click="choose(k)">
          <component :is="k==='docker'?Box:ServerCog" :size="16"/>{{titles[k]}}
          <span :class="{warn:current && (current[k].state!=='ok'||current[k].partial)}">{{summary(k)}}</span>
        </button>
      </div>
      <div v-if="error || followError || hints.length" class="notices" role="status">
        <p v-if="error"><CircleAlert :size="14"/>{{error}}</p>
        <p v-if="followError"><CircleAlert :size="14"/>{{followError}}</p>
        <p v-for="text in hints" :key="text"><CircleAlert :size="14"/>{{text}}</p>
      </div>
      <div class="toolbar">
        <div class="filters">
          <button v-for="item in filters" :key="item.id" :aria-pressed="filter===item.id" @click="filter=item.id">
            {{item.name}} <span :class="{bad:item.id==='bad' && item.rows.length}">{{item.rows.length}}</span>
          </button>
        </div>
        <div class="search">
          <Search :size="14"/>
          <input v-model="search" aria-label="搜索服务或容器" placeholder="名称、容器 ID 或状态" type="search" maxlength="255" autocomplete="off" spellcheck="false"/>
        </div>
      </div>
      <div ref="list" class="service-list" :aria-busy="!!pending" tabindex="0" aria-label="服务查询结果">
        <div v-if="!shown.length" class="empty">
          <template v-if="pending">只读查询 Docker 和 systemd…</template>
          <template v-else-if="!current || sources.every(k=>current[k].state!=='ok')">暂时无法取得服务状态，请核对连接和权限。</template>
          <template v-else-if="source && current[source].state!=='ok'">此来源不可用。可以切换到另一个来源。</template>
          <template v-else-if="search">没有匹配项，请更换搜索条件。</template>
          <template v-else-if="filter==='changed'">{{compared.length?'本次未检测到变化。':'需要在 5 分钟内连续取得两次完整结果。'}}</template>
          <template v-else-if="filter==='followed'">当前列表中没有已关注的服务。可在运维总览查看所有关注项。</template>
          <template v-else-if="filter==='bad'">已返回的项目中没有明确异常。</template>
          <template v-else>此范围未列出容器或服务。</template>
        </div>
        <div v-for="row in shown" :key="row.kind+row.item.id" class="service-row" :class="{old:row.gone}">
          <button class="follow" :aria-label="(uid(row)?'取消关注 ':'关注 ')+row.item.name"
            :aria-pressed="!!uid(row)" @click="toggle(row)"
            :title="uid(row)?'已关注，点击取消':current[row.kind].partial?'列表不完整，请重新查询':'关注并置顶，在本机保留变化记录'"
            :disabled="saving || !!pending || (!uid(row) && (stale || row.gone || current[row.kind].partial))">
            <Star :size="17" :fill="uid(row)?'currentColor':'none'"/>
          </button>
          <div class="description">
            <strong :title="row.item.name">{{row.item.name}}</strong>
            <span>{{titles[row.kind]}}<template v-if="row.kind==='docker'"> · {{row.item.id.slice(0,12)}}</template></span>
          </div>
          <div class="metrics">
            <strong :class="row.tone"><i/>{{row.status}}</strong>
            <span v-if="row.detail">{{row.detail}}</span>
          </div>
          <button v-if="allowNote && !row.gone" class="note" :disabled="stale || !!pending || serviceNote(row,current.at).length>remaining"
            :title="serviceNote(row,current.at).length>remaining?'备注剩余空间不足':'仅填入草稿，需要手动保存'"
            :aria-label="'填入备注 '+row.item.name" @click="insert(row)"><NotebookPen :size="14"/>填入备注</button>
          <div v-if="row.change || !row.gone && row.item.changedAt" class="extra">
            <span v-if="row.change" class="change">{{row.change}}</span>
            <span v-if="row.item.changedAt && !row.gone">状态变更 {{localDate(row.item.changedAt)}}{{row.skew?' · 主机时间待核对':''}}</span>
            <span v-if="row.near" class="near">告警前后 10 分钟内</span>
          </div>
          <div class="extra" v-if="confirmRemove && confirmRemove===uid(row)">
            <span>取消关注将清除这项服务的本机变化记录。</span>
            <button :disabled="saving" @click="toggle(row)">确认取消关注</button>
            <button @click="confirmRemove=''">保留</button>
          </div>
        </div>
      </div>
      <footer>
        <span v-if="compared.length">{{compared.map(k=>titles[k]).join('、')}} 与 {{localDate(previous.at)}} 的结果对照。未再列出不代表已删除。</span>
        <span v-else>星标服务将在本机加密保留最近 12 条变化。仅在前台查询，不会开启后台提醒。</span>
      </footer>
    </dialog>
  </Teleport>
</template>
<style scoped>
.service-dialog { --dim:color-mix(in srgb,var(--muted) 58%,var(--text)); width:min(810px,95vw); max-height:92dvh; padding:0; background:var(--surface); font-size:13px; font-variant-numeric:tabular-nums; overflow-wrap:anywhere; }
.service-dialog[open] { display:flex; flex-direction:column; }
header,.heading,.controls,.controls label,.providers,.toolbar,.filters,.search,p,.extra { display:flex; align-items:center; gap:8px; }
header,.controls,.toolbar { justify-content:space-between; }
header { padding:14px 18px 7px 20px; }
.heading { min-width:0; }
.heading svg,.change { color:var(--accent); }
h2 { margin:0; font-size:17px; color:var(--text); flex:none; }
.heading strong { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; padding-left:12px; border-left:1px solid var(--line-strong); margin-left:4px; font-weight:500; }
button { font:inherit; min-height:32px; gap:6px; }
button.close { padding:6px; background:transparent; border-color:transparent; flex:none; }
button:hover:not(:disabled) { background:var(--overlay); }
:focus-visible { outline:2px solid var(--accent); outline-offset:1px; }
.controls,.toolbar,.extra { flex-wrap:wrap; }
.controls,.toolbar,.providers,.notices,.context { margin:0 20px 10px; }
.controls>span,.controls label,.search,.description span,.metrics span,footer,.empty,.extra { font-size:12px; color:var(--dim); }
.controls label { margin:0 4px 0 auto; flex-direction:row; gap:6px; cursor:pointer; }
input[type=checkbox] { margin:0; accent-color:var(--accent); width:14px; height:14px; }
.controls .primary { color:var(--accent); background:var(--accent-soft); }
.providers button { padding:9px 12px; justify-content:flex-start; flex:1; border:1px solid var(--line-strong); background:var(--raised); flex-wrap:wrap; }
.providers span { margin-left:auto; color:var(--dim); font-size:12px; }
.providers button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); border-color:var(--accent); }
p { line-height:1.5; font-size:12px; margin:0; }
p svg,.heading svg { flex:none; }
.notices { flex:none; max-height:76px; overflow:auto; }
.notices,.warn,.near,.providers span.warn { color:var(--warning); }
.filters { gap:2px; }
.filters button { padding:6px 11px; border:0; background:transparent; }
.filters button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); }
.search { padding:0 10px; background:var(--canvas); border:1px solid var(--line-strong); border-radius:5px; }
.search:focus-within { border-color:var(--accent); }
.search input { color:var(--text); border:none; outline:none; padding:0; background:transparent; height:32px; width:175px; }
.service-list { overflow:auto; min-height:105px; height:min(430px,49dvh); border-block:1px solid var(--line); }
.service-list:focus-visible { outline-offset:-2px; }
.empty { display:grid; place-items:center; min-height:100%; padding:26px; }
.service-row { padding:12px 20px; display:grid; grid-template-columns:19px minmax(0,1.18fr) minmax(0,1fr) auto; gap:4px 12px; align-items:center; }
.service-row+.service-row { border-top:1px solid var(--line); }
.follow { width:30px; min-width:0; margin-left:-6px; padding:0; border:0; background:transparent; color:var(--dim); }
.follow[aria-pressed=true]{color:var(--warning)}
.filters { flex-wrap:wrap }
.service-row:hover { background:var(--raised); }
.description,.metrics { display:grid; gap:4px; min-width:0; }
.description strong,.metrics strong { font-size:13px; font-weight:550; }
.metrics strong { display:flex; align-items:center; gap:7px; }
.metrics i { display:inline-block; width:6px; height:6px; border-radius:50%; background:currentColor; }
.muted,.old,.service-row>svg { color:var(--dim); }
.ok { color:var(--success); }
.bad { color:var(--danger); }
.extra { grid-column:2/-1; gap:4px 15px; }
.note { font-size:12px; background:transparent; padding:4px 8px; }
footer { line-height:1.6; padding:10px 20px; }
@media (max-width:670px) {
  .service-row { padding:10px 14px; gap:5px 9px; grid-template-columns:16px minmax(0,1.05fr) minmax(0,1fr); }
  .note { grid-column:2/-1; justify-self:start; }
  .providers,.controls,.toolbar,.context,.notices { margin-inline:14px; }
  .filters button { padding:6px 8px; }
  .search { flex:1 1 145px; }
  .search input { min-width:0; width:100%; }
  .service-dialog { max-height:95dvh; }
}
@media (max-height:500px) {
  header { padding-block:7px 4px; }
  .controls,.toolbar,.providers,.notices,.context { margin-bottom:6px; }
  .providers button { padding-block:6px; }
  footer { padding-block:6px; }
}
</style>
