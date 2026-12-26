<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ShieldCheck, X, Send, Square, Copy } from 'lucide-vue-next'
import MarkdownMessage from './MarkdownMessage.vue'

const props = defineProps({ draft: { type: Object, required: true }, initialRun: Object })
const emit = defineEmits(['close', 'submitted'])
const dialog = ref(null), sending = ref(false), error = ref(''), run = ref(props.initialRun || null), copied = ref(false)
const now = ref(Math.floor(Date.now() / 1000))
const expired = computed(() => now.value > props.draft.expires)
const active = computed(() => ['queued', 'running', 'waiting'].includes(run.value?.status))
const labels = { queued: '已排队', running: '正在分析', waiting: '等待中', interrupted: '已停止', cancelled: '已取消', completed: '诊断完成', failed: '诊断失败' }
const clean = e => e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '')
let unsubscribe, timer, copyTimer, request = 0
async function refresh() {
  if (!run.value) return
  const seq = ++request
  try {
    const snapshot = await window.servers.schedulerSnapshot()
    const row = snapshot.runs.find(item => item.id === run.value.id)
    if (seq === request && row) {
      run.value = row
      emit('submitted', row)
    }
  } catch (e) { error.value = clean(e) }
}
async function send() {
  if (sending.value || expired.value || run.value) return
  sending.value = true
  error.value = ''
  try {
    const result = await window.servers.diagnose(props.draft.token)
    run.value = { id: result.runId, status: 'queued' }
    emit('submitted', run.value)
    await refresh()
  } catch (e) { error.value = clean(e) }
  finally { sending.value = false }
}
async function stop() {
  try { await window.servers.cancelRun(run.value.id); await refresh() }
  catch (e) { error.value = clean(e) }
}
async function copy() {
  try {
    await window.servers.copyText(run.value?.result || props.draft.text)
    copied.value = true
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false }, 1600)
  }
  catch (e) { error.value = clean(e) }
}
function close() { if (!sending.value) emit('close') }
onMounted(() => {
  dialog.value.showModal()
  if (active.value) void refresh()
  timer = setInterval(() => { now.value = Math.floor(Date.now() / 1000) }, 1000)
  unsubscribe = window.servers.onEvent(e => {
    if (e.method === 'scheduler/changed') void refresh()
    if (e.method === 'inspection/invalidated' && !run.value) {
      clearInterval(timer)
      now.value = props.draft.expires + 1
    }
  })
})
onBeforeUnmount(() => { clearInterval(timer); clearTimeout(copyTimer); unsubscribe?.(); dialog.value?.close() })
</script>
<template>
  <Teleport to="body">
    <dialog ref="dialog" class="diagnosis" aria-labelledby="diagnosis-heading" @cancel.prevent="close">
      <header><ShieldCheck :size="18"/><h2 id="diagnosis-heading">{{ run ? 'AI 只读诊断' : '只读诊断预览' }}</h2>
        <button aria-label="关闭诊断" :disabled="sending" @click="close"><X :size="16"/></button>
      </header>
      <div class="diagnosis-body">
        <details :open="draft.targets.length <= 3">
          <summary>本地目标对照 · {{ draft.targets.length }} 台<span v-if="draft.entity"> · 网卡 {{ draft.entity }}</span></summary>
          <div v-for="(target,i) in draft.targets" :key="target.id" class="mapping">
            <code>#{{ i + 1 }}</code> {{ target.name }} <code v-if="target.host">{{ target.host }}:{{ target.port }}</code>
          </div>
        </details>
        <p v-if="initialRun?.createdAt" class="scope">本地记录 · {{ new Date(initialRun.createdAt).toLocaleString('zh-CN') }} · 仅供复核，无法重复发送。</p>
        <p v-else class="scope">只将下方摘要作为诊断内容。目标名称、地址、认证信息和原始日志留在本地。诊断不会连接服务器或执行修复。</p>
        <details v-if="run"><summary>已确认的摘要</summary><pre>{{ draft.text }}</pre></details>
        <pre v-else tabindex="0" aria-label="待发送的诊断摘要">{{ draft.text }}</pre>
        <template v-if="run">
          <h3 role="status">{{ labels[run.status] || run.status }}</h3>
          <MarkdownMessage v-if="run.result" :source="run.result"/>
          <p v-if="active" class="scope">关闭窗口后任务仍会继续，可在 Scheduler 的只读诊断记录中查看。</p>
        </template>
        <p v-if="error || run?.error" role="alert" class="problem">{{ error || run.error }}</p>
        <p v-if="!run && expired" role="alert" class="problem">摘要已过期。请关闭后重新检查数据。</p>
      </div>
      <footer>
        <button @click="copy"><Copy :size="14"/>{{ copied ? '已复制' : run?.result ? '复制结果' : '复制摘要' }}</button>
        <span v-if="!run && !expired" class="time-left">摘要有效期剩余 {{ draft.expires - now }} 秒</span>
        <button :disabled="sending" @click="close">{{ run ? '关闭' : '取消' }}</button>
        <button v-if="!run" class="primary" :disabled="sending || expired" @click="send"><Send :size="14"/>{{ sending ? '提交中…' : '确认发送只读诊断' }}</button>
        <button v-if="active" @click="stop"><Square :size="13"/>停止诊断</button>
      </footer>
    </dialog>
  </Teleport>
</template>
<style scoped>
.diagnosis { width: 700px; padding: 0; background: var(--surface); }
.diagnosis[open] { display: flex; flex-direction: column; }
header, footer { display: flex; align-items: center; gap: 10px; padding: 13px 18px; background: var(--raised); flex-wrap: wrap; }
header { border-bottom: 1px solid var(--line); }
header > svg { color: var(--accent); }
h2 { font-size: 16px; }
header button { margin-left: auto; background: transparent; border: 0; padding: 6px; }
footer { border-top: 1px solid var(--line); justify-content: end; }
footer button:first-child { margin-right: auto; }
.diagnosis-body { padding: 16px 20px; overflow: auto; line-height: 1.7; overflow-wrap: anywhere; }
summary { cursor: pointer; min-height: 28px; }
.mapping { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.time-left { font-variant-numeric:tabular-nums; }
.mapping code, .scope, .time-left { color: var(--muted); font-size: 12px; }
.scope, h3, .problem { margin: 12px 0; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; background: var(--canvas); padding: 12px; font: 12px/1.8 'Cascadia Code', Consolas, monospace; user-select: text; }
.problem { color: var(--warning); }
</style>
