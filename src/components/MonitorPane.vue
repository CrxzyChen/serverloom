<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { RefreshCw, Settings2, Activity, Download, Upload } from 'lucide-vue-next'
import BandwidthPane from './BandwidthPane.vue'
import DiagnosticReview from './DiagnosticReview.vue'
import GaugeHistory from './GaugeHistory.vue'
import SystemComparison from './SystemComparison.vue'
import { classifyStatus, healthLabels } from '../../electron/health.mjs'
import { readResources, summarizeResources } from '../../electron/resource-alerts.mjs'
import ResourceReadings from './ResourceReadings.vue'
import { chartGeometry, recordedTotal, bytes } from '../lib/monitor.mjs'

const props = defineProps({server: Object, active: Boolean, thresholds: Object, eventFocus:Object})
const emit = defineEmits(['ask','clear-event'])
const focusRule=props.eventFocus?.rule
const metric=ref(['cpu','memory','disk'].includes(focusRule)?focusRule:'network')
const mount=ref(focusRule==='disk'?props.eventFocus.source||'':'')
const mounts=computed(()=>[...new Set([...(history.value?.gauge?.mounts||[]),mount.value].filter(Boolean))])
const network=computed(()=>metric.value==='network')
const eventX=computed(()=>history.value && props.eventFocus ? (props.eventFocus.at-history.value.from)/(history.value.to-history.value.from)*600 : null)
const state = ref(null), catalog = ref([]), history = ref(null)
const busy = ref(false), error = ref(''), progress = ref(''), realtime = ref(false)
const settings = ref(false), installReview = ref(false), uninstallReview = ref(false)
const nic = ref(['rx','tx'].includes(focusRule)?props.eventFocus.source||'':''), hours = ref(1), maintenance = ref(false), diagnostic = ref(null)
const config = ref({intervalSeconds: 5, budgetMiB: 1024, modules: ['network', 'system']})
const evidence = ref(null), review = ref(false), reviewedRun = ref(null), comparing = ref(false), comparisonError = ref('')
const now = ref(Math.floor(Date.now() / 1000))
const clock = setInterval(() => { now.value = Math.floor(Date.now() / 1000) }, 2000)
let timer, disposed = false
const unsubscribe = window.servers.onEvent(event => {
  if (event.method === 'inspection/invalidated' && history.value) {
    history.value.view = null
    history.value.expires = 0
    error.value = '电脑已休眠，请刷新后再分析'
  }
  if (event.method === 'collector/progress' && event.params.serverId === props.server.id) progress.value = event.params.message
})
const interfaces = computed(() => [...new Set(catalog.value.filter(m => m.name === 'network.rx_bytes').map(m => m.entity))])
const rx = computed(() => history.value?.rx)
const tx = computed(() => history.value?.tx)
const lastRead = computed(() => history.value?.readAt)
const currentResources = computed(() => readResources(state.value?.data, now.value))
const maximum = computed(() => Math.max(1024, ...[...(rx.value?.points || []), ...(tx.value?.points || [])].map(p => p.value || 0)))
const charts = computed(() => [rx.value, tx.value].map((data, i) => ({
  name: i ? 'chart-tx' : 'chart-rx',
  ...chartGeometry(data, maximum.value, history.value?.interval)
})))
const cached = computed(() => {
  const data = history.value
  return !!data && (!!error.value || data.serverId !== props.server.id || data.version !== props.server.connectionVersion ||
    data.entity !== nic.value || data.hours !== hours.value || data.metric!==metric.value ||
    (data.gauge?.key==='disk' && mount.value!==data.gauge.mount) || data.eventSeq!==props.eventFocus?.seq)
})
const canAnalyze = computed(() => !props.eventFocus && network.value && !!history.value?.view && !!history.value?.entity && !cached.value &&
  !busy.value && !maintenance.value && !comparing.value && props.active && !realtime.value &&
  now.value <= history.value.expires && (recordedTotal(rx.value) != null || recordedTotal(tx.value) != null))
const unavailableReason = computed(() => {
  if (props.eventFocus || !network.value || !history.value || evidence.value || cached.value || busy.value || maintenance.value || comparing.value || canAnalyze.value) return ''
  const health = classifyStatus(state.value?.data, now.value)
  if (health.state !== 'ok') return health.reason + '。请刷新后再分析。'
  if (recordedTotal(rx.value) == null && recordedTotal(tx.value) == null) return ''
  return '当前时间段已过有效期，刷新后可重新核对系统指标。'
})
const statusText = computed(() => {
  if (error.value) return history.value ? '刷新失败 · 显示上次数据' : '操作失败'
  if (!state.value) return '正在查询'
  if (!state.value.installed) return '尚未安装'
  const health = classifyStatus(state.value.data, now.value)
  if (health.state === 'ok' && !cached.value) {
    const { label } = summarizeResources(currentResources.value, props.thresholds)
    if (label) return label
  }
  return healthLabels[health.state]
})
const latest = data => {
  const point = data?.points?.at(-1)
  return point && point.invalid === 0 ? point.value : null
}
const message = e => String(e?.message || e).replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '')
const date = time => new Date(time * 1000).toLocaleString()
async function load() {
  clearTimeout(timer)
  if (disposed || busy.value || maintenance.value || comparing.value || review.value || !props.active || realtime.value || document.hidden) return
  evidence.value = null
  reviewedRun.value = null
  comparisonError.value = ''
  busy.value = true
  const {id: serverId, name: serverName, connectionVersion: version} = props.server
  const range = hours.value, current=Math.floor(Date.now()/1000)
  const focus=props.eventFocus
  const span=Math.max(900,Math.min(259200,(focus?.intervalMinutes||1)*180))
  const to=focus?Math.max(focus.at+1,Math.min(current+1,focus.at+span+1)):current
  const from=focus?Math.max(0,focus.at-span):to-range*3600
  try {
    const result = await window.servers.collectorSnapshot(serverId, {from, to, entity:nic.value,
      resource:network.value?undefined:metric.value,mount:mount.value,strictEntity:!!focus}, version)
    if (disposed || serverId !== props.server.id || version !== props.server.connectionVersion) return
    state.value = {installed: result.installed, data: result.status}
    diagnostic.value = result.diagnostic || null
    if (result.unavailable) { error.value = result.error || '采集服务不可用'; return }
    if (result.installed) {
      const {status, entity, rx, tx} = result
      if(!network.value && (result.gauge?.key!==metric.value || (metric.value==='disk'&&mount.value&&result.gauge.mount!==mount.value)))
        throw new Error('资源历史响应与所选指标或分区不一致')
      for (const series of [rx, tx]) {
        if (series && (series.from !== from || series.to !== to || (series.entity != null && series.entity !== entity))) {
          throw new Error('监控响应与查询范围或网卡不一致，请重试')
        }
      }
      if (!settings.value && !installReview.value && status.config) config.value = {...status.config}
      catalog.value = result.catalog
      nic.value = entity
      if(result.gauge?.mount)mount.value=result.gauge.mount
      // Keep identity, interval and both series together, independent of the
      // current filter controls or any uncommitted configuration edits.
      history.value = {serverId, serverName, version, entity, from, to, hours: range, view:result.view, expires:result.expires,
        gauge:result.gauge, metric:metric.value, eventSeq:focus?.seq, noInterface:result.noInterface,
        interval: status.config?.intervalSeconds || 5, rx, tx, readAt: Date.now()}
    } else {
      history.value = null
      catalog.value = []
      nic.value = ''
    }
    error.value = ''
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
    if (!disposed && props.active && !props.eventFocus && !realtime.value) timer = setTimeout(load, 15000)
  }
}
async function install() {
  if (busy.value || maintenance.value || disposed) return
  clearTimeout(timer)
  maintenance.value = true
  progress.value = '准备部署'
  error.value = ''
  try {
    await window.servers.collectorInstall(props.server.id, JSON.parse(JSON.stringify(config.value)), props.server.connectionVersion)
    installReview.value = settings.value = false
  } catch (e) { error.value = message(e); return }
  finally { maintenance.value = false }
  await load()
}
async function manage(action) {
  if (busy.value || maintenance.value || disposed) return
  clearTimeout(timer)
  maintenance.value = true
  error.value = ''
  progress.value = action === 'start' ? '正在启动并验证采集服务' : '正在维护采集服务'
  try {
    const result = await window.servers.collectorManage(props.server.id, action, props.server.connectionVersion)
    if (result.completed === false) {
      diagnostic.value = result.diagnostic
      error.value = result.message || '采集服务维护失败'
      return
    }
    if (action === 'uninstall') {
      uninstallReview.value = settings.value = false
      history.value = null
    }
  } catch (e) { error.value = message(e); return }
  finally { maintenance.value = false }
  await load()
}
async function compare(showDraft) {
  if (!canAnalyze.value || disposed) return
  clearTimeout(timer)
  const view = history.value.view
  comparing.value = true
  comparisonError.value = ''
  try {
    const result = evidence.value || await window.servers.monitoringEvidence(view)
    if (disposed || !props.active || view !== history.value?.view || cached.value) return
    evidence.value = result
    review.value = showDraft
  } catch (e) { comparisonError.value = message(e) }
  finally {
    comparing.value = false
    if (!disposed && !evidence.value && props.active) timer = setTimeout(load, 15000)
  }
}
function visibility() { if (!document.hidden && !evidence.value) load() }
// A default interface is set while a query is running. Avoid a second fetch.
watch([() => props.active, () => props.eventFocus, realtime, hours, nic, metric, mount], () => { if (!busy.value) load() }, {immediate: true, flush: 'sync'})
onBeforeUnmount(() => {
  disposed = true
  clearInterval(clock)
  clearTimeout(timer)
  unsubscribe()
  document.removeEventListener('visibilitychange', visibility)
})
</script>
<template>
 <section class="tool-pane monitor-pane">
  <DiagnosticReview v-if="review && evidence" :draft="evidence" :initial-run="reviewedRun" @submitted="reviewedRun=$event" @close="review=false"/>
  <div class="tool-toolbar monitor-toolbar"><Activity :size="16"/><strong>{{server.name}} / {{network?'网络监控':'资源监控'}}</strong><span class="tool-status" role="status">{{maintenance?progress:statusText}}</span><button :disabled="busy||maintenance||comparing" aria-label="刷新监控" title="刷新监控" @click="load"><RefreshCw :size="15"/></button><button v-if="state?.installed" :disabled="maintenance||comparing" aria-label="监控设置" title="监控设置" @click="settings=!settings"><Settings2 :size="15"/></button></div>
  <div class="event-range" v-if="eventFocus">
    <strong>事发时段 · {{date(eventFocus.at)}}</strong>
    <span>固定历史范围，不自动刷新</span>
    <button :disabled="busy||maintenance" @click="emit('clear-event')">返回最新监控</button>
  </div>
  <p v-if="error" class="pane-error" role="alert">{{error}} <button :disabled="busy||maintenance||comparing" @click="load">重试查询</button></p>
  <p v-else-if="state?.data?.error" class="pane-error" role="alert">采集服务：{{state.data.error}}</p>
  <div v-if="diagnostic" class="monitor-progress"><div class="monitor-actions"><button :disabled="busy||maintenance||comparing" @click="manage('start')">启动并验证</button><button :disabled="busy||maintenance||comparing" @click="settings=true">打开修复设置</button></div><details><summary>服务状态与启动日志</summary><p>服务 {{diagnostic.properties?.ActiveState||'未知'}} / {{diagnostic.properties?.SubState||'未知'}} · 退出状态 {{diagnostic.properties?.ExecMainStatus||'未知'}}</p><pre style="white-space:pre-wrap;overflow-wrap:anywhere;max-height:240px;overflow:auto">{{diagnostic.logs||diagnostic.diagnosticError||'暂无可读取日志'}}</pre><p>{{diagnostic.rawError}}</p></details></div>
  <div v-if="maintenance" class="monitor-progress" role="status">{{progress||'正在维护采集服务…'}} · 关闭视图不会撤销远程操作</div>
  <template v-if="realtime"><div class="monitor-mode"><button @click="realtime=false">返回长期监控</button><span>实时模式仅在此页面可见时采样</span></div><BandwidthPane :server="server" :active="active" @ask="emit('ask',$event)"/></template>
  <div v-else class="monitor-content">
   <section v-if="state&&!state.installed&&!installReview" class="monitor-welcome"><div class="eyebrow">PERSISTENT NETWORK MONITORING</div><h2>启用长期网络监控</h2><p>在此服务器持续记录带宽与流量。关闭客户端后仍继续采集，历史数据保存在服务器本机。</p><p>通过现有 SSH 安装轻量服务，无需开放公网端口。</p><div class="monitor-actions"><button class="primary" @click="installReview=true">安装并启用</button><button @click="realtime=true">仅查看实时数据</button></div><small>首版支持 Linux x64 / ARM64 与 systemd，需要管理员权限。</small></section>
   <section v-if="installReview||settings" class="monitor-settings">
    <h3>{{state?.installed?'采集器设置与升级':'安装采集器'}}</h3>
    <p>安装系统服务并设置开机启动；数据保存在服务器，查询沿用当前 SSH 账户。需要 root 或已配置的免交互 sudo 权限。</p>
    <div class="monitor-fields"><label>采集间隔（秒）<input v-model.number="config.intervalSeconds" type="number" min="5" max="300" :disabled="maintenance||comparing"/></label><label>存储预算（MiB）<input v-model.number="config.budgetMiB" type="number" min="64" max="102400" :disabled="maintenance||comparing"/></label></div>
    <p>保留策略：5 秒桶 48 小时、分钟数据 30 天、小时数据 365 天。较慢采样不会补造数据。预算不足时优先清理最旧的高精度数据。</p>
    <p><code>/var/lib/serverloom-collector</code> · 默认启用网络与系统模块</p>
    <div class="monitor-actions"><button :disabled="busy||maintenance||comparing" @click="install">{{state?.installed?'保存配置并安装内置版本':'确认并安装'}}</button><button :disabled="maintenance||comparing" @click="installReview=false;settings=false">取消</button></div>
    <template v-if="state?.installed"><p>当前采集器 {{state.data?.version}} · 查询协议 {{state.data?.protocol}}</p><div class="monitor-actions"><button :disabled="maintenance||busy" @click="manage('stop')">停止采集</button><button :disabled="maintenance||busy" @click="manage('start')">启动采集</button><button :disabled="maintenance||busy" @click="manage('disable')">停用并取消开机启动</button><button @click="realtime=true">仅查看实时数据</button><button :disabled="maintenance||busy" @click="uninstallReview=true">卸载采集器</button></div><p>停用保留全部历史数据。关闭 Tab 不会停止采集。</p>
    <div v-if="uninstallReview" role="group" aria-label="确认卸载采集器"><p>将停止服务并删除已标记为 ServerLoom 管理的采集器程序、旧程序及 systemd 服务文件。配置、历史数据、查询账户与组保留，重新安装后可继续使用历史。</p><p><code>/usr/local/lib/serverloom-collector/{collector,previous,collector.next}</code><br/><code>/etc/systemd/system/serverloom-collector.service</code></p><div class="monitor-actions"><button :disabled="maintenance||busy" @click="manage('uninstall')">确认卸载，保留历史</button><button @click="uninstallReview=false">取消卸载</button></div></div></template>
   </section>
   <template v-if="state?.installed&&!installReview">
    <div role="group" class="metric-tabs" aria-label="资源趋势">
      <button v-for="(label,key) in {network:'网络流量',cpu:'CPU',memory:'内存',disk:'磁盘'}" :key="key"
        :disabled="busy||maintenance||comparing" :aria-pressed="metric===key" @click="metric=key">{{label}}</button>
    </div>
    <div class="monitor-filters">
      <label v-if="metric==='disk'">挂载点 <select v-model="mount" :disabled="busy||maintenance||comparing||(!!eventFocus&&eventFocus.rule==='disk')">
        <option v-for="path in mounts" :key="path">{{path}}</option>
      </select></label>
      <label v-if="network">网卡 <select v-model="nic" :disabled="busy||maintenance||comparing||(!!eventFocus&&['rx','tx'].includes(eventFocus.rule))"><option v-if="nic && !interfaces.includes(nic)" :value="nic">{{nic}}</option><option v-for="name in interfaces" :key="name">{{name}}</option></select></label><label v-if="!eventFocus">时间 <select v-model.number="hours" :disabled="busy||maintenance||comparing"><option :value="1">最近 1 小时</option><option :value="24">最近 24 小时</option><option :value="168">最近 7 天</option><option :value="720">最近 30 天</option></select></label><span>{{busy?'正在查询…':lastRead?'最近查询 '+new Date(lastRead).toLocaleTimeString():'等待数据'}}</span></div>
    <p v-if="cached" class="tool-caption monitor-cached" role="status">上次成功查询 · {{ history.serverName }} · {{ history.entity || '无网卡' }} · {{ date(history.from) }} 至 {{ date(history.to) }}。请刷新成功后再分析。</p>
    <div v-if="network" class="monitor-metrics"><div><span><Download :size="13"/> 接收速率</span><strong>{{bytes(latest(rx),true)}}</strong></div><div><span><Upload :size="13"/> 发送速率</span><strong>{{bytes(latest(tx),true)}}</strong></div><div><span>区间接收 · 已记录</span><strong>{{bytes(recordedTotal(rx))}}</strong></div><div><span>区间发送 · 已记录</span><strong>{{bytes(recordedTotal(tx))}}</strong></div></div>
    <section class="live-resources" v-if="!eventFocus && !cached && Object.keys(currentResources.readings).length">
      <strong>最新资源采样</strong><span> 磁盘与各方向网速分别显示最高值</span>
      <ResourceReadings :readings="currentResources.readings" :thresholds="thresholds"/>
    </section>
    <p class="tool-caption" v-else-if="!eventFocus && !cached && currentResources.upgrade && Object.keys(thresholds || {}).length">
      当前采集器未提供资源快照。<button @click="settings = true">查看采集器升级设置</button>
    </p>
    <GaugeHistory v-if="!network && history?.metric===metric" :history="history" :focus="eventFocus" @settings="settings=true"/>
    <template v-if="network">
    <div class="monitor-chart">
      <div class="chart-heading"><strong>带宽趋势{{ history?.entity ? ' · ' + history.entity : '' }}</strong><span>纵轴上限 {{bytes(maximum,true)}}</span></div>
      <svg viewBox="0 0 600 190" preserveAspectRatio="none" role="img" aria-label="历史网卡接收和发送速率，断档不连接">
        <path d="M0 170H600 M0 95H600 M0 20H600" class="chart-grid"/>
        <line v-if="eventX!=null" :x1="eventX" :x2="eventX" y1="12" y2="178" stroke="var(--warning)" stroke-dasharray="4 4"/>
        <template v-for="chart in charts" :key="chart.name">
          <polyline v-for="(line,i) in chart.lines" :key="'line'+i" :points="line" :class="chart.name"/>
          <circle v-for="(dot,i) in chart.dots" :key="'dot'+i" :cx="dot[0]" :cy="dot[1]" r="2" :class="chart.name"/>
        </template>
      </svg>
      <div class="chart-heading"><span>{{history ? date(history.from) : '—'}}</span><span>{{history ? date(history.to) : '—'}}</span></div>
      <p class="chart-legend"><span>接收</span><span>发送</span>分辨率 {{rx?.resolutionSeconds||'—'}} 秒 · 缺失数据留空</p>
      <p v-if="rx?.coverageSeconds != null && tx?.coverageSeconds != null" class="tool-caption">有效覆盖 · 接收 {{Math.round(rx.coverageSeconds)}} 秒 · 发送 {{Math.round(tx.coverageSeconds)}} 秒</p>
    </div>
    <p v-if="history?.noInterface" class="list-empty">原网卡已无可查询历史，未切换到其他网卡。</p>
    <p v-else-if="recordedTotal(rx) == null && recordedTotal(tx) == null" class="list-empty">此时间范围暂无有效历史数据。采集器需要至少两次采样才能计算速率。</p>
    <p class="tool-caption">累计仅包含有效采样，区间边界按数据桶近似计算。虚拟接口可能重复计数；网卡流量不等于云厂商计费流量。</p>
    </template>
    <div class="monitor-footer"><span>服务器存储 {{bytes(state.data?.storageBytes)}} · 最后采样 {{state.data?.lastSample?new Date(state.data.lastSample*1000).toLocaleString():'尚未完成'}}</span><button v-if="!eventFocus && network" :disabled="!canAnalyze || !!evidence" @click="compare(false)">{{ comparing ? '正在读取系统指标…' : '对照系统指标' }}</button><button v-if="reviewedRun" class="primary" @click="review=true">查看 AI 诊断记录</button><button v-else-if="!eventFocus && network" class="primary" :disabled="!canAnalyze" @click="compare(true)">预览 AI 只读诊断</button></div>
    <p v-if="comparisonError" class="pane-error" role="alert">{{comparisonError}} <button @click="load">刷新数据</button></p>
    <p v-if="unavailableReason" class="tool-caption" role="status">{{ unavailableReason }}</p>
    <div v-if="evidence" class="monitor-progress" role="status">对照期间已暂停自动刷新。{{ now > evidence.expires ? '诊断依据已过期。' : '' }}<button @click="load">返回最新数据</button></div>
    <SystemComparison v-if="evidence" :data="evidence" :interval="history.interval"/>
    <table class="monitor-modules"><thead><tr><th>采集模块</th><th>状态</th><th>说明</th></tr></thead><tbody><tr v-for="(module,name) in state.data?.modules" :key="name"><td>{{name}}</td><td>{{module.available?'正常':'不可用'}}</td><td>{{module.error||'共享调度、历史存储与查询接口'}}</td></tr></tbody></table>
   </template>
   <p v-if="!state&&!error" class="list-empty">正在检查服务器采集器…</p>
  </div>
 </section>
</template>
<style scoped>
.metric-tabs,.event-range { display:flex; align-items:center; gap:7px; flex-wrap:wrap; padding:10px 0; }
.metric-tabs button { width:auto; flex:none; margin:0; font-size:12px; min-height:28px; padding:5px 12px; }
.metric-tabs button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); border-color:var(--accent); }
.event-range { flex:none; font-size:12px; color:var(--text); background:var(--raised); padding:8px 14px; }
.event-range strong { color:var(--warning); }
.event-range button { margin-left:auto; font-size:12px; }
.monitor-filters label { min-width:0; }
.monitor-filters select { max-width:min(260px,100%); }
.live-resources { padding-block:12px; border-bottom:1px solid var(--line); }
.live-resources>strong { font-size:13px; }
.live-resources>span { font-size:12px; color:color-mix(in srgb,var(--text) 42%,var(--muted)); }
.live-resources .resource-readings { margin-top:8px; }
</style>
