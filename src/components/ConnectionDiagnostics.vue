<script setup>
import { ref, watch, onBeforeUnmount } from 'vue'
import { ShieldCheck, Activity, CheckCircle2, CircleAlert, Clock3, LoaderCircle } from 'lucide-vue-next'

const props = defineProps({ server:Object })
const parts = [
  { kind:'basic', title:'基础 SSH', detail:'系统 OpenSSH 认证与固定只读检查' },
  { kind:'ssh', title:'交互终端', detail:'检查 SSH 连接、PTY 和 Shell' },
  { kind:'files', title:'文件管理', detail:'建立 SFTP 并解析主目录' }
]
const dialog = ref(null), results = ref({}), running = ref(''), error = ref('')
const key = ref(null), expected = ref(''), rotate = ref(false)
const keyStatus = {new:'首次连接', trusted:'与信任记录一致', changed:'主机指纹变化或原记录缺失', revoked:'主机密钥已撤销，禁止信任'}
let requestId
function clearKey() { key.value = null; expected.value = ''; rotate.value = false }
function close() { cancel(); clearKey(); error.value=''; dialog.value?.close() }
async function fingerprint(confirm=false) {
  if (running.value) return
  const token = requestId = crypto.randomUUID()
  const {id:serverId, connectionVersion} = props.server
  running.value = confirm ? 'confirmFingerprint' : 'fingerprint'
  error.value = ''
  if (!confirm) { clearKey(); results.value={} }
  try {
    const result = await window.servers.checkConnectionPart({requestId:token,serverId,connectionVersion,kind:running.value,
      token:key.value?.token,expected:expected.value.trim(),rotate:rotate.value})
    if (requestId!==token) return
    if (confirm) close()
    else key.value=result
  } catch(e) {
    if(requestId===token) { error.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,''); clearKey() }
  } finally { if(requestId===token) { running.value=''; requestId=null } }
}
function cancel() {
  const previous = requestId
  requestId = null
  if (running.value) results.value[running.value] = { status:'stopped', message:'已取消' }
  running.value = ''
  if (previous) window.servers.cancelConnectionCheck(previous).catch(() => {})
}
watch(() => props.server.connectionVersion, () => { close(); results.value = {} })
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
  <dialog ref="dialog" aria-label="SSH 连接诊断" @cancel.prevent="close">
    <h2>SSH 连接诊断</h2>
    <code>{{server.user}}@{{server.host}}:{{server.port}}</code>
    <section class="trust" aria-label="主机指纹">
      <header><ShieldCheck :size="17"/><strong>{{key ? keyStatus[key.state] : '首次连接或密钥轮换'}}</strong>
        <button :disabled="!!running" @click="fingerprint()">{{running==='fingerprint'?'读取中…':key?'重新读取':'核对主机指纹'}}</button>
      </header>
      <p v-if="!key">仅读取公钥，不使用登录凭据。请先从服务商控制台或管理员处获取指纹。</p>
      <template v-else>
        <code>{{key.type}} · {{key.fingerprint}}</code>
        <template v-if="key.state==='changed'">
          <p class="warn">请先核实变更原因。无法确认时，请关闭此窗口。</p>
          <details v-if="key.previous.length"><summary>已有指纹（{{key.previous.length}}）</summary>
            <code v-for="fp in key.previous" :key="fp">{{fp}}</code>
          </details>
          <label><input type="checkbox" v-model="rotate"/> 已从可信来源确认本次变更</label>
        </template>
        <template v-if="key.token">
          <p>粘贴从独立可信来源取得的完整指纹。2 分钟内确认，仅更新本连接，不修改系统记录。</p>
          <div class="confirm">
            <input v-model="expected" placeholder="SHA256:…" autocomplete="off" spellcheck="false" aria-label="可信来源的完整指纹"/>
            <button class="primary" :disabled="!!running || expected.trim()!==key.fingerprint || (key.state==='changed'&&!rotate)" @click="fingerprint(true)">确认信任</button>
          </div>
          <p class="warn" v-if="expected.trim() && expected.trim()!==key.fingerprint">指纹不一致，请停止连接并联系管理员。</p>
        </template>
      </template>
    </section>
    <p>使用已配置的凭据依次建立三个短连接，检查完成即断开，不影响已有会话。</p>
    <div v-for="item in parts" :key="item.kind" class="part" role="status">
      <LoaderCircle v-if="running===item.kind" :size="16"/>
      <CheckCircle2 v-else-if="results[item.kind]?.status==='passed'" :size="16" class="pass"/>
      <CircleAlert v-else-if="results[item.kind]?.status==='failed'" :size="16" class="warn"/>
      <Clock3 v-else :size="16"/>
      <strong>{{ item.title }}</strong>
      <span>{{ running===item.kind ? '检查中…' : results[item.kind]?.message || item.detail }}</span>
      <small v-if="results[item.kind]?.durationMs != null">{{ results[item.kind].durationMs }} ms</small>
    </div>
    <div class="part" v-if="results.files?.uploadSupported!=null">
      <CheckCircle2 v-if="results.files.uploadSupported" :size="16" class="pass"/><CircleAlert v-else :size="16" class="warn"/>
      <strong>安全上传</strong>
      <span>{{results.files.uploadSupported?'支持硬链接扩展，写入仍取决于目录权限':'缺少硬链接扩展，无法上传或复制文件，仍可浏览和下载'}}</span>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <div class="dialog-actions">
      <button @click="close">关闭</button>
      <button v-if="running" @click="cancel">取消检查</button>
      <button v-else class="primary" :disabled="!!key && key.state!=='trusted'" @click="start">开始分项检查</button>
    </div>
  </dialog>
</template>
<style scoped>
dialog { width:610px; overflow-wrap:anywhere; }
code { display:block; margin:8px 0 14px; }
dialog { max-height:calc(100dvh - 64px); overflow:auto; }
.trust { padding:12px 14px; border:1px solid var(--line-strong); border-radius:10px; background:var(--canvas); }
.trust header, .confirm, label { display:flex; gap:9px; align-items:center; font-size:13px; }
.trust label { flex-direction:row; justify-content:flex-start; }
.trust label input { width:auto; min-height:0; }
.trust + p { margin-top:12px; }
.trust header svg { color:var(--accent); }
.trust header button { margin-left:auto; }
.trust code, .trust p { margin:8px 0 0; font-size:12px; }
.confirm, details, label { margin-top:10px; }
details { color:var(--muted); font-size:12px; }
summary { cursor:pointer; }
.confirm input { min-width:0; flex:1; font:12px Consolas,monospace; }
.confirm button { flex:none; }
p { font-size:13px; color:var(--muted); line-height:1.65; }
.part { border-bottom:1px solid var(--line); padding:15px 0; font-size:12px; display:grid; grid-template-columns:auto 68px 1fr auto; gap:8px; align-items:center; }
.pass { color:var(--success); }
.warn, [role=alert] { color:var(--warning); }
</style>
