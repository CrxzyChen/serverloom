<script setup>
import { computed, nextTick, ref, watch, onBeforeUnmount } from 'vue'
import { AlarmClock, Bell, BellOff, CheckCheck, ChevronRight, CircleAlert, CircleCheck, CircleHelp, Pause, Pencil, Play, Plus, RefreshCw, SlidersHorizontal, Trash2 } from 'lucide-vue-next'
import { healthLabels } from '../../electron/health.mjs'
import { threshold, watchRules, watchHints, backgroundHealth, notificationLabels } from '../../electron/inspection-alerts.mjs'
import WatchSilence from './WatchSilence.vue'
import { workflow, stages, incidentKey } from '../../electron/operations.mjs'
import WatchEvent from './WatchEvent.vue'
import WatchEditor from './WatchEditor.vue'
import ResourceReadings from './ResourceReadings.vue'
import { formatReading, resourceKeys, resources, summarizeResources } from '../../electron/resource-alerts.mjs'

const props = defineProps({ snapshot: Object, servers: Array, groups: Array, scope: Object })
const emit = defineEmits(['open'])
const api = window.servers
const detailSeq=ref(null), quiet=ref(null)
const batch = ref(null), testResult = ref(''), pendingDetail = ref(false)
const history = ref(false), filter = ref('all'), query = ref(''), message = ref(''), busy = ref(false)
const editing = ref(null), removing = ref(null), confirm = ref(null), scroll = ref(null)
const inventory = computed(() => new Map(props.servers.map(server => [server.id, server])))
const plans = computed(() => new Map(props.snapshot.plans.map(p => [p.id, p])))
const targets = computed(() => props.snapshot.plans.flatMap(p => p.targets))
const isRunning = plan => props.snapshot.running.includes(plan.id)
const localTime=ref(Date.now()/1000)
const clock=setInterval(()=>localTime.value=Date.now()/1000,15000)
onBeforeUnmount(()=>clearInterval(clock))
const silenceCount=plan=>(plan.silences||[]).filter(w=>w.end>localTime.value).length
const date = seconds => seconds ? new Date(seconds * 1000).toLocaleString('zh-CN', {
  month:'2-digit', day:'2-digit', hour:'2-digit', minute:'2-digit', second:'2-digit', hour12:false
}) : '—'
function period(minutes) { return minutes >= 60 ? minutes / 60 + ' 小时' : minutes + ' 分钟' }
function select(historyTab) {
  batch.value = null
  pendingDetail.value = false
  detailSeq.value = null
  testResult.value = ''
  history.value = historyTab
  filter.value = 'all'
  query.value = message.value = ''
  if (scroll.value) scroll.value.scrollTop = 0
}
function includes(...fields) { return fields.join(' ').toLowerCase().includes(query.value.toLowerCase().trim()) }
function targetRow(t, plan) {
  const server = inventory.value.get(t.id)
  const invalid = t.invalid || !server || server.connectionVersion !== t.connectionVersion
  const state = t.last?.state || 'pending'
  const open = [], pending = []
  for (const [key, rule] of Object.entries(t.rules)) {
    const label = watchRules[key]
    if (rule.since) open.push({ key, label, at: rule.since, ack:rule.acknowledgedAt, seq:rule.openSeq, progress: rule.count, source: rule.source, missingSource: rule.missingSource })
    else if (rule.count) pending.push(label + ' ' + rule.count + '/' + threshold(key))
  }
  const { missing, incomplete, exceeded, label } = summarizeResources(t.last, plan.thresholds)
  const metricIssue = exceeded || resourceKeys.some(key => t.rules[key]?.since || t.rules[key]?.count)
  const review = invalid || pending.length || (state === 'ok' && (incomplete || exceeded)) || (state !== 'ok' && state !== 'pending')
  const status = state === 'ok' && label ? label : state === 'ok' && metricIssue ? '等待恢复' : healthLabels[state]
  const priority = invalid ? 1 : open.length ? 0 : review ? 2 : 3
  return { ...t, server, invalid, state, status, open, pending, review, priority, metricIssue, missing, incomplete }
}
const sections = computed(() => props.snapshot.plans.map(plan => {
  const rows = plan.targets.map(t => targetRow(t, plan))
  const visible = rows.filter(row => {
    if (filter.value === 'open' && (!row.open.length || row.invalid)) return false
    if (filter.value === 'review' && !row.review) return false
    if (filter.value === 'resource' && (!row.metricIssue || row.invalid)) return false
    return includes(row.server?.name, row.server?.host, plan.name)
  }).sort((a, b) => a.priority - b.priority)
  return { plan, rows: visible, canRun: rows.some(row => !row.invalid), health: backgroundHealth(plan, Math.max(props.snapshot.observedAt || 0, localTime.value)) }
}).filter(section => section.rows.length).sort((a, b) => a.rows[0].priority - b.rows[0].priority))
const processing = e => stages[workflow(props.snapshot,incidentKey(e)).stage]
const openBySeq = computed(() => new Map(props.snapshot.events.filter(e=>e.kind==='alert' && !e.recoveredAt).map(e => [e.seq,e])))
const annotated = computed(() => props.snapshot.events.map(event => {
  const server = inventory.value.get(event.serverId)
  const same = server && server.connectionVersion === event.connectionVersion && (event.authorizationId??'')===(server.authorizationId??'')
  const plan = plans.value.get(event.planId)
  const invalid = plan?.targets.some(t => t.id === event.serverId && t.invalid)
  const name = same ? server.name : '原连接已变更'
  const canSilence=same&&!invalid&&plan?.targets.some(t=>t.id===event.serverId)&&(!resourceKeys.includes(event.rule)||!!plan?.thresholds?.[event.rule])
  return { ...event, canSilence, server: same && !invalid ? server : null, name, planName: plan?.name || '已移除的计划', unread: event.seq > props.snapshot.readThrough }
}))
const batchRows = computed(() => batch.value ? annotated.value.filter(e => e.batch === batch.value.batch) : annotated.value)
const incident=computed(()=>batchRows.value.find(e=>e.seq===detailSeq.value))
watch(() => props.scope, value => {
  select(!!value?.history)
  if (value?.history && value.notification?.batch) {
    batch.value = value.notification
    pendingDetail.value = value.notification.count === 1
  }
}, { immediate: true })
watch([batchRows, pendingDetail], ([rows, pending]) => {
  if (!pending || rows.length !== 1 || !batch.value) return
  pendingDetail.value = false
  detailSeq.value = rows[0].seq
}, { immediate: true })
function testNotification() {
  testResult.value = ''
  void action(async () => { testResult.value = await api.testWatchNotification() })
}
function silenceEvent() {
  const {planId,rule,serverId}=incident.value
  detailSeq.value=null
  quiet.value={planId,rule,serverId}
}
function monitorEvent(e) {
  detailSeq.value=null
  if(e.server)openTarget(e.server,'bandwidth',{seq:e.seq,at:e.at,rule:e.rule,source:e.source,intervalMinutes:e.intervalMinutes})
}
const events = computed(() => batchRows.value.filter(e => (filter.value === 'all' || (filter.value==='unack' && e.kind==='alert' && !e.acknowledgedAt && !e.recoveredAt) || (filter.value==='quiet' && e.silenced) || filter.value === e.kind || (filter.value === 'unread' && e.unread)) &&
  includes(e.name, e.server?.host, e.planName, watchRules[e.rule], e.source)))
const notice = computed(() => {
  const s = props.snapshot
  if (s.error) return s.error
  if (s.held) return '系统休眠或等待更新，巡检暂时停止。'
  if (s.paused) return '任务和巡检调度已暂停。'
  if (s.offline) return '本机网络未连接，联网后将重新检查。'
  if (s.stats.invalid) return s.stats.invalid + ' 台服务器的连接已变更，请编辑计划并重新勾选。'
  if (s.plans.some(p => p.desktop) && (!s.supported || s.notificationFailed)) return '桌面通知不可用，请查看应用内告警记录并检查系统通知设置。'
  return ''
})
function beginEdit(plan, showLimits = false) {
  editing.value = { plan, groupId: props.scope?.groupId, showLimits }
}
async function saved(id) {
  editing.value = null
  select(false)
  await nextTick()
  document.getElementById('watch-' + id)?.scrollIntoView({ block: 'nearest' })
}
const reference = p => ({ id: p.id, revision: p.revision })
const clean = e => e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '')
async function action(fn) {
  if (busy.value) return
  busy.value = true
  message.value = ''
  try { await fn() }
  catch (e) { message.value = clean(e) }
  finally { busy.value = false }
}
async function check(plan) {
  message.value = ''
  try { await api.runWatch(reference(plan)) }
  catch (e) { message.value = clean(e) }
}
function askRemove(plan) {
  removing.value = plan
  confirm.value.showModal()
}
function remove() {
  const plan = removing.value
  confirm.value.close()
  void action(() => api.removeWatch(reference(plan)))
}
function openTarget(server, kind = 'bandwidth', focus) {
  const current = inventory.value.get(server?.id)
  if (!current || server.connectionVersion !== current.connectionVersion) { message.value = '连接已变化，请重新核对服务器。'; return }
  emit('open', kind, current, focus)
}
</script>
<template>
  <section class="tool-pane watch-pane" aria-label="定时巡检工作台">
    <div class="tool-toolbar top">
      <AlarmClock :size="16"/><h3>定时巡检</h3>
      <span>{{ snapshot.plans.length }} 个计划 · {{ targets.length }} 台</span>
      <button class="primary" @click="beginEdit()"><Plus :size="14"/>新建计划</button>
    </div>
    <div ref="scroll" class="watch-content">
      <div class="switcher">
        <div role="group" aria-label="巡检视图">
          <button :aria-pressed="!history" @click="select(false)">巡检计划</button>
          <button :aria-pressed="history" @click="select(true)">告警记录<b v-if="snapshot.stats.unread">{{ snapshot.stats.unread }} 未读</b></button>
        </div>
        <span v-if="!history && snapshot.stats.open" class="open-total">{{ snapshot.stats.open }} 项未恢复</span>
        <button v-if="!history && snapshot.supported" :disabled="busy" @click="testNotification"><Bell :size="14"/>测试通知</button>
        <button v-if="history && snapshot.stats.unread" :disabled="busy" @click="action(() => api.readWatchEvents(snapshot.sequence))">
          <CheckCheck :size="14"/>全部标为已读
        </button>
      </div>
      <div v-if="batch" class="banner batch" role="status">
        <span>本次通知 · {{batchRows.length}} / {{batch.count}} 条{{batchRows.length < batch.count ? ' · 部分记录已过期或不在当前台账中' : ''}}</span>
        <button @click="select(true)">查看全部记录</button>
      </div>
      <p v-if="testResult" class="banner batch" role="status">{{ testResult }}</p>
      <div class="banner" role="status" v-if="notice">
        <span>{{ notice }}</span>
        <button v-if="snapshot.paused && !snapshot.held" :disabled="busy" @click="action(() => api.pauseScheduler(false))">恢复任务和巡检调度</button>
      </div>
      <p class="banner error" v-if="message" role="alert">{{ message }}</p>
      <div class="filters" v-if="history ? snapshot.events.length : targets.length">
        <select v-model="filter" aria-label="筛选巡检记录">
          <option value="all">{{ history ? '全部记录' : '全部服务器' }}</option>
          <template v-if="history">
            <option value="unread">未读</option><option value="unack">未确认且未恢复</option><option value="quiet">静默期间</option><option value="alert">异常告警</option><option value="recovery">恢复通知</option>
          </template>
          <template v-else><option value="open">未恢复</option><option value="resource">资源异常</option><option value="review">待核对</option></template>
        </select>
        <input v-model="query" type="search" aria-label="搜索巡检计划或服务器" placeholder="搜索计划、名称或地址"/>
      </div>
      <template v-if="!history">
        <div v-if="!snapshot.plans.length" class="empty">
          <AlarmClock :size="24"/>
          <h3>尚未设置定时巡检</h3>
          <p>新建计划，选择服务器和巡检间隔。留在托盘时会继续只读检查，无需登录 Codex。</p>
          <p>采集异常持续两次才告警，连续两次新采样正常后通知恢复。</p>
        </div>
        <article v-for="{ plan, rows, canRun, health } in sections" :key="plan.id" :id="'watch-' + plan.id" class="plan">
          <div class="plan-head">
            <div class="plan-title">
              <strong>{{ plan.name }}</strong>
              <span>{{ plan.targets.length }} 台 · 每 {{ period(plan.intervalMinutes) }}</span>
              <span v-if="!plan.enabled" class="warn">已暂停</span>
              <span v-else-if="!canRun" class="warn">待确认</span>
              <span v-else-if="isRunning(plan)" class="accent" role="status">检查中 {{ snapshot.progress[plan.id] }} / {{ plan.targets.filter(t => !t.invalid).length }}</span>
              <span class="delivery"><Bell v-if="plan.desktop" :size="13"/><BellOff v-else :size="13"/>{{ plan.desktop ? '桌面通知' : '仅应用内' }}</span>
            </div>
            <div class="actions">
              <button :disabled="!canRun || !plan.enabled || snapshot.paused || snapshot.held || !!snapshot.running.length || busy" @click="check(plan)">
                <RefreshCw :size="13"/>立即检查
              </button>
              <button :disabled="busy" @click="action(() => api.enableWatch({ ...reference(plan), enabled: !plan.enabled }))">
                <Pause v-if="plan.enabled" :size="13"/><Play v-else :size="13"/>{{ plan.enabled ? '暂停' : '启用' }}
              </button>
              <button :disabled="busy" :aria-label="'静默与维护 '+plan.name" @click="quiet={planId:plan.id}"><BellOff :size="13"/>静默与维护{{silenceCount(plan)?' · '+silenceCount(plan):''}}</button>
              <button :disabled="busy" @click="beginEdit(plan)"><Pencil :size="13"/>编辑</button>
              <button class="icon" :aria-label="'移除计划 ' + plan.name" title="移除巡检计划" :disabled="busy" @click="askRemove(plan)"><Trash2 :size="14"/></button>
            </div>
            <div class="timing">
              <span>上次自动检查 {{ date(plan.lastScheduledAt) }}</span>
              <span v-if="plan.lastManualAt">手动检查 {{ date(plan.lastManualAt) }}</span>
              <span v-if="!plan.lastScheduledAt && !plan.lastManualAt && plan.lastAt">升级前检查 {{ date(plan.lastAt) }}</span>
              <span v-if="plan.enabled && canRun && !snapshot.paused && !snapshot.held && health === 'late'" class="warn">自动检查已延迟超过两个周期</span>
              <span v-else-if="health === 'clock'" class="warn">请核对本机时间</span>
              <span v-if="plan.scheduledFailures" class="warn">上轮自动检查有 {{plan.scheduledFailures}} 台未取得有效状态</span>
              <span v-if="plan.enabled && canRun && !snapshot.paused && !snapshot.held && !snapshot.offline && !isRunning(plan)">下次检查 {{ date(plan.nextAt) }}</span>
              <button class="limits" :aria-label="'设置资源阈值 ' + plan.name" :disabled="busy" @click="beginEdit(plan,true)">
                <SlidersHorizontal :size="13"/>资源阈值 · {{ Object.keys(plan.thresholds || {}).length }}/5
              </button>
            </div>
          </div>
          <ul aria-label="计划内服务器">
            <li v-for="row in rows" :key="row.id" :data-state="row.invalid ? 'invalid' : row.state" class="target">
              <div class="machine">
                <strong>{{ row.server?.name || '服务器已移除' }}</strong>
                <code v-if="!row.invalid">{{ row.server.host }}:{{ row.server.port }}</code>
                <span v-else>旧连接已停用</span>
              </div>
              <div class="result">
                <span :class="['state', {warn:row.review || row.metricIssue, error:!row.invalid && row.state === 'fault'}]">
                  <CircleHelp v-if="row.invalid" :size="14"/>
                  <CircleCheck v-else-if="row.state==='ok' && !row.review && !row.metricIssue" :size="14"/>
                  <CircleAlert v-else-if="row.state!=='pending'" :size="14"/>
                  {{ row.invalid ? '待确认连接' : row.status }}
                </span>
                <span v-if="row.last && !row.invalid">检查于 {{ date(row.last.checkedAt) }}</span>
                <span v-if="row.lastGoodSample && !row.invalid">最近正常采样 {{date(row.lastGoodSample)}}</span>
              </div>
              <div class="issues" v-if="!row.invalid">
                <div v-for="alert in row.open" :key="alert.key" class="issue">
                  <strong :class="alert.progress ? 'warn' : 'error'">{{ alert.label }} · {{ alert.progress ? '恢复确认 1/2' : '未恢复' }}</strong>
                  <span v-if="alert.missingSource" class="warn">等待 {{ alert.source }} 的有效采样</span>
                  <span v-if="plan.thresholds?.[alert.key]">
                    告警 ≥ {{ formatReading(alert.key, plan.thresholds[alert.key].high) }} · 恢复 ≤ {{ formatReading(alert.key, plan.thresholds[alert.key].clear) }}
                  </span>
                  <span>告警于 {{ date(alert.at) }}{{alert.ack?' · 已确认':''}}</span>
                  <button v-if="openBySeq.has(alert.seq)" class="confirm-alert" :aria-label="'处理 '+row.server.name+' '+alert.label" @click="detailSeq=alert.seq">
                    {{ processing(openBySeq.get(alert.seq)) }}<ChevronRight :size="13"/>
                  </button>
                  <button v-if="!alert.ack" class="confirm-alert" :aria-label="'确认 '+row.server.name+' '+alert.label" :disabled="busy"
                    @click="action(()=>api.acknowledgeWatch({...reference(plan),serverId:row.id,rule:alert.key,since:alert.at,openSeq:alert.seq}))">
                    <CheckCheck :size="13"/>确认告警
                  </button>
                </div>
                <span v-if="row.pending.length" class="warn">{{ row.pending.join('、') }}</span>
                <span v-if="row.last?.lowDisk" class="warn">采集器磁盘空间不足</span>
                <span v-else-if="row.last?.hint">{{ watchHints[row.last.hint] }}</span>
                <span v-else-if="['failed','timeout'].includes(row.state)">采集状态未知</span>
                <span v-else-if="row.state === 'capacity'">请关闭闲置的 SSH 或文件标签</span>
                <span v-else-if="row.state === 'absent'">请在监控页查看安装说明</span>
                <span v-else-if="row.last?.upgrade">请在监控设置中升级</span>
                <span v-else-if="row.state === 'ok' && row.missing.length">{{ row.missing.map(key => resources[key].label).join('、') }}暂无有效采样</span>
                <span v-else-if="row.state === 'ok' && row.incomplete">部分设备暂无读数</span>
                <span v-else-if="!row.open.length && !row.pending.length && row.state === 'ok'">无告警</span>
                <span v-else-if="row.state === 'ok' && row.open.some(a => !a.progress && !resourceKeys.includes(a.key))">等待原模块的新采样</span>
              </div>
              <div v-else class="issues">请核对新连接并重新勾选</div>
              <button v-if="row.invalid" :disabled="busy" @click="beginEdit(plan)">核对连接</button>
              <button v-else-if="['failed', 'timeout'].includes(row.state)" :aria-label="'查看概览 ' + row.server.name" title="到概览中查看分项诊断" @click="openTarget(row.server, 'overview')">概览<ChevronRight :size="13"/></button>
              <button v-else :aria-label="'查看监控 ' + row.server.name" @click="openTarget(row.server)">监控<ChevronRight :size="13"/></button>
              <ResourceReadings v-if="!row.invalid && Object.keys(row.last?.readings || {}).length" :readings="row.last.readings" :thresholds="plan.thresholds" configured-only/>
            </li>
          </ul>
        </article>
      </template>
      <template v-else>
        <div v-if="!snapshot.events.length" class="empty"><Bell :size="24"/><h3>暂无告警记录</h3>
          <p>发生新告警或确认恢复后，记录会出现在这里。关闭桌面通知仍会保留记录。</p>
        </div>
        <ul v-else class="events" aria-label="异常与恢复记录">
          <li v-for="event in events" :key="event.seq" :data-kind="event.kind" :class="{unread:event.unread}">
            <div class="result">
              <strong :class="['state', event.kind === 'alert' ? 'error' : 'recovered']">
                <CircleAlert v-if="event.kind === 'alert'" :size="14"/><CircleCheck v-else :size="14"/>
                {{ event.kind === 'alert' ? '异常告警' : '已恢复' }}<small v-if="event.unread">未读</small>
              </strong>
              <time>{{ date(event.at) }}</time>
              <span v-if="event.delivery && !event.silenced" :class="{warn:['failed','unsupported'].includes(event.delivery)}">{{notificationLabels[event.delivery]}}</span>
              <span v-if="event.acknowledgedAt">已确认</span>
              <span v-if="event.kind==='alert' && !event.recoveredAt && processing(event)!=='待处理'">{{processing(event)}}</span>
              <span v-if="event.silenced" class="warn">{{event.silenced==='maintenance'?'维护窗口':'限时静默'}}</span>
              <span v-if="event.kind==='alert' && event.recoveredAt">后续已恢复</span>
            </div>
            <div class="machine"><strong>{{ event.name }}</strong><span>{{ event.planName }}</span></div>
            <div class="issues"><strong>{{ watchRules[event.rule] }}{{ event.source ? ' · ' + event.source : '' }}</strong>
              <span v-if="resourceKeys.includes(event.rule)" class="value">{{ formatReading(event.rule,event.value) }}
                {{ event.kind === 'alert' ? '≥ ' + formatReading(event.rule,event.high) : '≤ ' + formatReading(event.rule,event.clear) }}
              </span>
              <span v-if="event.kind === 'recovery'">告警于 {{ date(event.since) }}</span>
              <span v-else-if="event.rule === 'query'">采集状态未知</span>
            </div>
            <div class="event-actions">
            <button :aria-label="'告警复盘 '+watchRules[event.rule]+' '+event.name" @click="detailSeq=event.seq">复盘</button>
            <button v-if="event.server && event.rule === 'query' && event.kind === 'alert'" :aria-label="'查看概览 ' + event.server.name" title="到概览中查看分项诊断" @click="openTarget(event.server, 'overview')">概览<ChevronRight :size="13"/></button>
            <button v-else-if="event.server" :aria-label="'查看监控 ' + event.server.name" @click="monitorEvent(event)">监控<ChevronRight :size="13"/></button>
            </div>
          </li>
        </ul>
      </template>
      <div v-if="history ? snapshot.events.length && !events.length : targets.length && !sections.length" class="empty">
        <h3>没有符合条件的记录</h3><button @click="select(history)">清除筛选</button>
      </div>
    </div>
    <footer>{{ history ? '本机保留最近 200 条告警与恢复记录，标为已读不会解除告警。' : '留在托盘时继续巡检，完全退出后停止。查询失败不代表主机离线。' }}</footer>
    <WatchSilence v-if="quiet && plans.has(quiet.planId)" :plan="plans.get(quiet.planId)" :servers="servers" :preset="quiet" :observed-at="snapshot.observedAt" @close="quiet=null"/>
    <WatchEvent v-if="incident" :key="incidentKey(incident)||incident.seq" :event="incident" :snapshot="snapshot" @close="detailSeq=null" @quiet="silenceEvent" @monitor="monitorEvent(incident)" @terminal="openTarget(incident.server,'ssh');detailSeq=null"/>
    <WatchEditor v-if="editing" :plan="editing.plan" :show-limits="editing.showLimits" :group-id="editing.groupId" :snapshot="snapshot" :servers="servers" :groups="groups" @close="editing = null" @saved="saved"/>
    <dialog ref="confirm" aria-labelledby="watch-remove-title" @close="removing = null">
      <h2 id="watch-remove-title">移除巡检计划</h2>
      <p>移除“{{ removing?.name }}”后，停止对其中 {{ removing?.targets.length }} 台服务器的巡检。保留历史记录，不再发送恢复通知。服务器和采集器不受影响。</p>
      <div class="actions"><button autofocus @click="confirm.close()">取消</button><button class="error" @click="remove">移除计划</button></div>
    </dialog>
  </section>
</template>
<style scoped>
.watch-pane { --hint:color-mix(in srgb,var(--text) 42%,var(--muted)); container-type:inline-size; background:var(--surface); font-size:12px; font-variant-numeric:tabular-nums; }
.watch-pane button { min-height:28px; font-size:12px; padding:5px 9px; gap:5px; }
.watch-pane svg { flex:none; }
.watch-pane .top { min-height:0; flex:none; padding:12px 14px; font-size:12px; }
.top>svg,.accent,.switcher b,.state small { color:var(--accent); }
h3,h2,p { margin:0; }
h2 { font-size:16px; }
h3 { font-size:14px; }
.top span { color:var(--hint); margin-right:auto; }
.watch-content { min-height:0; flex:1; overflow:auto; }
.switcher,.filters,.plan-title,.actions,.timing,.banner { display:flex; flex-wrap:wrap; align-items:center; gap:8px; }
.switcher { padding:10px 14px 0; justify-content:space-between; }
.switcher>div { display:flex; flex-wrap:wrap; gap:4px; }
.switcher>div button { background:transparent; border-color:transparent; color:var(--hint); }
.switcher>div button[aria-pressed=true] { color:var(--accent); background:var(--accent-soft); }
.switcher b,.state small { font-size:11px; font-weight:500; }
.filters { padding:10px 14px 12px; }
.filters input,.filters select { min-height:30px; padding:5px 9px; font-size:12px; max-width:100%; }
.filters input { flex:1; }
.filters select:focus-visible { outline:2px solid var(--accent); outline-offset:2px; }
.banner { margin:8px 14px; justify-content:space-between; line-height:1.6; color:var(--warning); }
.batch { color:var(--text); }
.plan-head { display:grid; grid-template-columns:minmax(0,1fr) auto; align-items:center; gap:5px 12px; background:var(--raised); padding:12px 14px; }
.plan-title { color:var(--hint); gap:6px 12px; }
.plan-title strong { font-size:14px; color:var(--text); overflow-wrap:anywhere; }
.delivery,.state { display:inline-flex; align-items:center; gap:5px; }
.timing { gap:4px 18px; color:var(--hint); grid-column:1/-1; }
.timing .limits { margin-left:auto; background:transparent; border-color:transparent; color:var(--accent); }
.timing .limits:hover { background:var(--accent-soft); }
.issues .value { color:var(--text); }
.target .resource-readings { padding-top:2px; }
.actions { gap:6px; justify-content:flex-end; }
.actions .icon { min-width:28px; padding:5px; border-color:transparent; color:var(--hint); }
.actions .icon:hover { color:var(--danger); }
ul { list-style:none; margin:0; padding:0; }
li { display:grid; grid-template-columns:minmax(0,1fr) minmax(145px,1fr) minmax(142px,1.15fr) auto; align-items:center; gap:6px 12px; padding:12px 14px; border-bottom:1px solid var(--line); min-height:68px; }
li:hover { background:var(--raised); }
li.unread { box-shadow:inset 2px 0 var(--accent); }
li>div,.issue { display:flex; flex-direction:column; gap:3px; line-height:1.5; min-width:0; color:var(--hint); overflow-wrap:anywhere; }
.machine strong,.issues strong,.state { color:var(--text); font-size:13px; font-weight:500; }
.machine code { font-family:Consolas,monospace; font-size:12px; }
.issue+.issue { margin-top:3px; }
.open-total,.watch-pane .warn { color:var(--warning); }
.watch-pane .error { color:var(--danger); }
.watch-pane .recovered { color:var(--success); }
.watch-pane .confirm-alert { align-self:flex-start; justify-self:start; margin:4px 0; }
.event-actions { display:flex; flex-wrap:wrap; gap:6px; align-items:center; }
.events li { grid-template-columns:minmax(145px,1fr) minmax(0,1fr) minmax(135px,1.15fr) auto; }
.empty { display:flex; flex-direction:column; align-items:center; justify-content:center; gap:10px; padding:clamp(20px,10vh,110px) 18px; color:var(--hint); text-align:center; }
.empty h3 { color:var(--text); }
.empty p { max-width:360px; line-height:1.7; }
footer { padding:9px 14px; flex:none; color:var(--hint); border-top:1px solid var(--line); line-height:1.6; }
dialog p { color:var(--text); margin:12px 0 20px; line-height:1.75; font-size:13px; overflow-wrap:anywhere; }
@container (max-width:710px) {
  .plan-head { grid-template-columns:1fr; gap:8px; }
  .plan-head .actions { grid-row:3; justify-content:flex-start; }
}
@container (max-width:565px) {
  .timing .limits { margin-left:0; padding-inline:0; }
  li,.events li { grid-template-columns:minmax(0,1fr) minmax(0,1fr); gap:10px; }
  li>button { justify-self:end; }
}
@container (max-width:365px) {
  li,.events li { grid-template-columns:1fr; }
  li>button { justify-self:start; }
  .top span { display:none; }
  .top h3 { margin-right:auto; }
  .filters input { min-width:125px; }
}
@media(max-height:490px) {
  .watch-pane .top,footer { padding-block:6px; }
}
</style>
