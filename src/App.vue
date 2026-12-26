<script setup>
import { computed, defineAsyncComponent, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import {
  Activity, AlarmClock, ArrowRight, ArrowUp, Bell, Clock, Copy, Cpu, Download, FolderOpen, List,
  Maximize2, Minus, Minimize2, Network, PanelLeft, PanelRight, Plus, RefreshCw, Search,
  ShieldCheck, Sparkles, Square, Terminal, X
} from 'lucide-vue-next'
import MarkdownMessage from './components/MarkdownMessage.vue'
import ActivityHistory from './components/ActivityHistory.vue'
import RecoveryDrafts from './components/RecoveryDrafts.vue'
import SupportReport from './components/SupportReport.vue'
import BackupCenter from './components/BackupCenter.vue'
import UpdateSettings from './components/UpdateSettings.vue'
import FilesPane from './components/FilesPane.vue'
import TransferCenter from './components/TransferCenter.vue'
import InspectionPane from './components/InspectionPane.vue'
import DiagnosticReview from './components/DiagnosticReview.vue'
import ServerSidebar from './components/ServerSidebar.vue'
import MigrationDialog from './components/MigrationDialog.vue'
import ServerOverview from './components/ServerOverview.vue'
import ComposerOptions from './components/ComposerOptions.vue'
import TaskState from './components/TaskState.vue'
import QuotaStatus from './components/QuotaStatus.vue'
import { useCopilot } from './lib/copilot'
import logo from './assets/nodetern-mark.svg'
import { VeilIcon, VeilSwitch } from '@veil-kit/ui/vue'
import { dark, solid } from './appearance.js'

const toolIcons = {
  overview: 'B163', inspection: 'B134', watch: 'B176', schedule: 'B128',
  files: 'B055', ssh: 'B157', bandwidth: 'B166',
}
const settingsSections = [
  ['appearance', '界面外观', 'B012'], ['software-updates', '关于与更新', 'B064'],
  ['backup', '备份与恢复', 'B070'], ['support', '本机排障', 'B159'],
  ['startup', '后台与启动', 'B109'], ['runtime', '运行时与账号', 'B162'],
]
async function locateSetting(id) {
  if (page.value !== 'settings') selectNav('settings')
  if (overlayLayout.matches) sidebar.value = false
  if (compactWorkspace.value) copilot.value = false
  await nextTick()
  const section = document.getElementById(id)
  section?.scrollIntoView({ block: 'start' })
  section?.querySelector('button, input, veil-switch')?.focus({ preventScroll: true })
}

const TerminalPane = defineAsyncComponent(() => import('./components/TerminalPane.vue'))
const SchedulerPane = defineAsyncComponent(() => import('./components/SchedulerPane.vue'))
const MonitorPane = defineAsyncComponent(() => import('./components/MonitorPane.vue'))
const OperationsHome = defineAsyncComponent(() => import('./components/OperationsHome.vue'))
const InspectionWatchPane = defineAsyncComponent(() => import('./components/InspectionWatchPane.vue'))
const transferCenter=ref(null)
const updateState=ref({version:'',phase:'idle',channel:'alpha',autoCheck:true})
const updateLabel=computed(()=>({saving:'保存更新设置',checking:'检查更新中',picking:'选择更新文件',verifying:`核对文件 ${updateState.value.progress}%`,available:'发现新版本',downloading:`下载更新 ${updateState.value.progress}%`,canceling:'正在取消下载',ready:'更新已就绪',confirming:'请确认更新',waiting:'等待完成后更新',resuming:'恢复任务调度',installing:'正在安装更新',error:'更新失败',current:'当前通道暂无更新',idle:'软件更新'}[updateState.value.phase]))
async function showUpdates(){selectNav('settings');await nextTick();document.getElementById('software-updates')?.scrollIntoView()}
// Updates arrive in order through updates/changed. A late IPC return (such as
// a cancel acknowledgment) must never overwrite a newer download state.
async function updateAction(name,value){try{await api[name](value)}catch(e){error.value=e.message}}
const scheduleState=ref({tasks:[],runs:[],paused:false,current:null}), desktop=ref({loginStartup:false,startHidden:false})
const serviceWatch = ref({serial:-1, count:0, open:0}), serviceRequest = ref(null)
function updateServiceWatch(value) {
  if (value?.serial >= serviceWatch.value.serial) serviceWatch.value = value
}
const watchState = ref({ serial: -1, stats: {}, plans: [], events: [], running: [] })
const thresholdsByConnection = computed(() => new Map(watchState.value.plans.flatMap(plan => plan.enabled && plan.thresholds
  ? plan.targets.filter(target => !target.invalid).map(target => [target.connectionVersion, plan.thresholds]) : [])))
function setWatchState(value) {
  if (value?.serial >= watchState.value.serial) watchState.value = value
}
const watchLabel = computed(() => {
  const { invalid, open, unread } = watchState.value.stats
  if (watchState.value.error) return '巡检结果保存失败'
  return [unread && unread + ' 条未读', open && open + ' 项未恢复', invalid && invalid + ' 台待确认'].filter(Boolean).join(' · ')
})
let scheduleRequest = 0
async function refreshSchedules() {
  const request = ++scheduleRequest
  const snapshot = await api.schedulerSnapshot()
  if (request !== scheduleRequest) return
  scheduleState.value = snapshot
  const byRun = new Map(messages.value.filter(m => m.role === 'user' && m.runId).map(m => [m.runId, m]))
  for (const run of snapshot.runs) {
    if (run.source !== 'manual' || !['failed', 'interrupted'].includes(run.status)) continue
    const message = byRun.get(run.id)
    if (!message || message.conversationId !== run.conversationId || message.failed) continue
    message.failed = true
    message.failure = (run.status === 'interrupted' ? '任务已中断' : '任务执行失败') + (run.error ? ' · ' + run.error : '')
    if (message.attachments?.length) void cp.restore(run.conversationId)
  }
  for (const tab of tabs.value) {
    if (tab.kind === 'schedule') tab.title = snapshot.tasks.find(t => t.id === tab.taskId)?.name || '新建定时任务'
  }
}
async function saveDesktop(){await perform(async()=>{try{desktop.value=await api.desktopSettings({...desktop.value})}catch(e){desktop.value=await api.desktopSettings();throw e}})}
async function openSchedule(id='new'){if(id!=='new')await refreshSchedules();let tab=tabs.value.find(t=>t.kind==='schedule'&&t.taskId===id);if(!tab&&id!=='new'){tab=tabs.value.find(t=>t.kind==='schedule'&&t.taskId==='new');if(tab){tab.taskId=id;tab.title=scheduleState.value.tasks.find(t=>t.id===id)?.name||'定时任务'}}if(!tab){tab={id:crypto.randomUUID(),kind:'schedule',taskId:id,title:scheduleState.value.tasks.find(t=>t.id===id)?.name||'新建定时任务'};tabs.value.push(tab)};reveal(tab)}
const diagnosticRun = ref(null)
const diagnosticRuns = computed(() => scheduleState.value.runs.filter(run => run.diagnostic).reverse())
const diagnosticRecord = computed(() => {
  const run = diagnosticRun.value
  if (!run) return null
  const { targets = [], ...metadata } = run.diagnosticContext || {}
  return { ...metadata, text: run.value.text, targets: targets.map(({ id, version }) => {
    const server = serversById.value.get(id)
    return server?.connectionVersion === version
      ? { id, name:server.name, host:server.host, port:server.port }
      : { id, name:'原连接已变化或移除' }
  }) }
})
const diagnosticStatus = status => ({
  queued:'排队中', running:'分析中', waiting:'等待中', interrupted:'已停止', completed:'已完成', failed:'失败'
})[status] || status
function openRun(run) {
  if (run.diagnostic) {
    diagnosticRun.value = run
    return
  }
  const id = run.conversationId
  if (!sessions.value.some(session => session.id === id)) {
    const singleTarget = run.task?.conversationMode === 'new' && run.task.serverIds?.length === 1
    const serverId = scheduleState.value.bindings?.[id] ?? run.value?.serverId ?? (singleTarget ? run.task.serverIds[0] : '')
    sessions.value.unshift({ id, title: run.name, serverId, updatedAt: Date.now(), draft: '' })
  }
  if (conversationId.value === id) void cp.restore(id)
  switchChat(id)
  copilot.value = true
  if (run.result && !messages.value.some(message => message.id === 'run-' + run.id)) {
    messages.value.push({ id: 'run-' + run.id, role: 'assistant', text: run.result, conversationId: id })
  }
}
const ownRun=computed(()=>scheduleState.value.runs.find(r=>r.conversationId===conversationId.value&&['queued','running','waiting'].includes(r.status)))
watch(scheduleState,()=>{const r=scheduleState.value.runs.find(r=>r.id===scheduleState.value.current);running.value=!!r;runningConversation.value=r?.conversationId||''})
const api = window.servers
const windowInfo = ref({ maximized: false, focused: true, fullscreen: false })
async function controlWindow(action) { try { await api.windowControl(action) } catch (e) { error.value = e.message } }
const page = ref('workspace'), servers = ref([]), groups = ref([]), migration = ref(null), history = ref([]), selected = ref(''), query = ref('')
const runtimeVersion = ref('')
const state = ref('stopped'), detail = ref(''), error = ref(''), busy = ref(false), running = ref(false), input = ref(''), account = ref(null), loginPending = ref(false)
const messages = ref([]), showEditor = ref(false), editor = ref(null), feed = ref(null), sidebar = ref(innerWidth >= 1200)
const approvalSnapshot = ref({ revision: -1, requests: [] }), submittingApprovals = reactive(new Set())
const approvals = computed(() => approvalSnapshot.value.requests.filter(item => item.conversationId === conversationId.value))
function updateApprovals(snapshot) {
  // A pending data:load response can arrive after a decision on the event stream.
  if (snapshot && snapshot.revision > approvalSnapshot.value.revision) approvalSnapshot.value = snapshot
}
const emptyServer = { id: undefined, name: '', host: '', user: '', port: 22, group: '', groupId: '', knownHostsPath: '', notes: '', authType: 'unspecified', privateKeyPath: '' }
const form = reactive({ ...emptyServer })
const savedNotice = ref('')
const savedNoticeFailed = ref(false), testing = ref(false)
const current = computed(() => servers.value.find(s => s.id === selected.value))
const filtered = computed(() => servers.value.filter(s => `${s.name} ${s.host} ${s.group}`.toLowerCase().includes(query.value.toLowerCase())))
const statusText = computed(() => ({ stopped: '未启动', starting: '正在启动', ready: '已就绪', error: '启动失败' })[state.value])
const prompts = [ { title: '查看硬件状态', text: '查看这台服务器当前的 CPU、内存、磁盘和系统负载，并分析异常。', icon: Cpu }, { title: '制定巡检计划', text: '为这台服务器制定一份日常巡检计划。', icon: Activity }, { title: '分析故障日志', text: '我想排查服务故障，请告诉我需要提供哪些日志。', icon: Terminal } ]
let unsubscribe, previousFocus
async function perform(fn) { error.value = ''; busy.value = true; try { return await fn() } catch (e) { error.value = e.message } finally { busy.value = false } }
let loadRequest = 0, initialLoad = true
async function load() {
  if (!api) return
  const request = ++loadRequest
  const data = await api.load()
  updateApprovals(data.approvalSnapshot)
  if (request !== loadRequest) return
  servers.value = data.servers
  if (initialLoad && data.servers.length && compactWorkspace.value && !activeTab.value && page.value === 'workspace') {
    sidebar.value = false
    copilot.value = false
  }
  initialLoad = false
  setWatchState(data.inspectionWatch)
  updateServiceWatch(data.serviceWatch)
  groups.value = data.groups || []
  history.value = data.history
  state.value = data.runtime.state
  detail.value = data.runtime.detail
  runtimeVersion.value = data.runtime.version || ''
  if (data.window) windowInfo.value = data.window
  await refreshSchedules()
  desktop.value = await api.desktopSettings()
  updateState.value = await api.updateSnapshot()
}
let accountRequest
async function refreshAccount() {
  if (state.value !== 'ready') return
  if (accountRequest) return accountRequest
  accountRequest = api.account().then(result => { if (state.value === 'ready') account.value = result.account }).finally(() => { accountRequest = null })
  return accountRequest
}
async function start() { await perform(() => api.start()) }
async function stop() { await perform(() => api.stop()); running.value = false }
async function login() { await perform(async () => { await api.login(); loginPending.value = true }) }
async function openEditor(server) {
  error.value = ''
  previousFocus = document.activeElement
  for (const [key, fallback] of Object.entries(emptyServer)) form[key] = server?.[key] ?? fallback
  showEditor.value = true; await nextTick(); editor.value.showModal(); editor.value.querySelector('input').focus()
}
function closeEditor() { editor.value.close(); showEditor.value = false; previousFocus?.focus() }
async function save() { await perform(async () => { const saved = await api.saveServer({ ...form }); await load(); openOverview(saved); closeEditor() }) }
async function selectKey() { await perform(async () => { const path = await api.selectKey(); if (path) form.privateKeyPath = path }) }
async function checkConnection(server = current.value) {
  if (!server || testing.value) return
  testing.value = true
  try { await perform(() => api.testConnection(server.id)) } finally { testing.value = false }
}
async function scroll() { await nextTick(); if (feed.value) feed.value.scrollTop = feed.value.scrollHeight }
const submitting = ref(false)
async function send() {
  const text = input.value.trim()
  if ((!text && !cp.attachments.length) || ownRun.value || busy.value || submitting.value || cp.attaching ||
      cp.saving || !cp.settingsReady || !cp.model || !account.value || state.value !== 'ready') return
  const session = chat.value
  if (session.fileVersion && serversById.value.get(session.serverId)?.connectionVersion !== session.fileVersion) {
    error.value = '文件草稿的服务器连接已变化，请核对目标后重新创建草稿'
    return
  }
  const id = session.id
  const attachments = cp.attachments.map(a => ({...a}))
  const settings = {...cp.settings}
  const settingsVersion = cp.settingsVersion
  const message = reactive({ id: crypto.randomUUID(), role: 'user', text, attachments, settings,
    serverId: session.serverId || '', conversationId: id })
  if (session.title === '新对话') session.title = (text || attachments[0]?.name || '附件').slice(0, 40)
  session.updatedAt = Date.now()
  submitting.value = true
  input.value = ''
  error.value = ''
  messages.value.push(message)
  scroll()
  try {
    const queued = await api.send({ text, serverId: session.serverId || undefined, conversationId: id, fileVersion:session.fileVersion,
      settings, settingsVersion, attachments: attachments.map(a => a.id) })
    message.runId = queued.runId
    cp.setState(id, {attachments: []})
    // An immediate failure can arrive through scheduler/changed before the IPC reply.
    void refreshSchedules().catch(e => { error.value = e.message })
  } catch (e) {
    message.failed = true
    message.failure = '任务未入队 · ' + e.message
    if (conversationId.value === id) {
      error.value = e.message
      if (!input.value) input.value = text
      if (e.message.includes('会话设置已变化')) void cp.refreshPreferences()
    } else if (!session.draft) session.draft = text
  } finally { submitting.value = false }
}
function approvalSummary(item){const p=item.params||{},a=p.arguments||{};return a.command||p.command||p.item?.command||JSON.stringify({tool:p.tool,arguments:p.arguments,reason:p.reason,changes:p.changes||p.item?.changes},null,2)}
async function approve(item, decision) {
  if (submittingApprovals.has(item.id)) return
  submittingApprovals.add(item.id)
  error.value = ''
  try { await api.approve(item.id, decision) } catch (e) { error.value = e.message } finally { submittingApprovals.delete(item.id) }
}
function onEvent(event) {
  const p = event.params || {}
  if (event.method==='workbench/queue') { transferCenter.value?.receive(p); return }
  if (event.method==='workbench/transfer') return
  updateApprovals(event.approvalSnapshot)
  if(event.method==='updates/changed'){updateState.value=p;return}
  if(event.method==='scheduler/changed'){refreshSchedules().catch(e=>error.value=e.message);return}
  if(event.method==='scheduler/openRun'){openRun(p.run);return}
  if (event.method === 'watch/changed') { setWatchState(p); return }
  if (event.method === 'services/changed') { updateServiceWatch(p); return }
  if (event.method === 'services/open') {
    openHome()
    serviceRequest.value = {id:crypto.randomUUID(), batch:p.notification?.batch || ''}
    return
  }
  if (event.method === 'watch/open') { openWatch(p); return }
  if (event.method === 'window/state') { windowInfo.value = p; return }
  const eventConversation = event.conversationId || runningConversation.value || conversationId.value
  cp.event(event, eventConversation)
  if (event.method === 'workbench/openPanel') { openTool(p.kind, p.server, p.kind === 'files' ? p.path : undefined); return }
  if (event.method === 'servers/changed') {
    load().catch(e => { error.value = e.message })
    const i = servers.value.findIndex(s => s.id === p.server.id)
    if (i < 0) servers.value.push(p.server); else servers.value[i] = p.server
    const check = p.server.lastConnection
    savedNoticeFailed.value = p.notice ? p.server.lastHardware?.status === 'failed' : check?.status === 'failed'
    savedNotice.value = p.notice ? `${p.server.name} · ${p.notice}` : check ? `${p.server.name} · ${check.message}` : `${p.server.name} 已保存${p.server.configStatus === 'draft' ? ' · 待补全：' + p.server.missingFields.join('、') : ' · 可以测试连接'}`
  }
  if (['item/started', 'item/completed'].includes(event.method) && p.item?.type === 'dynamicToolCall') {
    const title = { servers_open_panel: '打开工具面板', servers_exec: '执行远程命令', servers_list: '查询服务器台账', servers_upsert: '保存服务器配置', servers_bind_private_key: '直接绑定已有私钥', servers_test_connection: '测试 SSH 连接', servers_inspect_hardware: '读取服务器硬件状态', servers_select_private_key: '选择并保存私钥路径' }[p.item.tool] || p.item.tool
    const text = event.method === 'item/started' ? `正在${title}…` : `${title}：${p.item.success === false ? '未完成，请查看后续说明' : '已完成'}`
    const id = `tool-${p.item.id}`, existing = messages.value.find(m => m.id === id)
    if (existing) existing.text = text; else messages.value.push({ id, role: 'tool', text, serverId: sessions.value.find(s => s.id === eventConversation)?.serverId || '', conversationId: eventConversation })
    scroll()
  }
  if (event.method === 'runtime/status') {
    state.value = p.state; detail.value = p.detail
    if (p.state === 'ready') refreshAccount().catch(e => { error.value = e.message })
    else { running.value = false; account.value = null; loginPending.value = false }
    if (p.state === 'error') error.value = p.detail || '运行时启动失败，请重试'
  }
  if (event.method === 'account/updated') refreshAccount().catch(e => { error.value = e.message })
  if (event.method === 'account/login/completed') { loginPending.value = false; if (p.success) perform(refreshAccount); else error.value = p.error || '登录未完成，请重试' }
  if (event.method === 'item/agentMessage/delta') {
    let message = messages.value.find(m => m.id === p.itemId)
    if (!message) { message = { id: p.itemId, role: 'assistant', text: '', serverId: sessions.value.find(s => s.id === eventConversation)?.serverId || '', conversationId: eventConversation }; messages.value.push(message); message = messages.value.at(-1) }
    message.text += p.delta; scroll()
  }
  if (event.method === 'item/completed' && p.item?.type === 'agentMessage') {
    let message = messages.value.find(m => m.id === p.item.id)
    if (message) message.text = p.item.text
    else messages.value.push({ id: p.item.id, role: 'assistant', text: p.item.text, serverId: sessions.value.find(s => s.id === eventConversation)?.serverId || '', conversationId: eventConversation })
    scroll()
  }
  if (event.method === 'turn/completed') { running.value = false; if (p.turn.error) error.value = p.turn.error.message; perform(load) }
  if (event.method === 'error') error.value = p.error?.message || '任务执行失败'
  if (event.method === 'runtime/unsupported') error.value = `当前客户端尚未支持此交互：${p.method}`
  if (event.method === 'runtime/storageError') error.value = `操作记录保存失败：${p.message}`
}
const visibleMessages = computed(() => messages.value.filter(m => m.conversationId === conversationId.value))
onMounted(() => { if (api) { unsubscribe = api.onEvent(onEvent); perform(async () => { await load(); if (state.value === 'ready') await refreshAccount(); if (state.value === 'error') error.value = detail.value }) } else error.value = '当前是界面预览。请通过 Electron 客户端使用服务器存储和 Codex runtime。' })
onUnmounted(() => { clearTimeout(saveTimer); unsubscribe?.(); compactLayout.removeEventListener('change', measure); overlayLayout.removeEventListener('change', measure); window.removeEventListener('beforeunload', beforeUnload); endDrag(); saveWorkspace() })

function restore() { try { return JSON.parse(localStorage.getItem('servers-workbench') || '{}') } catch { return {} } }
const restored = restore()
const sessions = ref(Array.isArray(restored.sessions) ? restored.sessions : [])
const conversationId = ref(restored.conversationId || ''), runningConversation = ref(''), sessionQuery = ref('')
const copilot = ref(true), sessionList = ref(false), expanded = ref(false), copilotWidth = ref(Number(restored.copilotWidth) || (innerWidth >= 1490 ? 378 : 342)), sidebarWidth = ref(Number(restored.sidebarWidth) || (innerWidth >= 1490 ? 235 : 210))
const overlayLayout = window.matchMedia('(max-width: 1199px)')
const compactLayout = window.matchMedia('(max-width: 980px)')
const compactWorkspace = ref(compactLayout.matches), tabs = ref([]), activeTab = ref(''), nav = ref('servers')
const chat = computed(() => sessions.value.find(s => s.id === conversationId.value))
const attachmentDialog = ref(null)
const cp = reactive(useCopilot(api, sessions, conversationId, state, value => { error.value = value }))
watch(() => cp.preview, async value => { await nextTick(); if (value && !attachmentDialog.value.open) attachmentDialog.value.showModal(); else if (!value) attachmentDialog.value.close() })
watch(() => cp.state.activeConversationId, id => { if (id) { running.value = true; runningConversation.value = id } })
async function executePlan(proposal) { const id = conversationId.value; if (!await cp.changeSettings({mode: 'default'}) || id !== conversationId.value) return; input.value = '请按以下已确认计划执行：\n\n' + proposal; await send() }
const chatServer = computed(() => servers.value.find(s => s.id === chat.value?.serverId))
const filteredSessions = computed(() => sessions.value.filter(s => s.title.toLowerCase().includes(sessionQuery.value.toLowerCase())))
const toolKinds = [{ kind: 'ssh', title: 'SSH 终端', icon: Terminal }, { kind: 'files', title: '文件管理器', icon: FolderOpen }, { kind: 'bandwidth', title: '网络监控', icon: Network }]
function newChat(serverId = selected.value) { const item = { id: crypto.randomUUID(), serverId: serverId || '', title: '新对话', updatedAt: Date.now(), draft: '' }; sessions.value.unshift(item); switchChat(item.id); copilot.value = true }
function switchChat(id) { if (chat.value) chat.value.draft = input.value; conversationId.value = id; input.value = chat.value?.draft || ''; scroll() }
if (!sessions.value.some(s => s.id === conversationId.value)) newChat('')
else input.value = chat.value?.draft || ''
messages.value = Array.isArray(restored.messages) ? restored.messages : []
function saveWorkspace() { try { if (chat.value) chat.value.draft = input.value; localStorage.setItem('servers-workbench', JSON.stringify({ sessions: sessions.value, messages: messages.value, conversationId: conversationId.value, copilotWidth: copilotWidth.value, sidebarWidth: sidebarWidth.value })) } catch { error.value = '会话显示记录保存失败；请检查本机存储空间。' } }
let saveTimer
watch([sessions, messages, conversationId, input, copilotWidth, sidebarWidth], () => { clearTimeout(saveTimer); saveTimer = setTimeout(saveWorkspace, 250) }, { deep: true })
let lastOverview
function reveal(tab) {
  activeTab.value = tab.id
  selected.value = tab.server?.id || ''
  page.value = 'workspace'
  expanded.value = false
  if (overlayLayout.matches) sidebar.value = false
  if (compactWorkspace.value) copilot.value = false
}
function scrollTabs(event) {
  // Leave trackpads, Shift+wheel and zoom gestures to Chromium.
  if (event.deltaX || !event.deltaY || event.ctrlKey || event.metaKey || event.altKey || event.shiftKey) return
  const strip = event.currentTarget
  if (strip.scrollWidth <= strip.clientWidth) return
  const step = event.deltaMode === WheelEvent.DOM_DELTA_LINE ? 16
    : event.deltaMode === WheelEvent.DOM_DELTA_PAGE ? strip.clientWidth : 1
  event.preventDefault()
  strip.scrollLeft += event.deltaY * step
}
watch([activeTab, page], async () => {
  await nextTick()
  document.querySelector('.tab-item.active')?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
})
const homeActive = computed(() => page.value === 'workspace' && !activeTab.value && !expanded.value && (!compactWorkspace.value || !copilot.value))
function openHome() { nav.value = 'servers'; reveal({id:''}) }
function openOverview(server) { if (!server) return; let tab = tabs.value.find(t => t.kind === 'overview' && t.server.id === server.id); if (!tab) { tab = { id: crypto.randomUUID(), kind: 'overview', server, title: '概览' }; tabs.value.push(tab); lastOverview = { id: tab.id, at: Date.now(), serverId: server.id } }; reveal(tab) }
const serversById = computed(() => new Map(servers.value.map(server => [server.id, server])))
function staleTab(tab) {
  if (!tab.server || tab.kind === 'overview') return false
  const current=serversById.value.get(tab.server.id)
  return tab.stale || !tab.server.connectionVersion || current?.connectionVersion !== tab.server.connectionVersion ||
    (tab.server.authorizationId||'')!==(current?.authorizationId||'')
}
watch(serversById, current => {
  // Once disconnected, a tab must never reopen itself, even if the original
  // connection settings are restored later.
  for (const tab of tabs.value) {
    if (!tab.server) continue
    if (staleTab(tab)) tab.stale = true
    else if (current.has(tab.server.id)) tab.server = { ...tab.server, name: current.get(tab.server.id).name }
  }
}, {flush:'sync'})
function openWatch({ groupId, history = false, notification } = {}) {
  let tab = tabs.value.find(t => t.kind === 'watch')
  if (!tab) {
    tabs.value.push({ id: crypto.randomUUID(), kind: 'watch', title: '定时巡检' })
    tab = tabs.value.at(-1)
  }
  tab.scope = { groupId, history, notification }
  reveal(tab)
}
function openInspection(groupId, start) {
  let tab = tabs.value.find(t => t.kind === 'inspection')
  if (!tab) {
    tab = { id: crypto.randomUUID(), kind: 'inspection', title: '分组巡检' }
    tabs.value.push(tab)
    tab = tabs.value.at(-1)
  }
  tab.scope = { groupId, start }
  reveal(tab)
}
function newTerminal(server, directory) { openTool('ssh', server, directory, true) }
function newFiles(server,directory) { openTool('files',server,directory,true) }
function openTool(kind, server = current.value, path, forceNew = false) {
  if (kind === 'overview') return openOverview(server)
  if (!server) return
  if (server.configStatus !== 'configured') { error.value = '请先补全服务器连接配置'; return }
  const eventFocus=kind==='bandwidth' && path?.seq ? path : null
  if(eventFocus) path=undefined
  let tab = !forceNew && tabs.value.find(t => t.kind === kind && t.eventFocus?.seq===eventFocus?.seq && t.server.id === server.id && !staleTab(t) && t.server.connectionVersion === server.connectionVersion)
  if (!tab) {
    const seq = ['ssh','files'].includes(kind) ? tabs.value.reduce((n,t) => t.kind === kind && t.server.id === server.id ? Math.max(n, t.seq || 1) : n, 0) + 1 : 0
    const title = eventFocus ? '告警复盘 #'+eventFocus.seq : toolKinds.find(t => t.kind === kind).title + (seq > 1 ? ' ' + seq : '')
    tab = { id: crypto.randomUUID(), kind, path, seq, server: JSON.parse(JSON.stringify(server)), title }
    tabs.value.push(tab)
  } else if (path) {
    tab.path = path
    tab.pathRequest = (tab.pathRequest || 0) + 1
  }
  if(kind==='bandwidth')tab.eventFocus=eventFocus
  reveal(tab)
}
function openTerminal(server) { if (server.configStatus === 'configured' && lastOverview?.serverId === server.id && Date.now() - lastOverview.at < 1000) closeTab(lastOverview.id); lastOverview = null; openTool('ssh', server) }
const filePanes = new Map()
const dirtyFiles = reactive(new Set())
const fileOperations = new Set()
function setFileOperation(id, active) {
  if (active) fileOperations.add(id)
  else fileOperations.delete(id)
}
function registerFilePane(id, pane) {
  if (pane) filePanes.set(id, pane)
  else filePanes.delete(id)
}
function setFileDirty(id, dirty) {
  if (dirty) dirtyFiles.add(id)
  else dirtyFiles.delete(id)
}
watch(() => dirtyFiles.size > 0, value => {
  api?.setFileEditorDirty?.(value).catch(e => { error.value = e.message })
}, { flush: 'sync' })
function closeTab(id) {
  const pane = filePanes.get(id)
  if (pane && !pane.canClose()) return
  setFileDirty(id, false)
  setFileOperation(id, false)
  const index = tabs.value.findIndex(t => t.id === id)
  tabs.value = tabs.value.filter(t => t.id !== id)
  if (activeTab.value === id) {
    const next = tabs.value[Math.max(0, index - 1)]
    activeTab.value = next?.id || ''
    selected.value = next?.server?.id || ''
  }
}
function migrationNotice(text) { savedNoticeFailed.value = false; savedNotice.value = text }
function dropPackage(event) { const file = [...(event.dataTransfer?.files || [])].find(f => f.name.toLowerCase().endsWith('.servers')); if (file) { event.preventDefault(); migration.value.openImport(file) } }
function useServerPrompt(prompt) { const server = current.value || chatServer.value; if (!server) { error.value = '请先在左侧选择要检查的服务器'; return }; ask({serverId:server.id,text:prompt.text}) }
async function ask(value) {
  if (value.fileDraft) {
    try {
      const id = crypto.randomUUID(), { model, effort } = cp.settings
      if (!model) throw new Error('请先启动 Codex 并加载模型，才能创建只读草稿')
      const settings = { model, effort, mode:'default', permissionMode:'readonly' }
      await api.saveCopilotSettings({ conversationId:id, settings, settingsVersion:0 })
      if (serversById.value.get(value.serverId)?.connectionVersion !== value.version) throw new Error('服务器连接已变化，请重新打开文件')
      sessions.value.unshift({ id, title:'文件分析', settings, serverId:value.serverId, fileVersion:value.version, draft:value.text, updatedAt:Date.now() })
      switchChat(id)
    } catch (e) { error.value = e.message; return }
  } else {
    if (chat.value?.serverId !== value.serverId || input.value.trim() || cp.attachments.length) newChat(value.serverId)
    input.value = value.text
  }
  copilot.value = true
}
function selectNav(value) {
  nav.value = value
  expanded.value = false
  sidebar.value = !overlayLayout.matches || ['servers', 'scheduler'].includes(value)
  if (compactWorkspace.value && ['history', 'settings', 'scheduler'].includes(value)) copilot.value = false
  if (value === 'history' || value === 'settings') {
    page.value = value
    perform(load)
  } else page.value = 'workspace'
}
function measure() {
  compactWorkspace.value = compactLayout.matches
  // A compact Copilot-only view still has room for an open server tree.
  // Keep its context menu reachable when switching back to a terminal.
  if (overlayLayout.matches && !(compactWorkspace.value && copilot.value && innerWidth >= 740)) {
    sidebar.value = false
  }
  // Keep the workspace mounted for its local and teleported dialogs. A width
  // change must not discard an incident draft or its in-flight service query.
  if (compactWorkspace.value && document.querySelector('.center-workspace dialog[open], dialog.incident[open], dialog.service-dialog[open], .center-workspace .service-board')) {
    copilot.value = false
    sidebar.value = false
  }
}
compactLayout.addEventListener('change', measure)
overlayLayout.addEventListener('change', measure)
function beforeUnload(event) {
  saveWorkspace()
  if (dirtyFiles.size || fileOperations.size || transferCenter.value?.busy) event.preventDefault()
}
window.addEventListener('beforeunload', beforeUnload)
let drag
function beginDrag(event, target) { event.preventDefault(); drag = { target, x: event.clientX, width: target === 'copilot' ? copilotWidth.value : sidebarWidth.value }; window.addEventListener('pointermove', moveDrag); window.addEventListener('pointerup', endDrag); document.body.classList.add('resizing') }
function changeWidth(target, value) { if (target === 'copilot') copilotWidth.value = Math.max(330, Math.min(value, innerWidth * .65)); else sidebarWidth.value = Math.max(180, Math.min(330, value)) }
function moveDrag(event) { if (drag) changeWidth(drag.target, drag.width + (event.clientX - drag.x) * (drag.target === 'copilot' ? -1 : 1)) }
function endDrag() { drag = null; window.removeEventListener('pointermove', moveDrag); window.removeEventListener('pointerup', endDrag); document.body.classList.remove('resizing') }
function keyResize(event, target) { if (['ArrowLeft', 'ArrowRight'].includes(event.key)) { event.preventDefault(); changeWidth(target, (target === 'copilot' ? copilotWidth.value : sidebarWidth.value) + (event.key === 'ArrowRight' ? 20 : -20) * (target === 'copilot' ? -1 : 1)) } }
</script>

<template>
<div @dragover.prevent @drop="dropPackage" class="desktop-shell" :class="{ 'copilot-expanded': expanded, 'copilot-open': copilot, 'window-inactive': !windowInfo.focused, 'window-maximized': windowInfo.maximized }" :style="{ '--sidebar-width': sidebarWidth + 'px', '--copilot-width': copilotWidth + 'px' }">
  <header class="app-header"><div class="brand"><img class="brand-logo" :src="logo" alt="" draggable="false" /><strong>NodeTern</strong><span class="brand-cn" lang="zh-CN">巡燕</span></div><div class="header-caption">服务器运维工作空间</div><div class="header-actions">
    <button class="theme-toggle" :aria-label="dark ? '切换至浅色' : '切换至深色'" :title="dark ? '切换至浅色' : '切换至深色'" @click="dark = !dark">
      <VeilIcon :icon="dark ? 'B118' : 'B119'" :size="18" />
    </button>
    <button v-if="watchLabel" class="watch-indicator" :class="{issue:watchState.stats.open || watchState.error}" :aria-label="'巡检提醒，'+watchLabel" :title="watchLabel" @click="openWatch({history:!!watchState.stats.unread})"><Bell :size="16"/>{{ watchState.stats.unread || watchState.stats.open || watchState.stats.invalid || '' }}</button><button aria-label="切换侧边栏" :aria-pressed="sidebar" @click="sidebar = !sidebar"><PanelLeft :size="17" /></button><button aria-label="切换 Copilot 面板" :aria-pressed="copilot" @click="copilot = !copilot; expanded = false"><PanelRight :size="17" /></button><span class="runtime-indicator"><span class="status-dot" :class="state" />{{ statusText }}</span></div><div class="window-controls" role="group" aria-label="窗口控制"><button aria-label="最小化窗口" title="最小化" @click="controlWindow('minimize')"><Minus :size="15" /></button><button :aria-label="windowInfo.maximized || windowInfo.fullscreen ? '还原窗口' : '最大化窗口'" :title="windowInfo.maximized || windowInfo.fullscreen ? '还原窗口' : '最大化'" @click="controlWindow('toggleMaximize')"><Copy v-if="windowInfo.maximized || windowInfo.fullscreen" :size="13" /><Square v-else :size="12" /></button><button class="window-close" aria-label="关闭窗口" title="关闭" @click="controlWindow('close')"><X :size="16" /></button></div></header>
  <div class="desktop-body">
    <nav class="activity-rail" aria-label="主导航">
      <button v-if="servers.length" :class="{ active: nav === 'servers' && homeActive && (!compactWorkspace || !sidebar) }" aria-label="运维首页" @click="openHome"><VeilIcon icon="B009" :size="21"/><span>总览</span></button>
      <button :class="{ active: nav === 'servers' && (!servers.length || !homeActive || (compactWorkspace && sidebar)) }" aria-label="运维工作台" @click="selectNav('servers')"><VeilIcon icon="B163" :size="21"/><span>服务器</span></button><button :class="{ active: nav === 'history' }" aria-label="操作记录" @click="selectNav('history')"><VeilIcon icon="B130" :size="21"/><span>记录</span></button><button :class="{active:nav==='scheduler'}" aria-label="定时任务" @click="selectNav('scheduler')"><VeilIcon icon="B128" :size="21"/><span>Scheduler</span></button><div class="rail-spacer" /><button aria-label="打开 Copilot" :class="{ active: copilot }" @click="copilot = !copilot; expanded = false"><VeilIcon icon="B077" :size="21"/><span>Copilot</span></button><button aria-label="运行时设置" :class="{ active: nav === 'settings' }" @click="selectNav('settings')"><VeilIcon icon="B120" :size="21"/><span>设置</span></button></nav>
    <aside v-show="sidebar && !expanded" class="asset-panel">
      <div class="panel-heading"><strong>{{ { scheduler:'Scheduler', servers: '服务器', tools: '工具', history: '操作记录', settings: '设置' }[nav] }}</strong><button aria-label="收起功能侧栏" @click="sidebar = false"><PanelLeft :size="15" /></button></div>
      <ServerSidebar v-if="nav === 'servers'" :servers="servers" :groups="groups" :selected="selected" @select="openOverview" @terminal="openTerminal" @new-terminal="newTerminal" @inspect="openInspection" @open="openTool" @edit="openEditor" @chat="server => newChat(server.id)" @migrate="ids => migration.openExport(ids)" @import="migration.openImport()" @changed="perform(load)" @error="error = $event" />
      <div v-else-if="nav==='scheduler'" class="schedule-list">
        <button class="panel-item" aria-label="定时巡检" @click="openWatch()"><AlarmClock :size="16"/>
          <span>定时巡检<small>{{ watchLabel || (watchState.plans.length ? watchState.plans.length + ' 个计划' : '后台检查与恢复通知') }}</small></span>
        </button>
        <button class="panel-item" @click="openSchedule()"><Plus :size="16"/>新建任务</button>
        <button class="panel-item" @click="perform(()=>api.pauseScheduler(!scheduleState.paused))">{{scheduleState.paused?'恢复任务和巡检调度':'暂停任务和巡检调度'}}</button>
        <p v-if="!scheduleState.tasks.length" class="tool-caption">暂无定时任务。可新建任务，或让 Copilot 帮你安排。</p>
        <button v-for="task in scheduleState.tasks" :key="task.id" class="panel-item" @click="openSchedule(task.id)">
          <Clock :size="14"/><span>{{task.name}}<small>{{task.needsReview?'待核对':task.enabled?'已启用':'已暂停'}}</small></span>
        </button>
        <template v-if="diagnosticRuns.length">
          <div class="section-label">只读诊断记录</div>
          <button v-for="run in diagnosticRuns" :key="run.id" class="panel-item" @click="openRun(run)">
            <ShieldCheck :size="15"/>
            <span>{{ run.diagnosticContext?.targets?.length || 0 }} 台 · {{ diagnosticStatus(run.status) }}
              <small>{{ new Date(run.createdAt).toLocaleString('zh-CN') }}</small></span>
          </button>
        </template>
      </div>
      <template v-else-if="nav === 'history'"><p class="tool-caption">最近 {{ history.length }} 条本地操作记录</p><button class="panel-item" @click="perform(load)"><RefreshCw :size="16" />刷新记录</button></template>
      <template v-else>
        <div class="settings-links">
          <button v-for="[id, label, icon] in settingsSections" :key="id" class="panel-item" @click="locateSetting(id)">
            <VeilIcon :icon="icon" :size="17"/>{{ label }}
          </button>
        </div>
        <p class="tool-caption">Codex {{ statusText }}</p><p class="tool-caption">{{ account?.email || '尚未登录' }}</p><p class="tool-caption">内置运行时随客户端启动。</p></template>
    </aside>
    <div v-if="sidebar && !expanded" class="splitter asset-splitter" role="separator" aria-label="调整功能侧栏宽度" aria-orientation="vertical" :aria-valuenow="sidebarWidth" tabindex="0" @pointerdown="beginDrag($event, 'sidebar')" @keydown="keyResize($event, 'sidebar')" />
    <main class="center-workspace" v-show="!expanded">
      <div v-show="tabs.length" class="tab-strip" role="tablist" aria-label="工具标签页" @wheel="scrollTabs"><div v-for="tab in tabs" :key="tab.id" class="tab-item" :class="{ active: activeTab === tab.id && page === 'workspace' }"><button role="tab" :aria-selected="activeTab === tab.id && page === 'workspace'" @click="reveal(tab)"><VeilIcon :icon="toolIcons[tab.kind] || 'B002'" :size="15" />{{ tab.title }}{{ tab.server ? ' · '+tab.server.name : '' }}{{ staleTab(tab) ? '（旧连接）' : '' }}{{ dirtyFiles.has(tab.id) ? ' *' : '' }}</button><button :aria-label="'关闭 ' + tab.title + (tab.server ? ' · '+tab.server.name : '')" @click="closeTab(tab.id)"><X :size="13" /></button></div></div>
      <div v-show="page === 'workspace'" class="workspace-stack">
        <OperationsHome v-if="servers.length" v-show="!activeTab" :active="homeActive" :servers="servers" :groups="groups" :snapshot="watchState" :monitor="serviceWatch" :service-request="serviceRequest" @service-seen="serviceRequest=null" @open="openTool" @inspect="openInspection" @watch="openWatch"/>
        <section v-else v-show="!activeTab" class="workspace-home first-host"><img :src="logo" alt="" /><h1>选择服务器，开始工作。</h1><p>单击打开概览，双击进入 SSH；右键直接打开文件和监控。</p><div class="home-secondary"><button class="primary" @click="openEditor()"><Plus :size="16"/>添加服务器</button><button @click="migration.openImport()"><Download :size="16"/>导入连接包</button></div></section>
      <template v-for="tab in tabs" :key="tab.id"><SchedulerPane v-if="tab.kind === 'schedule'" v-show="activeTab === tab.id" :task-id="tab.taskId" :snapshot="scheduleState" :servers="servers" :sessions="sessions" :models="cp.models" @changed="refreshSchedules" @open="openSchedule" @conversation="openRun"/><InspectionPane v-else-if="tab.kind === 'inspection'" :thresholds="thresholdsByConnection" v-show="activeTab === tab.id" :scope="tab.scope" :servers="servers" :groups="groups" :active="page === 'workspace' && activeTab === tab.id && !expanded && (!compactWorkspace || !copilot)" @overview="openOverview" @open="openTool" @watch="groupId => openWatch({groupId})"/>
        <InspectionWatchPane v-else-if="tab.kind === 'watch'" v-show="activeTab === tab.id" :scope="tab.scope" :snapshot="watchState" :servers="servers" :groups="groups" @open="openTool"/>
        <ServerOverview v-else-if="tab.kind === 'overview'" v-show="activeTab === tab.id" :server="servers.find(s => s.id === tab.server.id) || tab.server" :testing="testing" @open="openTool" @edit="openEditor" @test="checkConnection" @chat="server => newChat(server.id)" @migrate="server => migration.openExport([server.id])" /><div v-else-if="tab.kind !== 'files' && staleTab(tab)" v-show="activeTab === tab.id" class="pane-error" role="alert">服务器连接配置已变化，旧工具已停用。请核对目标后从服务器列表重新打开。</div><TerminalPane v-else-if="tab.kind === 'ssh'" :initial-directory="tab.path" @new-terminal="newTerminal" v-show="activeTab === tab.id" :server="tab.server" :active="page === 'workspace' && activeTab === tab.id && !expanded && (!compactWorkspace || !copilot)" /><FilesPane v-else-if="tab.kind === 'files'" v-show="activeTab === tab.id" :ref="pane => registerFilePane(tab.id, pane)" :server="tab.server" :initial-path="tab.path" :path-request="tab.pathRequest" :active="page==='workspace' && activeTab===tab.id && !expanded && (!compactWorkspace || !copilot)" :stale="staleTab(tab)" @dirty="setFileDirty(tab.id, $event)" @operation="setFileOperation(tab.id, $event)" @terminal="newTerminal" @new-files="newFiles" @transfers="transferCenter?.open()" @ask="ask" /><MonitorPane v-else :event-focus="tab.eventFocus" @clear-event="tab.eventFocus=null;tab.title=toolKinds.find(t=>t.kind==='bandwidth').title" :thresholds="thresholdsByConnection.get(tab.server.connectionVersion)" v-show="activeTab === tab.id" :server="tab.server" :active="page === 'workspace' && activeTab === tab.id && !expanded && (!compactWorkspace || !copilot)" @ask="ask" /></template></div>
      <section v-if="page === 'settings'" class="settings-page">
        <h1>运行时设置</h1><p>打开客户端时自动启动 Codex 并读取已有登录状态，关闭窗口后保留托盘运行；选择“退出 NodeTern”才会停止。</p>
        <div class="setting-row appearance" id="appearance">
          <div><h3>界面外观</h3><p>设置保存在本机，切换外观会保留当前标签和草稿。</p></div>
          <div class="setting-actions">
            <VeilSwitch label="深色模式" v-model="dark" />
            <VeilSwitch label="实色面板" v-model="solid" />
          </div>
        </div>
        <UpdateSettings :state="updateState" @action="updateAction"/>
        <div id="backup"><BackupCenter /></div>
        <RecoveryDrafts />
        <div class="setting-row" id="support"><div><h3>本机排障</h3><p>核对版本、组件状态和错误分类，选择是否保存诊断摘要。</p></div><SupportReport/></div>
        <div class="setting-row" id="startup"><div><h3>后台与启动</h3><p>关闭窗口收起到托盘。定时任务需要电脑开机且应用运行。</p><label><input type="checkbox" v-model="desktop.loginStartup" @change="saveDesktop"/>登录 Windows 后启动</label><label><input type="checkbox" v-model="desktop.startHidden" @change="saveDesktop"/>登录启动时隐藏窗口</label></div><button @click="perform(()=>api.quit())">退出 NodeTern</button></div><div class="setting-row" id="runtime"><div><h3>Codex runtime</h3><p>{{ runtimeVersion || '内置 codex-rs' }} · 本地 stdio 通信</p></div><div class="setting-actions"><span class="runtime-indicator"><span class="status-dot" :class="state" />{{ statusText }}</span><button v-if="state === 'ready'" :disabled="busy" @click="stop">停止运行时</button><button v-else class="primary" :disabled="!api || busy" @click="start">{{ busy ? '启动中…' : '启动运行时' }}</button></div></div>
        <p v-if="detail" class="runtime-detail">{{ detail }}</p>
        <div class="setting-row"><div><h3>ChatGPT 账号</h3><p>{{ account ? (account.email || '已登录') : loginPending ? '请在浏览器完成登录，随后回到这里。' : '使用 Codex 的登录流程连接账号。' }}</p></div><div class="setting-actions"><button class="icon-button" aria-label="刷新登录状态" :disabled="state !== 'ready' || busy" @click="perform(refreshAccount)"><RefreshCw :size="16" /></button><button :disabled="state !== 'ready' || busy || loginPending" @click="login">{{ account ? '重新登录' : loginPending ? '等待登录…' : '登录 ChatGPT' }}</button></div></div>
        <div class="setting-row"><div><h3>SSH 连接</h3><p>支持通用 SSH 命令执行：查询端口、进程、服务和日志，按任务执行配置操作并记录历史。窗口隐藏后连接保持；退出应用时关闭连接。</p></div><span class="tag">通用远程执行</span></div>
        <div class="setting-row"><div><h3>操作策略</h3><p>新会话默认逐次审批，已有会话保留原权限。单机会话跨服务器操作须单独确认。可在输入框调整下次 Agent 任务的权限。</p></div><ShieldCheck :size="20" /></div>
      </section>
      <ActivityHistory v-else-if="page==='history'" :rows="history" :servers="serversById" :busy="busy" @refresh="perform(load)"/>

    </main>
    <div v-if="copilot && !expanded" class="splitter copilot-splitter" role="separator" aria-label="调整 Copilot 宽度" aria-orientation="vertical" :aria-valuenow="copilotWidth" tabindex="0" @pointerdown="beginDrag($event, 'copilot')" @keydown="keyResize($event, 'copilot')" />
    <aside v-show="copilot" class="copilot-panel" :class="{ 'with-sessions': sessionList }" aria-label="Copilot 独立面板">
      <div class="copilot-chat"><div class="panel-heading"><Sparkles :size="20" /><strong>Copilot</strong><div class="panel-actions"><button aria-label="新建对话" @click="newChat()"><Plus :size="16" /></button><button aria-label="切换会话列表" :aria-pressed="sessionList" @click="sessionList = !sessionList"><List :size="16" /></button><button :aria-label="expanded ? '还原 Copilot' : '展开 Copilot'" @click="expanded = !expanded"><Minimize2 v-if="expanded" :size="15" /><Maximize2 v-else :size="15" /></button><button aria-label="收起 Copilot" @click="copilot = false; expanded = false"><X :size="16" /></button></div></div>
      <div class="chat-context"><VeilIcon icon="B163" :size="16"/><span>{{ chatServer?.name || '全局工作区' }}</span><code>{{ chatServer?.host || '跨服务器规划' }}</code><span v-if="running && runningConversation !== conversationId">其他会话执行中</span></div>
      <div v-if="error" class="error-banner" role="alert"><span>{{ error }}</span><button aria-label="关闭错误提示" @click="error = ''"><X :size="15" /></button></div><div v-if="savedNotice" class="save-banner" :class="{ failed: savedNoticeFailed }" role="status"><span>{{ savedNotice }}</span><button aria-label="关闭保存提示" @click="savedNotice = ''"><X :size="15" /></button></div>
      <div class="conversation" ref="feed" aria-live="polite" aria-label="运维对话"><div v-if="!visibleMessages.length" class="chat-welcome"><img :src="logo" alt="" class="chat-mark" /><h2>{{ chatServer ? '开始管理 ' + chatServer.name : '今天想检查什么？' }}</h2><p>描述目标，Copilot 会执行命令、检查结果并继续排查。</p><div class="chat-prompts"><button v-for="prompt in prompts" :key="prompt.title" @click="useServerPrompt(prompt)"><component :is="prompt.icon" :size="16" />{{ prompt.title }}<ArrowRight :size="14" /></button></div></div><div v-else class="messages"><article v-for="message in visibleMessages" :key="message.id" :class="message.role"><div class="message-author"><Sparkles v-if="message.role === 'assistant'" :size="16"/><Terminal v-else-if="message.role !== 'user'" :size="15" />{{ message.role === 'user' ? '你' : message.role === 'tool' ? '客户端工具' : 'Codex' }}</div><MarkdownMessage v-if="message.role === 'assistant'" :source="message.text" /><div v-else class="message-text">{{ message.text }}</div><div v-if="message.attachments?.length" class="message-attachments"><button v-for="file in message.attachments" :key="file.id" @click="cp.view(file, message.conversationId)">{{ file.name }}</button></div><small v-if="message.failed" class="form-error">{{ message.failure || '任务未成功，请检查运行记录' }}</small></article></div><div v-if="ownRun" class="working"><span class="status-dot starting" />{{ ownRun?.status==='queued'?'等待前面的任务完成…':approvals.length ? '等待操作审批' : 'Codex 正在处理…' }}</div></div>
      <div class="composer-area"><div v-if="cp.preferencesError" class="error-banner" role="alert">{{ cp.preferencesError }}<button @click="cp.refreshPreferences">重试读取权限</button></div><TaskState :state="cp.state" :running="running" :conversation-id="conversationId" @execute="executePlan" @answer="cp.answer"/><div v-for="approval in approvals" :key="approval.id" class="approval"><strong>{{ approval.params.cross?'跨服务器操作，需单独批准':'需要批准此操作' }}</strong><p v-if="approval.params.targetLabel">{{approval.params.targetLabel}} · {{approval.params.arguments?.purpose||approval.params.tool}}</p><p v-else-if="approval.params.arguments?.id">{{servers.find(s=>s.id===approval.params.arguments.id)?.name||approval.params.arguments.id}} · {{approval.params.arguments.purpose||approval.params.tool}}</p><pre>{{ approvalSummary(approval) }}</pre><div><button :disabled="submittingApprovals.has(approval.id)" @click="approve(approval, 'decline')">拒绝</button><button :disabled="submittingApprovals.has(approval.id)" @click="approve(approval, 'accept')">批准本次</button></div></div><div v-if="state !== 'ready' || !account" class="connect-hint"><span>{{ state === 'starting' ? '正在启动 Codex…' : state !== 'ready' ? 'Codex 已停止' : '登录后开始对话' }}</span><button v-if="state !== 'ready' && state !== 'starting'" :disabled="busy" @click="start">启动</button><button v-else-if="state === 'ready' && !account" :disabled="busy || loginPending" @click="login">登录 ChatGPT</button></div><form class="composer" @submit.prevent="send" @dragover.prevent @drop.stop="cp.drop" @paste="cp.paste"><div v-if="cp.attachments.length" class="attachment-chips"><div v-for="file in cp.attachments" :key="file.id"><button type="button" :title="file.name" @click="cp.view(file)">{{ file.name }}</button><button type="button" :disabled="running" :aria-label="'移除附件 ' + file.name" @click="cp.remove(file.id)"><X :size="12"/></button></div></div><textarea v-model="input" aria-label="发送给 Codex 的任务" placeholder="描述你想完成的运维工作…" rows="3" maxlength="30000" @keydown.enter.exact.prevent="send" /><div class="composer-footer"><ComposerOptions :settings="cp.settings" :models="cp.models" :modes="cp.modes" :loading="cp.loading" :saving="cp.saving || !cp.settingsReady" :attaching="cp.attaching" :error="cp.catalogError" @settings="cp.changeSettings" @refresh="cp.catalog(true)" @attach="cp.add()"/><button v-if="ownRun" type="button" class="stop-button" @click="perform(() => api.cancelRun(ownRun.id))"><Square :size="13" />{{ownRun.status==='queued'?'取消排队':'停止任务'}}</button><button v-else type="submit" class="send-button" aria-label="发送任务" :disabled="!api || (!input.trim() && !cp.attachments.length) || state !== 'ready' || !account || busy || submitting || cp.attaching || cp.saving || !cp.settingsReady || !cp.model"><ArrowUp :size="18" /></button></div></form><div class="composer-note"><span>{{ !cp.settingsReady && !cp.preferencesError ? '正在核对会话权限…' : cp.loading ? '正在获取模型…' : cp.catalogError ? '模型列表加载失败，点击模型图标重试' : 'Enter 发送 · Shift + Enter 换行' }}</span><span>{{ account ? '已登录' : '等待登录' }}</span></div></div>
      </div><aside v-show="sessionList" class="session-panel" aria-label="会话列表"><div class="panel-heading"><strong>会话</strong><button aria-label="收起会话列表" @click="sessionList = false"><PanelRight :size="15" /></button></div><button class="panel-item" @click="newChat()"><Plus :size="16" />新对话</button><label class="search"><Search :size="14" /><input v-model="sessionQuery" placeholder="搜索会话" aria-label="搜索会话" /></label><div class="session-items"><button v-for="session in filteredSessions" :key="session.id" class="session-row" :class="{ active: session.id === conversationId }" @click="switchChat(session.id)"><strong>{{ session.title }}</strong><span>{{ servers.find(s => s.id === session.serverId)?.name || '全局工作区' }}</span><small>{{ new Date(session.updatedAt).toLocaleDateString('zh-CN') }}{{ running && runningConversation === session.id ? ' · 执行中' : '' }}</small></button></div></aside>
    </aside>
  </div>
  <div v-if="error && !copilot" class="global-error" role="alert">{{ error }}<button @click="error = ''">关闭</button></div>
  <div v-if="savedNotice && !copilot" class="global-notice" role="status">{{ savedNotice }}<button aria-label="关闭保存提示" @click="savedNotice = ''">关闭</button></div>
  <footer class="statusbar"><span><span class="status-dot" :class="state" />{{ state === 'ready' ? 'Runtime ready' : statusText }}</span><span>{{ servers.length }} 台服务器<span class="divider" />{{ tabs.length }} 个标签页<span class="divider" />v{{ updateState.version }}</span><button @click="selectNav('scheduler')"><VeilIcon icon="B128" :size="14"/>{{scheduleState.paused?'调度已暂停':scheduleState.current?'任务执行中':'Scheduler 就绪'}}</button><TransferCenter ref="transferCenter"/><button class="update-status" :class="{highlight:['available','ready','waiting'].includes(updateState.phase)}" :title="updateLabel" aria-label="软件更新" @click="showUpdates()"><Download :size="14"/><span>{{updateLabel}}</span></button><QuotaStatus :value="cp.limits" :error="cp.limitsError" :updated="cp.limitsAt" :loading="cp.limitsLoading" :plan="account?.planType" @refresh="cp.refreshLimits"/></footer>
    <dialog class="server-editor" ref="editor" @cancel.prevent="closeEditor">
      <form @submit.prevent="save">
        <div class="dialog-header"><h2>{{ form.id ? '编辑服务器' : '添加服务器' }}</h2><button type="button" aria-label="关闭服务器表单" @click="closeEditor"><X :size="18" /></button></div>
        <p>名称和地址即可保存草稿，其余信息可稍后让 Agent 补全。保存不会自动连接。</p>
        <label>服务器名称<input v-model="form.name" required maxlength="80" placeholder="例如：香港生产节点" /></label>
        <label>主机地址<input v-model="form.host" required maxlength="253" placeholder="IP 地址或域名" /></label>
        <div class="form-columns"><label>SSH 用户<input v-model="form.user" maxlength="64" placeholder="待补全" /></label><label>端口<input v-model.number="form.port" type="number" min="1" max="65535" required /></label></div>
        <label>认证方式<select v-model="form.authType" aria-label="认证方式"><option value="unspecified">待补全</option><option value="privateKey">私钥文件</option><option value="sshAgent">SSH Agent</option></select></label>
        <div v-if="form.authType === 'privateKey'" class="key-field"><label>私钥文件路径<input v-model="form.privateKeyPath" placeholder="粘贴已有私钥完整路径，或选择文件" /></label><button type="button" :disabled="busy" @click="selectKey">选择私钥文件</button><small>Agent 已知路径时会直接绑定，无需重复选择。不向模型发送私钥内容。</small></div>
        <label>分组<select v-model="form.groupId" aria-label="分组"><option value="">未分组</option><option v-for="group in groups" :key="group.id" :value="group.id">{{ group.name }}</option></select></label>
        <label>用途与备注<textarea v-model="form.notes" rows="3" maxlength="2000" placeholder="运行的项目、环境与注意事项。请勿填写密码。" /></label>
        <p v-if="error" class="form-error" role="alert">{{ error }}</p>
        <div class="dialog-actions"><button type="button" @click="closeEditor">取消</button><button type="submit" class="primary" :disabled="busy">{{ busy ? '保存中…' : '保存服务器' }}</button></div>
      </form>
    </dialog>

<dialog ref="attachmentDialog" class="attachment-preview" aria-label="附件预览" @cancel.prevent="cp.preview=null"><template v-if="cp.preview"><div class="dialog-header"><h2>{{ cp.preview.name }}</h2><button aria-label="关闭附件预览" @click="cp.preview=null"><X :size="18"/></button></div><img v-if="cp.preview.kind==='image'" :src="cp.preview.url" :alt="cp.preview.name"/><pre v-else>{{ cp.preview.text }}</pre><small v-if="cp.preview.truncated">预览前 64 KiB</small></template></dialog>
<DiagnosticReview v-if="diagnosticRecord" :draft="diagnosticRecord" :initial-run="diagnosticRun" @close="diagnosticRun=null" />
<MigrationDialog ref="migration" :servers="servers" @changed="perform(load)" @notice="migrationNotice" />
</div>
</template>
