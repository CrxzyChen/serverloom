<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Clock3, RefreshCw, NotebookPen, Square, Check } from 'lucide-vue-next'
import { incidentKey, describeReview, stages } from '../../electron/operations.mjs'
import { formatReading } from '../../electron/resource-alerts.mjs'
import { Boxes } from 'lucide-vue-next'
import ServiceStatus from './ServiceStatus.vue'

const props = defineProps({ event:Object, snapshot:Object })
const api = window.servers
const key = computed(() => incidentKey(props.event))
const info = ref(null), busy = ref(''), loading = ref(false), request = ref('')
const phase = ref('open'), text = ref(''), error = ref(''), feedback = ref('')
const services=ref(false)
const room=computed(()=>360-text.value.length-(text.value ? 3 : 0))
function appendStatus(value) {
  if (!info.value?.active || busy.value || value.length>room.value) return
  text.value+=(text.value?' · ':'')+value
  feedback.value='已填入备注，确认后请保存记录'
}
defineExpose({
  dirty: computed(() => !!text.value.trim() || !!info.value?.active && phase.value !== info.value.stage),
  saving: computed(() => busy.value === 'save')
})
const date = t => new Date(t*1000).toLocaleString('zh-CN',{month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false})
const message = e => e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
const latest = computed(() => info.value?.actions.findLast(a => a.verdict))
const position = computed(() => {
  const plan = props.snapshot?.plans.find(p => p.id === props.event.planId)
  const target = plan?.targets.find(t => t.id === props.event.serverId)
  const rule = target?.rules?.[props.event.rule]
  return [plan?.revision,target?.invalid,rule?.openSeq,rule?.count,props.event.recoveredAt].join('/')
})
const timeline = computed(() => {
  const e = props.event, entries = []
  const add = (at,label,note='',kind='') => { if (at) entries.push({at,label,note,kind}) }
  const first = e.kind === 'alert' ? e : e.trigger
  add(e.since,'触发告警', first?.value != null ? formatReading(e.rule, first.value, first) : '', 'alert')
  add(e.acknowledgedAt,'已确认告警')
  for (const point of e.samples || []) {
    if (point.at !== e.since && point.at !== (e.recoveredAt || e.recovery?.at)) add(point.stamp,'指标采样',formatReading(e.rule, point.value, e))
  }
  for (const row of info.value?.actions || []) {
    if (row.stage) add(row.at, stages[row.stage],row.unreadable ? '无法在当前账户读取备注' : row.text,'action')
    else add(row.at,'手动复查',describeReview(row,e.rule))
  }
  for (const item of info.value?.history || []) add(item.at, '同期操作',item.label)
  const recovery = e.kind === 'recovery' ? e : e.recovery
  add(e.recoveredAt || recovery?.at,'巡检已确认恢复',recovery?.value != null ? formatReading(e.rule,recovery.value,recovery) : '','recovered')
  return entries.reverse().sort((a,b)=>b.at-a.at)
})
let generation=0, disposed=false
async function refresh(reset=false) {
  const seq = ++generation
  if (!key.value) return
  loading.value=true
  try {
    const next=await api.incidentTimeline(key.value)
    if (disposed || generation!==seq) return
    if (reset || !info.value || (phase.value===info.value.stage && !text.value)) phase.value = next.stage
    info.value=next
  } catch(e) { if (generation===seq) error.value=message(e) }
  finally { if (generation===seq) loading.value=false }
}
watch([key, position],()=>refresh(),{immediate:true})
async function act(review) {
  if (!info.value?.active || busy.value) return
  const {key,revision,head}=info.value
  const ref={ key,revision,head }
  busy.value=review?'check':'save'
  feedback.value=error.value=''
  try {
    if (review) {
      request.value=crypto.randomUUID()
      await api.recheckIncident({ ...ref, requestId:request.value })
    } else {
      await api.saveIncident({ ...ref, stage:phase.value, text:text.value })
      text.value=''
      feedback.value='已保存到本机'
    }
    await refresh(!review)
  } catch(e) { error.value=message(e); await refresh() }
  finally { busy.value=request.value='' }
}
function cancel() {
  if (request.value) void api.cancelInspection(request.value).catch(e=>{ error.value=message(e) })
}
onBeforeUnmount(()=>{disposed=true;generation++;cancel()})
</script>
<template>
  <section v-if="key" class="case-work" aria-label="告警处理">
    <div class="case-title">
      <NotebookPen :size="15"/><strong>{{ info?.active ? '处理记录' : '处理历史' }}</strong>
      <span v-if="info?.active">{{stages[info.stage]}}</span>
      <span v-if="loading && !info" role="status">读取中…</span>
      <button v-if="event.server?.configStatus==='configured'" class="open-services" :disabled="!!busy || snapshot?.held"
        @click="services=true"><Boxes :size="14"/>服务状态</button>
    </div>
    <ServiceStatus v-if="services && event.server" :server="event.server" :incident-at="event.since"
      :allow-note="!!info?.active && !busy" :remaining="room" @insert="appendStatus" @close="services=false"/>
    <template v-if="info?.active && event.server">
      <div class="case-form">
        <select aria-label="处理状态" v-model="phase" :disabled="!!busy">
          <option v-for="(label,id) in stages" :key="id" :value="id">{{label}}</option>
        </select>
        <input v-model="text" aria-label="处理备注" autocomplete="off" spellcheck="false" maxlength="360" placeholder="处理备注（本机加密，勿填凭据）"
          :disabled="!!busy" @keydown.enter="!$event.isComposing && act(false)"/>
        <button :disabled="!!busy || loading || (info.stage===phase && !text.trim())" @click="act(false)">
          <Check :size="14"/>{{busy==='save'?'保存中…':'保存记录'}}
        </button>
      </div>
      <div class="case-review">
        <button v-if="request" @click="cancel"><Square :size="13"/>取消复查</button>
        <button v-else class="primary" :disabled="!!busy || loading || snapshot?.held || snapshot?.offline" @click="act(true)"><RefreshCw :size="14"/>只读复查</button>
        <span v-if="request" role="status">正在查询当前主机…</span>
        <span v-else-if="latest" role="status" class="last-probe">{{date(latest.at)}} · {{describeReview(latest,event.rule)}}</span>
        <span v-else-if="snapshot?.held || snapshot?.offline">暂时无法连接</span>
        <span v-else>只读取当前主机，不执行命令修复</span>
      </div>
      <p class="case-note">复查不累计恢复次数。巡检确认恢复进度 {{info.progress || 0}} / 2<span v-if="info.thresholds"> · 当前恢复值 ≤ {{formatReading(event.rule,info.thresholds.clear)}}</span></p>
    </template>
    <p v-else-if="info && !event.recoveredAt && event.kind!=='recovery'" class="case-note">此条记录已停止跟踪，仅保留历史。</p>
    <div class="unsaved" v-if="text && info && (!info.active || !event.server)">
      <p class="case-note">告警已停止跟踪，备注未保存。可在关闭前复制。</p>
      <input aria-label="未保存的处理备注" :value="text" readonly/>
    </div>
    <p v-if="feedback" role="status" class="saved">{{feedback}}</p>
    <p v-if="error" role="alert">{{error}}</p>
    <details :open="!!info?.actions.length" class="timeline">
      <summary><Clock3 :size="14"/>故障时间线 · {{timeline.length}}</summary>
      <ol>
        <li v-for="(item,index) in timeline" :key="index" :class="item.kind">
          <time>{{date(item.at)}}</time><strong>{{item.label}}</strong><span>{{item.note}}</span>
        </li>
      </ol>
      <p class="case-note">每条告警保留最近 12 条处理与复查记录，优先保留最后一次状态设置。同期工具操作仅供对照，时间相近不能证明因果关系。</p>
    </details>
  </section>
</template>
<style scoped>
.case-work { margin:14px 0; padding:14px 0 0; border-top:1px solid var(--line); font-size:13px; }
.case-title,.case-review,.case-form,.timeline li { display:flex; align-items:center; flex-wrap:wrap; gap:8px; }
.case-title { margin-bottom:10px; }
.open-services { margin-left:auto; color:var(--text); }
.case-title span,.case-review span,.last-probe { color:var(--text); }
.case-title span { color:var(--accent); }
.case-form :is(input,select,button),.case-review button { background:var(--raised); color:var(--text); border:1px solid var(--line-strong); padding:6px 9px; min-height:34px; border-radius:5px; font:inherit; }
.unsaved input { width:100%; }
.case-form input { flex:1 1 228px; min-width:0; }
.case-form :is(input,select):focus-visible { outline:2px solid var(--accent); }
.case-work button:hover:not(:disabled) { background:var(--accent-soft); }
.case-review { margin-top:10px; }
.case-review .primary { color:var(--accent); }
.case-review span { flex:1 1 195px; }
.case-note,.timeline time { color:color-mix(in srgb,var(--muted) 66%,var(--text)); font-size:12px; line-height:1.65; margin:6px 0; }
.saved,.recovered strong { color:var(--success); }
[role=alert],.alert strong { color:var(--danger); }
.timeline { margin-top:12px; }
.timeline summary { cursor:pointer; padding:7px 0; }
.timeline summary svg { margin:0 7px -2px 0; }
.timeline ol { padding:0; margin:5px 0; }
.timeline li { align-items:baseline; padding:6px 0; gap:4px 12px; border-bottom:1px solid var(--line); }
.timeline time { margin:0; }
.timeline li span { flex:1 1 180px; overflow-wrap:anywhere; white-space:pre-wrap; }
.timeline li strong { min-width:70px; font-weight:550; }
.action strong { color:var(--accent); }
</style>
