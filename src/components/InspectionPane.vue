<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Activity, RefreshCw, Square, RotateCw, Sparkles, ChevronRight, CircleAlert, CircleHelp, Check, Clock3, Terminal, AlarmClock } from 'lucide-vue-next'
import { healthLabels, visibleHealth, attention, retryable } from '../../electron/health.mjs'
import { summarizeResources } from '../../electron/resource-alerts.mjs'
import DiagnosticReview from './DiagnosticReview.vue'
import ResourceReadings from './ResourceReadings.vue'

const props = defineProps({ servers: Array, groups: Array, scope: Object, active: Boolean, thresholds: Map })
const emit = defineEmits(['open', 'overview', 'watch'])
const group = ref('*'), rows = ref(new Map()), filter = ref('all'), query = ref('')
const message = ref(''), running = ref(''), checked = ref(new Set()), now = ref(Math.floor(Date.now() / 1000))
const draft = ref(null), preparing = ref(false), inspected = ref(false), invalid = ref(false)
const api = window.servers
const members = computed(() => props.servers.filter(s => group.value === '*' || (s.groupId || '') === group.value))
const identity = computed(() => JSON.stringify(members.value.map(s => [s.id, s.connectionVersion, s.authorizationId || '']).sort()))
const priority = ['fault','stale','timeout','failed','clock','incompatible','unknown','empty','capacity','unconfigured','expired','cancelled','absent','running','pending','ok']
const all = computed(() => members.value.map(server => {
  const saved = rows.value.get(server.id)
  const health = saved?.connectionVersion === server.connectionVersion && (saved.authorizationId || '') === (server.authorizationId || '') ? visibleHealth(saved, now.value) : { state: 'pending' }
  const limits = props.thresholds?.get(server.connectionVersion)
  const { exceeded, incomplete, label } = summarizeResources(health, ['ok','fault'].includes(health.state) ? limits : null)
  const rank = priority.indexOf(exceeded ? 'fault' : incomplete && health.state === 'ok' ? 'unknown' : health.state)
  return { ...health, id: server.id, server, limits, exceeded, incomplete, label, rank }
}).sort((a,b) => a.rank - b.rank || a.server.name.localeCompare(b.server.name, 'zh-CN')))
const trouble = row => attention.includes(row.state) || row.exceeded
const unknown = row => !trouble(row) && (row.incomplete || !['ok','absent','pending','running'].includes(row.state))
const normal = row => row.state === 'ok' && !row.exceeded && !row.incomplete
const filters = computed(() => [
  ['all', '全部', all.value.length], ['issue', '需关注', all.value.filter(trouble).length],
  ['unknown', '待核对', all.value.filter(unknown).length], ['absent', '未安装', all.value.filter(r => r.state === 'absent').length],
  ['ok', '正常', all.value.filter(normal).length]
])
const visible = computed(() => all.value.filter(row => {
  const match = filter.value === 'all' || (filter.value === 'ok' && normal(row)) ||
    (filter.value === 'absent' && row.state === 'absent') || (filter.value === 'issue' && trouble(row)) ||
    (filter.value === 'unknown' && unknown(row))
  return match && (row.server.name + ' ' + row.server.host).toLowerCase().includes(query.value.trim().toLowerCase())
}))
const failures = computed(() => all.value.filter(row => retryable.includes(row.state)))
const complete = computed(() => all.value.filter(row => !['pending','running','cancelled'].includes(row.state)).length)
const eligible = row => !['pending', 'running', 'cancelled', 'expired'].includes(row.state) && row.requestId && row.checkedAt <= now.value + 5
const candidates = computed(() => visible.value.filter(r => eligible(r) && (!checked.value.size || checked.value.has(r.id))))
const canAnalyze = computed(() => !invalid.value && !preparing.value && !running.value && candidates.value.length > 0 && candidates.value.length <= 100)
const date = seconds => seconds ? new Date(seconds * 1000).toLocaleString('zh-CN', { hour12:false }) : '—'
const clean = e => String(e?.message || e).replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '')
let disposed = false, generation = 0
const timer = setInterval(() => { now.value = Math.floor(Date.now() / 1000) }, 2000)
function accept(row) {
  if (!running.value || row.requestId !== running.value || disposed) return
  const member = members.value.find(s => s.id === row.id)
  if (member && member.connectionVersion === row.connectionVersion && (member.authorizationId || '') === (row.authorizationId || '')) rows.value.set(row.id, row)
}
const unsubscribe = api.onEvent(event => {
  if (event.method === 'inspection/row') accept(event.params)
  if (event.method === 'inspection/invalidated' && inspected.value) {
    reset()
    invalid.value = true
    message.value = '电脑已休眠，请重新检查采集状态。'
  }
})
function cancel(reason = '已取消，已完成的结果仍可查看') {
  const requestId = running.value
  if (!requestId) return
  running.value = ''
  for (const [id, row] of rows.value) {
    if (row.requestId === requestId && ['running', 'pending'].includes(row.state)) rows.value.set(id, { ...row, state: 'cancelled' })
  }
  message.value = reason
  void api.cancelInspection(requestId).catch(e => { if (!disposed) message.value = clean(e) })
}
function reset() {
  generation++
  cancel()
  rows.value = new Map()
  checked.value = new Set()
  draft.value = null
  inspected.value = preparing.value = invalid.value = false
  filter.value = 'all'
  query.value = message.value = ''
}
function changeGroup(value) {
  reset()
  group.value = value
}
function invalidate() {
  reset()
  invalid.value = true
  message.value = '分组成员或连接已变化，请重新检查。'
}
async function start(retry) {
  if (running.value || !members.value.length || disposed) return
  const ids = retry ? retry.map(row => row.id) : members.value.map(s => s.id)
  if (!ids.length) return
  if (!retry) { rows.value.clear(); filter.value = 'all'; query.value = '' }
  checked.value.clear()
  const requestId = crypto.randomUUID()
  const membersAtStart = members.value.map(({ id, connectionVersion, authorizationId }) => ({ id, connectionVersion, authorizationId:authorizationId || '' }))
  running.value = requestId
  invalid.value = false
  inspected.value = true
  message.value = ''
  const selected = new Set(ids)
  for (const member of membersAtStart) if (selected.has(member.id)) rows.value.set(member.id, { ...member, requestId, state: 'pending' })
  try {
    const result = await api.inspectGroup({ requestId, groupId: group.value === '*' ? null : group.value, members: membersAtStart, ids })
    if (disposed || running.value !== requestId) return
    if (result.cancelled) {
      if (result.reason?.includes('变化')) invalidate()
      else cancel(result.reason)
      return
    }
    for (const row of result.rows) accept(row)
    now.value = Math.floor(Date.now() / 1000)
    message.value = (retry ? '已重试 ' : '本轮已检查 ') + ids.length + ' 台 · ' + date(now.value)
  } catch (e) {
    if (running.value === requestId) cancel(clean(e))
  } finally { if (running.value === requestId) running.value = '' }
}
async function analyze() {
  if (!canAnalyze.value) return
  const attempt = ++generation
  preparing.value = true
  try {
    const data = await api.groupEvidence(candidates.value.map(({ id, requestId }) => ({ id, requestId })))
    if (attempt === generation && !disposed && props.active) draft.value = data
  } catch (e) { if (attempt === generation) message.value = clean(e) }
  finally { if (attempt === generation) preparing.value = false }
}
function open(row, kind) {
  const server = members.value.find(s => s.id === row.id)
  if (!server || (row.connectionVersion && row.connectionVersion !== server.connectionVersion)) return invalidate()
  if (kind === 'overview') emit('overview', server)
  else emit('open', kind, server)
}
watch(identity, () => { if (inspected.value) invalidate() }, { flush: 'sync' })
watch(() => props.scope, scope => {
  changeGroup(scope.groupId ?? '*')
  if (scope.start) void start()
}, { immediate: true })
watch(() => props.active, active => { if (!active) cancel('已离开巡检，未完成项可单独重试') })
watch([query,filter], () => checked.value.clear())
onBeforeUnmount(() => { disposed = true; cancel(); unsubscribe(); clearInterval(timer) })
</script>
<template>
  <section class="tool-pane inspection" aria-label="多服务器巡检">
    <div class="tool-toolbar top">
      <Activity :size="16"/><h3>分组巡检</h3>
      <select aria-label="巡检分组" :value="group" @change="changeGroup($event.target.value)">
        <option value="*">全部服务器</option>
        <option v-for="item in groups" :key="item.id" :value="item.id">{{ item.name }}</option>
        <option value="">未分组</option>
      </select>
      <span class="progress" role="status">{{ running ? '检查中 ' + complete + ' / ' + all.length : all.length + ' 台' }}</span>
      <button v-if="running" @click="cancel()"><Square :size="13"/>取消巡检</button>
      <button v-else class="primary" :disabled="!all.length || preparing" @click="start()"><RefreshCw :size="13"/>{{ inspected ? '重新巡检' : '开始巡检' }}</button>
      <button :disabled="!!running || !failures.length || preparing" @click="start(failures)"><RotateCw :size="13"/>重试失败项</button>
      <button :disabled="!!running" @click="emit('watch', group)"><AlarmClock :size="14"/>定时巡检</button>
    </div>
    <progress v-if="running" :value="complete" :max="all.length" aria-label="巡检进度"/>
    <div class="inspector">
      <div class="facets" role="group" aria-label="筛选巡检状态">
        <button v-for="[key,label,count] in filters" :key="key" :aria-pressed="filter === key" :data-key="key" @click="filter = key">
          {{ label }} <b>{{ count }}</b>
        </button>
        <input v-model="query" type="search" aria-label="筛选巡检服务器" placeholder="搜索名称或地址"/>
      </div>
      <div :class="['report', { warn: invalid }]" role="status">
        {{ message || (running ? '正在读取采集器状态，最多同时检查 3 台。' : '手动检查采集状态，不读取日志，不安装服务。') }}
      </div>
      <div v-if="!all.length" class="empty"><h3>此分组暂无服务器</h3><p>选择其他分组，或先在左侧添加服务器。</p></div>
      <div v-else-if="!visible.length" class="empty"><h3>没有符合条件的服务器</h3><button @click="filter = 'all'; query = ''">清除筛选</button></div>
      <ul v-else class="results" aria-label="巡检结果">
        <li v-for="row in visible" :key="row.id" :data-state="row.state" :class="{chosen:checked.has(row.id)}">
          <label class="pick" :title="eligible(row) ? '加入诊断范围' : '先完成本轮检查'">
            <input v-model="checked" type="checkbox" :value="row.id" :aria-label="'选择 ' + row.server.name" :disabled="!!running || !eligible(row)"/>
          </label>
          <div class="machine"><strong>{{ row.server.name }}</strong><code>{{ row.server.host }}:{{ row.server.port }}</code></div>
          <div class="health">
            <span :class="['flag', {fault:row.state==='fault',warn:trouble(row) || unknown(row)}]">
              <CircleAlert v-if="trouble(row)" :size="14"/>
              <Check v-else-if="normal(row)" :size="14"/>
              <Clock3 v-else-if="['pending','running','expired'].includes(row.state)" :size="14"/>
              <CircleHelp v-else :size="14"/>
              {{ row.label && row.state === 'ok' ? row.label : healthLabels[row.state] }}
            </span>
            <p v-if="row.change" class="change" :title="'上次检查 ' + date(row.previousAt)">{{ row.change }}</p>
            <p v-if="row.reason && row.state !== 'ok'">{{ row.reason }}</p>
            <p v-else-if="row.version">v{{ row.version }} · 每 {{ row.interval }} 秒</p>
          </div>
          <div class="stamp" :title="row.checkedAt ? '检查于 ' + date(row.checkedAt) : ''">末次成功采样<time>{{ date(row.lastSample) }}</time></div>
          <div class="actions">
            <button v-if="retryable.includes(row.state)" :aria-label="'重试 ' + row.server.name" title="重试此服务器" :disabled="!!running || preparing" @click="start([row])"><RotateCw :size="14"/></button>
            <button v-else-if="row.checkedAt && row.server.configStatus === 'configured' && row.state !== 'running'" :aria-label="'重新检查 ' + row.server.name" title="重新检查此服务器" :disabled="!!running || preparing" @click="start([row])"><RefreshCw :size="14"/></button>
            <button v-if="row.server.configStatus === 'configured'" :aria-label="'打开 SSH ' + row.server.name" title="打开 SSH" @click="open(row,'ssh')"><Terminal :size="14"/></button>
            <button v-if="row.server.configStatus !== 'configured'" @click="open(row,'overview')">补全配置</button>
            <button v-else :aria-label="(row.state === 'absent' ? '安装说明 ' : '查看监控 ') + row.server.name" @click="open(row,'bandwidth')">
              {{ row.state === 'absent' ? '安装说明' : '监控' }}<ChevronRight :size="13"/>
            </button>
          </div>
          <ResourceReadings v-if="row.readings && ['ok','fault'].includes(row.state)" :readings="row.readings" :thresholds="row.limits"/>
        </li>
      </ul>
    </div>
    <footer>
      <span>{{ candidates.length > 100 ? '请勾选最多 100 台' : '仅分析有效检查结果 · 查询失败不能判定主机离线' }}</span>
      <button :disabled="!canAnalyze" @click="analyze"><Sparkles :size="14"/>{{ preparing ? '准备摘要…' : 'AI 只读诊断 · ' + candidates.length + ' 台' }}</button>
    </footer>
    <DiagnosticReview v-if="draft" :draft="draft" @close="draft = null"/>
  </section>
</template>
<style scoped>
.inspection { container-type:inline-size; background:var(--surface); font-variant-numeric:tabular-nums; }
.inspection button { font-size:12px; min-height:28px; padding:5px 9px; gap:6px; }
.top { min-height:auto; padding:12px 14px; }
.top>svg { color:var(--accent); }
.top select { padding:5px 9px; font-size:12px; max-width:180px; min-height:28px; }
.progress { color:var(--muted); margin-right:auto; }
progress { display:block; height:3px; flex-shrink:0; appearance:none; width:100%; border:0; }
progress::-webkit-progress-bar { background:var(--line); }
progress::-webkit-progress-value { background:var(--accent); }
.inspector { flex:1; min-height:0; overflow:auto; }
.facets, footer { display:flex; align-items:center; flex-wrap:wrap; gap:6px; padding:12px 14px; }
.facets button { border-color:transparent; background:none; color:var(--muted); }
.facets button[aria-pressed=true] { color:var(--accent); background:var(--accent-soft); }
.facets button[data-key=issue] b { color:var(--warning); }
.facets input { margin-left:auto; flex:1 1 135px; max-width:220px; padding:6px 9px; font-size:12px; }
.report, .empty, footer { color:var(--muted); font-size:12px; line-height:1.6; }
.report { padding:0 16px 10px; border-bottom:1px solid var(--line); overflow-wrap:anywhere; }
.empty { text-align:center; padding:64px 18px; }
.empty h3 { color:var(--text); margin-bottom:10px; }
.results { list-style:none; padding:0; margin:0; }
.results li { display:grid; grid-template-columns:26px minmax(100px,1fr) minmax(130px,1.3fr) minmax(104px,0.9fr) auto; gap:12px; align-items:center; padding:13px 14px 13px 8px; border-bottom:1px solid var(--line); }
.results li:hover { background:var(--raised); }
.results li.chosen { background:var(--accent-soft); }
.results .resource-readings { grid-column:2/-1; }
.machine,.health,.stamp { overflow-wrap:anywhere; min-width:0; line-height:1.5; }
.machine strong { font-weight:550; }
.machine code,.health p,.stamp { display:block; color:var(--muted); font-size:12px; }
.health p.change { color:var(--text); }
.stamp time { display:block; color:var(--text); }
.flag { display:flex; align-items:center; gap:6px; font-size:13px; font-weight:500; }
.warn { color:var(--warning); }
.flag.fault { color:var(--danger); }
.actions,.pick { display:flex; align-items:center; justify-content:center; gap:2px; }
.pick { cursor:pointer; min-height:30px; }
.pick input { accent-color:var(--accent); width:14px; height:14px; }
.actions button { min-width:28px; padding:5px; background:transparent; border-color:transparent; }
.actions button:hover { color:var(--accent); background:var(--accent-soft); }
footer { flex-shrink:0; border-top:1px solid var(--line); background:var(--raised); padding:9px 14px; }
footer span { flex:1 1 200px; }
footer button { color:var(--accent); }
@container (max-width:690px) {
  .results li { grid-template-columns:24px minmax(100px,1fr) minmax(120px,1.2fr) auto; gap:6px 10px; }
  .stamp { grid-column:2/4; grid-row:2; }
  .stamp time { display:inline; margin-left:8px; }
  .actions { grid-column:4;grid-row:1/3;flex-wrap:wrap;max-width:96px; }
}
@container (max-width:445px) {
  .results li { grid-template-columns:24px minmax(0,1fr) auto; }
  .health { grid-column:2/4; }
  .stamp { grid-row:3; }
  .actions { grid-column:3; grid-row:1; }
  .facets input { max-width:none; }
  .top, footer { padding:8px; }
}
</style>
