<script setup>
import { ref, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import { ClipboardPaste, Copy, Search, ChevronDown, ChevronUp, X, Plus } from 'lucide-vue-next'
import { Terminal } from '@xterm/xterm'
import { dark } from '../appearance.js'

// xterm paints its own opaque buffer. Theme changes must not recreate the PTY.
function consoleTheme() {
  return dark.value
    ? { background: '#0d1e36', foreground: '#e3edff', cursor: '#67f3e2', selectionBackground: '#275678' }
    : { background: '#f6faff', foreground: '#15223a', cursor: '#00686d', selectionBackground: '#b6dee9',
        black:'#101c31', red:'#b42a47', green:'#067253', yellow:'#855600', blue:'#215abc', magenta:'#7a41ae', cyan:'#006775', white:'#526887',
        brightBlack:'#526889', brightRed:'#b12642', brightGreen:'#006747', brightYellow:'#885300', brightBlue:'#215cce', brightMagenta:'#753da6', brightCyan:'#006977', brightWhite:'#384f6d' }
}
watch(dark, () => {
  if (!terminal || disposed) return
  terminal.options.theme = consoleTheme()
  if (term.value && search) find(false, true)
})
import { FitAddon } from '@xterm/addon-fit'
import { SearchAddon } from '@xterm/addon-search'
import { openingBuffer } from '../lib/terminal-events.mjs'
import { cdDraft } from '../lib/file-workspace.mjs'
import '@xterm/xterm/css/xterm.css'
const props = defineProps({ server: Object, active: Boolean, initialDirectory: String })
const emit = defineEmits(['new-terminal'])
const searchOpen = ref(false), term = ref(''), searchBox = ref(null), matches = ref('')
const pasteDialog = ref(null), review = ref(null), startupNotice = ref('')
let search, mailbox, connectedBefore = false, offeredDirectory = false
const host = ref(null), status = ref('未连接'), error = ref(''), connecting = ref(false)
const hasSelection = ref(false), copyFeedback = ref(''), pasteFeedback = ref('')
let terminal, fit, observer, id, unsubscribe, disposed = false, generation = 0
let feedbackTimer, pasteContext = 0, pasting = false

function showFeedback(target, message) {
  if (disposed) return
  clearTimeout(feedbackTimer)
  copyFeedback.value = pasteFeedback.value = ''
  target.value = message
  feedbackTimer = setTimeout(() => { target.value = '' }, 1800)
}
async function copySelection() {
  const text = terminal.getSelection()
  if (!text) return showFeedback(copyFeedback, '未选文字')
  try {
    await window.servers.copyText(text)
    showFeedback(copyFeedback, '已复制')
  } catch {
    showFeedback(copyFeedback, '复制失败')
  }
}
function cancelPendingPaste() { pasteContext++ }
async function pasteText(text) {
  if (disposed || !props.active || !id || connecting.value) return
  terminal.focus()
  const session = id, attempt = generation, context = pasteContext
  // A clipboard read may finish after switching tabs or reconnecting.
  const current = () => !disposed && props.active && id === session && generation === attempt &&
    context === pasteContext && document.activeElement === terminal.textarea
  try {
    text ??= await navigator.clipboard.readText()
    if (!current()) return
    if (!text) return showFeedback(pasteFeedback, '没有文本')
    if (text.length > 65536) return showFeedback(pasteFeedback, '粘贴失败')
    if (/[\x00-\x1f\x7f-\x9f]/.test(text)) {
      review.value = { session, attempt, text, lines:text.split(/\r\n?|\n/).length, trailing:/[\r\n]$/.test(text) }
      await nextTick()
      if (current() && review.value) pasteDialog.value.showModal()
      else review.value = null
    } else insertText(text)
  } catch {
    if (current()) showFeedback(pasteFeedback, '粘贴失败')
  }
}
function insertText(text) {
  // xterm normalizes line endings, honors bracketed paste and emits onData synchronously.
  pasting = true
  try { terminal.paste(text) } finally { pasting = false }
}
function finishPaste(confirm) {
  const value = review.value
  review.value = null
  pasteDialog.value?.close()
  if (!value || disposed || value.attempt !== generation || value.session !== id || !props.active) return
  terminal.focus()
  if (confirm === true) insertText(value.text)
}
function pastePreview(text) {
  return text.slice(0, 3000).replace(/\r\n?/g, '\n').replace(/[\x00-\x09\x0b-\x1f\x7f-\x9f]/g,
    ch => '\\x' + ch.charCodeAt(0).toString(16).padStart(2, '0')) + (text.length > 3000 ? '\n… 仅预览前 3000 字' : '')
}
async function sendInput(data) {
  if (!id) return
  const session = id, isPaste = pasting
  try {
    await window.servers.terminalInput(session, data)
    if (isPaste && session === id) showFeedback(pasteFeedback, '已粘贴')
  } catch (e) {
    if (disposed || session !== id) return
    if (isPaste) showFeedback(pasteFeedback, '粘贴失败')
    error.value = e.message
  }
}
function handleClipboardKey(e) {
  if (e.type !== 'keydown' || e.altKey || e.metaKey || e.isComposing) return true
  if (e.ctrlKey && e.shiftKey && e.code === 'KeyF') {
    e.preventDefault()
    e.stopPropagation()
    if (!e.repeat) void showSearch()
    return false
  }
  // Leave Ctrl+C to the remote terminal when nothing is selected.
  const copy = e.ctrlKey && (
    ((e.code === 'KeyC' || e.key.toLowerCase() === 'c') && (e.shiftKey || terminal.hasSelection())) ||
    (e.key === 'Insert' && !e.shiftKey)
  )
  const paste = (e.ctrlKey && (e.code === 'KeyV' || e.key.toLowerCase() === 'v')) ||
    (!e.ctrlKey && e.shiftKey && e.key === 'Insert')
  if (!copy && !paste) return true
  e.preventDefault()
  e.stopPropagation()
  if (!e.repeat) {
    if (paste) void pasteText()
    else void copySelection()
  }
  return false
}
function onRightClick(e) {
  if (e.button !== 2 || (terminal.modes.mouseTrackingMode !== 'none' && !e.shiftKey)) return
  e.preventDefault()
  e.stopPropagation()
  if (terminal.hasSelection()) void copySelection()
  else void pasteText()
}

async function showSearch() {
  searchOpen.value = true
  await nextTick()
  searchBox.value?.focus()
  searchBox.value?.select()
}
function closeSearch() {
  searchOpen.value = false
  search.clearDecorations()
  terminal.clearSelection()
  terminal.focus()
}
function find(backward = false, incremental = false) {
  if (!term.value) { search.clearDecorations(); terminal.clearSelection(); matches.value = ''; return }
  const options = { incremental, decorations: dark.value ? {
    matchBackground:'#433926', matchOverviewRuler:'#e7b85d', activeMatchBackground:'#174451',
    activeMatchBorder:'#49cddd', activeMatchColorOverviewRuler:'#49cddd'
  } : {
    matchBackground:'#ffebbd', matchOverviewRuler:'#935413', activeMatchBackground:'#b1ede1',
    activeMatchBorder:'#00686d', activeMatchColorOverviewRuler:'#00686d'
  } }
  const found = backward ? search.findPrevious(term.value, options) : search.findNext(term.value, options)
  if (!found) matches.value = '无匹配'
}
function event(e) {
  if (e.method !== 'workbench/event') return
  const p = e.params
  if (mailbox) { mailbox.push(p); return }
  if (!id || p.id !== id) return
  if (p.type === 'data') terminal.write(p.data)
  if (p.type === 'closed') {
    status.value = '已断开'
    id = null
    finishPaste(false)
  }
  if (p.type === 'error') error.value = p.message
}
function resize() {
  if (!props.active || !terminal || !host.value?.clientWidth) return
  fit.fit()
  const session = id
  if (session) window.servers.terminalResize(session, terminal.cols, terminal.rows).catch(e => {
    if (id === session) error.value = e.message
  })
}
async function connect() {
  if (connecting.value || disposed) return
  const attempt = ++generation, previous = id
  const early = mailbox = openingBuffer(crypto.randomUUID())
  id = null
  connecting.value = true
  status.value = '正在连接'
  error.value = startupNotice.value = ''
  finishPaste(false)
  try {
    if (previous) await window.servers.closeTool(previous)
    if (disposed || attempt !== generation) return
    resize()
    const result = await window.servers.openTool({
      serverId: props.server.id, kind: 'ssh', cols: terminal.cols, rows: terminal.rows,
      connectionVersion: props.server.connectionVersion, requestId:early.requestId
    })
    if (disposed || attempt !== generation) { await window.servers.closeTool(result.id); return }
    const packet = early.take(result.id)
    mailbox = null
    if (connectedBefore) {
      // Return to the main buffer and reset mouse/paste modes, keeping scrollback.
      terminal.write('\x18\x1b[?1049l\x1b[?1000;1002;1003;1006;2004l\x1b[!p\x1b[0m\r\n\x1b[36m── 重新连接 · ' + new Date().toLocaleString() + ' ──\x1b[0m\r\n')
    }
    connectedBefore = true
    if (packet.truncated) startupNotice.value = '连接时输出超过 1 MiB，部分首屏已截断'
    if (packet.data) terminal.write(packet.data)
    if (packet.error) error.value = packet.error
    if (packet.closed) { status.value = '已断开'; return }
    id = result.id
    status.value = '已连接'
    resize()
    if (props.active) terminal.focus()
    if (props.initialDirectory && !offeredDirectory && props.active) {
      offeredDirectory = true
      try {
        terminal.paste(cdDraft(props.initialDirectory))
        startupNotice.value = '已预填切换目录命令，核对后按回车执行'
      } catch (e) { error.value = e.message }
    }
  } catch (e) {
    if (disposed || attempt !== generation) return
    status.value = '连接失败'
    error.value = e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '')
  } finally {
    if (attempt === generation) { connecting.value = false; mailbox = null }
  }
}
async function disconnect() {
  generation++
  const previous = id, requestId = mailbox?.requestId
  mailbox = null
  id = null
  connecting.value = false
  status.value = '已断开'
  finishPaste(false)
  if (requestId) await window.servers.cancelOpen(requestId)
  if (previous) await window.servers.closeTool(previous)
}
onMounted(() => {
  terminal = new Terminal({ allowProposedApi:true, cursorBlink: true, fontFamily: 'Cascadia Code, Consolas, monospace', fontSize: 13, scrollback: 3000, theme: consoleTheme() })
  fit = new FitAddon(); terminal.loadAddon(fit); terminal.open(host.value)
  search = new SearchAddon({ highlightLimit:1000 })
  terminal.loadAddon(search)
  search.onDidChangeResults(({ resultIndex, resultCount }) => {
    matches.value = resultIndex < 0 ? (resultCount ? '匹配较多' : '无匹配') : (resultIndex + 1) + ' / ' + resultCount
  })
  terminal.onSelectionChange(() => {
    hasSelection.value = terminal.hasSelection()
    copyFeedback.value = ''
  })
  terminal.attachCustomKeyEventHandler(handleClipboardKey)
  terminal.onData(sendInput)
  unsubscribe = window.servers.onEvent(event); observer = new ResizeObserver(resize); observer.observe(host.value)
  connect()
})
watch(() => props.active, async active => {
  if (!active) { cancelPendingPaste(); finishPaste(false); return }
  await nextTick()
  if (disposed || !props.active) return
  resize()
  terminal.focus()
})
onBeforeUnmount(() => {
  disposed = true
  generation++
  clearTimeout(feedbackTimer)
  observer?.disconnect()
  unsubscribe?.()
  void disconnect().catch(() => {})
  terminal?.dispose()
})
</script>
<template>
  <section class="tool-pane terminal-pane">
    <div class="tool-toolbar">
      <code :title="server.name">{{ server.user }}@{{ server.host }}:{{ server.port }}</code>
      <span class="tool-status">{{ status }}</span>
      <button type="button" class="terminal-copy" aria-label="复制选区" aria-keyshortcuts="Control+C Control+Shift+C Control+Insert"
        title="选中文字后按 Ctrl+C、Ctrl+Shift+C、Ctrl+Insert 或右键复制。未选中时 Ctrl+C 仍可中断命令。"
        :disabled="!hasSelection" @mousedown.prevent @click="copySelection">
        <Copy :size="13" /><span role="status">{{ copyFeedback || '复制选区' }}</span>
      </button>
      <button type="button" class="terminal-paste" aria-label="粘贴" aria-keyshortcuts="Control+V Control+Shift+V Shift+Insert"
        title="按 Ctrl+V、Ctrl+Shift+V 或 Shift+Insert 粘贴。未选中文字时也可右键粘贴。"
        :disabled="connecting || status !== '已连接'" @mousedown.prevent @click="pasteText()">
        <ClipboardPaste :size="13" /><span role="status">{{ pasteFeedback || '粘贴' }}</span>
      </button>
      <button aria-label="查找终端内容" title="查找 (Ctrl+Shift+F)" aria-keyshortcuts="Control+Shift+F" @click="showSearch"><Search :size="14"/></button>
      <button aria-label="新建终端" title="为此服务器新建独立终端" @click="emit('new-terminal',server)"><Plus :size="14"/>新建终端</button>
      <button v-if="!connecting" @click="connect">重新连接</button>
      <button :disabled="!connecting && status !== '已连接'" @click="disconnect">{{ connecting ? '取消连接' : '断开' }}</button>
    </div>
    <div v-if="searchOpen" class="tool-toolbar terminal-find" @keydown.esc.stop.prevent="closeSearch">
      <input ref="searchBox" v-model="term" type="search" aria-label="查找关键字" placeholder="查找终端输出" maxlength="200"
        @input="find(false,true)" @keydown.enter.stop.prevent="find($event.shiftKey)"/>
      <span role="status">{{ matches }}</span>
      <button aria-label="上一处" :disabled="!term" @click="find(true)"><ChevronUp :size="14"/></button>
      <button aria-label="下一处" :disabled="!term" @click="find()"><ChevronDown :size="14"/></button>
      <button aria-label="关闭查找" @click="closeSearch"><X :size="14"/></button>
    </div>
    <div v-if="startupNotice" class="terminal-notice" role="status">{{ startupNotice }} <button aria-label="关闭提示" @click="startupNotice=''"><X :size="13"/></button></div>
    <p v-if="error" class="pane-error" role="alert">{{ error }}</p>
    <div class="terminal-host" ref="host" aria-label="SSH 交互终端" @contextmenu.capture="onRightClick" @focusout="cancelPendingPaste"
      @paste.capture.prevent.stop="pasteText($event.clipboardData?.getData('text/plain') || '')" />
    <dialog ref="pasteDialog" class="paste-dialog" aria-label="确认粘贴" @cancel.prevent="finishPaste(false)">
      <template v-if="review">
        <h2>确认粘贴到 SSH 终端</h2>
        <code>{{ server.user }}@{{server.host}}:{{server.port}}</code>
        <p>内容含换行或控制字符，可能立即执行命令。</p>
        <p>{{ review.lines }} 行 · {{ review.text.length }} 个字符{{ review.trailing ? ' · 末尾有换行' : '' }}</p>
        <details><summary>预览粘贴内容</summary><pre>{{ pastePreview(review.text) }}</pre></details>
        <div class="dialog-actions">
          <button autofocus @click="finishPaste(false)">取消</button>
          <button class="primary" @click="finishPaste(true)">确认粘贴</button>
        </div>
      </template>
    </dialog>
  </section>
</template>

<style scoped>
.terminal-copy span, .terminal-paste span { min-width: 4em; }
.terminal-pane .tool-toolbar { gap:6px; }
.terminal-pane .tool-toolbar button,.terminal-notice button { padding:5px 7px; gap:5px; min-width:28px; min-height:28px; }
.terminal-find input { flex:1; min-width:80px; padding:6px 8px; }
.terminal-find span,.terminal-notice { font-size:12px; color:var(--secondary); }
.terminal-notice { display:flex; gap:8px; align-items:center; justify-content:space-between; padding:4px 12px; }
.paste-dialog { overflow-wrap:anywhere; }
.paste-dialog code,.paste-dialog p { display:block; margin:10px 0; }
.paste-dialog p:first-of-type { color:var(--warning); }
.paste-dialog summary { cursor:pointer; min-height:28px; }
.paste-dialog pre { white-space:pre-wrap; overflow:auto; padding:10px; background:var(--canvas); max-height:30vh; }
</style>
