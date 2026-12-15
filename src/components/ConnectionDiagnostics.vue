<script setup>
import { ref, watch, onBeforeUnmount } from 'vue'
import { Activity, CheckCircle2, CircleAlert, Clock3, LoaderCircle } from 'lucide-vue-next'

const props = defineProps({ server:Object })
const parts = [
  { kind:'basic', title:'基础 SSH', detail:'系统 OpenSSH 认证与固定只读检查' },
  { kind:'ssh', title:'交互终端', detail:'检查 SSH 连接、PTY 和 Shell' },
  { kind:'files', title:'文件管理', detail:'建立 SFTP 并解析主目录' }
]
const dialog = ref(null), results = ref({}), running = ref(''), error = ref('')
let requestId
function cancel() {
  const previous = requestId
  requestId = null
  if (running.value) results.value[running.value] = { status:'stopped', message:'已取消' }
  running.value = ''
  if (previous) window.servers.cancelConnectionCheck(previous).catch(() => {})
}
watch(() => props.server.connectionVersion, () => { cancel(); dialog.value?.close(); results.value = {} })
onBeforeUnmount(cancel)
async function start() {
  if (running.value) return
  const token = requestId = crypto.randomUUID()
  const { id:serverId, connectionVersion } = props.server
  error.value = ''
  results.value = {}
  try {
    for (const { kind } of parts) {
      running.value = kind
      const result = await window.servers.checkConnectionPart({ requestId:token, serverId, connectionVersion, kind })
      if (token !== requestId) return
      results.value[kind] = result
    }
  } catch (e) { if (token === requestId) error.value = e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '') }
  finally { if (token === requestId) { running.value = ''; requestId = null } }
}
</script>
<template>
  <button :disabled="server.configStatus !== 'configured'" @click="dialog.showModal()"><Activity :size="15"/>分项诊断</button>
  <dialog ref="dialog" aria-label="SSH 连接诊断" @cancel="cancel">
    <h2>SSH 连接诊断</h2>
    <code>{{server.user}}@{{server.host}}:{{server.port}}</code>
    <p>使用已配置的凭据依次建立三个短连接。保留主机指纹核验，检查完成即断开，不影响已有会话。</p>
    <div v-for="item in parts" :key="item.kind" class="part" role="status">
      <LoaderCircle v-if="running===item.kind" :size="16"/>
      <CheckCircle2 v-else-if="results[item.kind]?.status==='passed'" :size="16" class="pass"/>
      <CircleAlert v-else-if="results[item.kind]?.status==='failed'" :size="16" class="warn"/>
      <Clock3 v-else :size="16"/>
      <strong>{{ item.title }}</strong>
      <span>{{ running===item.kind ? '检查中…' : results[item.kind]?.message || item.detail }}</span>
      <small v-if="results[item.kind]?.durationMs != null">{{ results[item.kind].durationMs }} ms</small>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <div class="dialog-actions">
      <button @click="cancel();dialog.close()">关闭</button>
      <button v-if="running" @click="cancel">取消检查</button>
      <button v-else class="primary" @click="start">开始分项检查</button>
    </div>
  </dialog>
</template>
<style scoped>
dialog { width:610px; overflow-wrap:anywhere; }
code { display:block; margin:8px 0 14px; }
p { font-size:13px; color:#adbac9; line-height:1.65; }
.part { border-bottom:1px solid var(--line); padding:15px 0; font-size:12px; display:grid; grid-template-columns:auto 68px 1fr auto; gap:8px; align-items:center; }
.pass { color:var(--success); }
.warn, [role=alert] { color:var(--warning); }
</style>
