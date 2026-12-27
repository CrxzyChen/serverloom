<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { CheckCircle2, Clock3, QrCode, ShieldCheck, Smartphone, TriangleAlert } from 'lucide-vue-next'

const props = defineProps({ servers: Array, includeKeys: Boolean, includeNotes: Boolean })
const emit = defineEmits(['locked', 'close', 'file'])
const api = window.servers
const networks = ref([]), address = ref(''), loading = ref(true), error = ref('')
const session = ref(null), matched = ref(false), submitting = ref(false)
const pending = computed(() => ['waiting', 'confirm', 'preparing', 'sending'].includes(session.value?.phase))
const sending = computed(() => ['preparing', 'sending'].includes(session.value?.phase))
const keyCount = computed(() => props.includeKeys ? props.servers.filter(s => s.authType === 'privateKey' && s.privateKeyPath).length : 0)
const summary = ref('')
const remaining = computed(() => {
  const seconds = Math.max(0, Math.ceil(session.value.remainingMs / 1000))
  return Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0')
})
let timer, disposed = false
const clean = e => e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '')

async function refresh() {
  error.value = ''
  loading.value = true
  try {
    networks.value = await api.lanInterfaces()
    if (!networks.value.some(n => n.address === address.value)) address.value = networks.value[0]?.address || ''
    if (!address.value) error.value = '没有找到可用的局域网 IPv4 地址，请连接 Wi-Fi 或有线网络，或改用加密连接包。'
  } catch (e) { error.value = clean(e) }
  finally { loading.value = false }
}
async function start() {
  if (loading.value || session.value || !address.value || !props.servers.length || props.servers.length > 100) return
  loading.value = true
  error.value = ''
  matched.value = false
  emit('locked', true)
  summary.value = props.servers.length + ' 台服务器 · ' + (keyCount.value ? keyCount.value + ' 台含私钥' : '不含私钥') +
    (props.includeNotes ? ' · 含备注' : '')
  try {
    const result = await api.startLanMigration({
      address: address.value, includeKeys: props.includeKeys, includeNotes: props.includeNotes,
      targets: props.servers.map(s => ({ id: s.id, version: s.connectionVersion, authorizationId: s.authorizationId || '' }))
    })
    if (disposed) return void api.cancelLanMigration(result.id).catch(() => {})
    session.value = result
    schedule(result.id)
  } catch (e) {
    error.value = clean(e)
    emit('locked', false)
  } finally { loading.value = false }
}
function schedule(id) {
  timer = setTimeout(async () => {
    try {
      const state = await api.lanMigrationStatus(id)
      if (disposed || session.value?.id !== id) return
      session.value = { id, ...state, qr: state.phase === 'waiting' ? session.value.qr : null }
      if (pending.value) schedule(id)
    } catch {
      if (disposed || session.value?.id !== id) return
      session.value = { phase: 'failed', message: '连接已断开，请重新生成二维码。' }
      void api.cancelLanMigration(id).catch(() => {})
    }
  }, 350)
}
async function send() {
  if (!matched.value || submitting.value || session.value?.phase !== 'confirm') return
  const { id, code } = session.value
  submitting.value = true
  try {
    await api.approveLanMigration({ id, code })
  } catch (e) {
    if (session.value?.id === id) {
      error.value = clean(e)
      submitting.value = false
    }
  }
}
async function reset() {
  clearTimeout(timer)
  const id = session.value?.id
  session.value = null
  submitting.value = false
  matched.value = false
  emit('locked', false)
  if (id) await api.cancelLanMigration(id).catch(() => {})
  if (!disposed) await refresh()
}
onMounted(refresh)
onBeforeUnmount(() => {
  disposed = true
  clearTimeout(timer)
  if (session.value?.id) void api.cancelLanMigration(session.value.id).catch(() => {})
})
</script>

<template>
  <div class="lan">
    <template v-if="!session">
      <label>电脑网卡
        <select v-model="address" :disabled="loading || !networks.length">
          <option v-for="item of networks" :key="item.address" :value="item.address">{{ item.name }} · {{ item.address }}</option>
        </select>
      </label>
      <small>选择与手机同一局域网的网卡。二维码有效期 2 分钟，仅限一台手机。请勿分享或截图。</small>
      <p v-if="error" role="alert" class="form-error">{{ error }}</p>
      <div class="dialog-actions">
        <button type="button" :disabled="loading" @click="refresh">刷新网卡</button>
        <button type="button" @click="emit('close')">取消</button>
        <button type="button" class="primary" :disabled="loading || !address || !servers.length || servers.length > 100" @click="start"><QrCode :size="16" />生成二维码</button>
      </div>
    </template>
    <template v-else>
      <div class="lan-header">
        <strong>{{ summary }}</strong>
        <span v-if="pending" class="lan-clock"><Clock3 :size="15"/>{{ remaining }}</span>
      </div>
      <div v-if="session.phase === 'waiting'" class="lan-scan">
        <img :src="session.qr" draggable="false" class="lan-qr" alt="巡燕一次性局域网迁移二维码" />
        <div>
          <Smartphone :size="25" />
          <h3>在手机上打开巡燕</h3>
          <p>点主机列表右上角的「＋」，选择「扫一扫」。</p>
          <p>请保持窗口打开，核对两端数字后再发送。</p>
          <small>电脑地址　{{ address }}</small>
        </div>
      </div>
      <div v-else-if="session.phase === 'confirm'" class="lan-center" role="status">
        <ShieldCheck :size="28" /><h3>核对手机上的数字</h3>
        <strong class="lan-code">{{ session.code.slice(0, 3) }} {{ session.code.slice(3) }}</strong>
        <small>请求设备　{{ session.peer }}</small>
        <label class="check-label"><input type="checkbox" v-model="matched"/>我已核对，两端数字一致</label>
      </div>
      <div v-else-if="sending" class="lan-center" role="status">
        <ShieldCheck :size="26" /><h3>{{ session.phase === 'preparing' ? '正在加密连接包' : '正在传输，等待手机校验' }}</h3>
        <progress aria-label="迁移中" />
      </div>
      <div v-else-if="session.phase === 'received'" class="lan-center" role="status">
        <CheckCircle2 :size="30"/><h3>手机已接收连接包</h3>
        <p>请在手机上核对主机指纹，选择并确认导入。</p>
      </div>
      <div v-else class="lan-center" role="alert">
        <TriangleAlert :size="26" /><h3>{{ session.phase === 'expired' ? '二维码已过期' : session.phase === 'cancelled' ? '迁移已取消' : '未收到手机确认' }}</h3>
        <p>{{ session.message || '请重新生成二维码后扫码，或选择加密连接包。' }}</p>
      </div>
      <p v-if="error" role="alert" class="form-error">{{ error }}</p>
      <div class="dialog-actions">
        <button v-if="pending" type="button" @click="emit('close')">{{ session.phase === 'confirm' ? '拒绝并取消' : '取消迁移' }}</button>
        <button v-if="session.phase === 'confirm'" type="button" class="primary" :disabled="!matched || submitting" @click="send">确认发送</button>
        <button v-else-if="session.phase === 'received'" type="button" class="primary" @click="emit('close')">完成</button>
        <template v-else-if="!pending">
          <button type="button" @click="emit('file')">改用连接包</button>
          <button type="button" class="primary" @click="reset">返回迁移设置</button>
        </template>
      </div>
    </template>
  </div>
</template>

<style scoped>
.lan-header, .lan-clock { display: flex; gap: 8px; align-items: center }
.lan-header { justify-content: space-between; margin: 20px 0 6px; flex-wrap: wrap }
.lan-clock, .lan-code { font-variant-numeric: tabular-nums; color: var(--accent) }
.lan-scan { display: grid; grid-template-columns: minmax(208px, 1fr) 1fr; gap: 24px; align-items: center; margin: 18px 0 }
.lan-qr { display: block; width: 100%; max-width: 320px; border-radius: 12px; background: white; user-select: none }
.lan-scan svg, .lan-center svg { color: var(--accent) }
.lan-center { display: flex; flex-direction: column; align-items: center; gap: 12px; padding: 30px 0 24px; text-align: center }
.lan-center h3, .lan-scan h3 { margin: 6px 0 0; font-size: 18px }
.lan-code { font-size: 38px; letter-spacing: .09em }
.lan select { min-width: 0; width: 100% }
.lan small { display: block; margin-top: 6px }
.lan .dialog-actions { margin-top: 16px }
@media (max-width: 570px) {
  .lan-scan { grid-template-columns: 1fr; gap: 10px }
  .lan-qr { justify-self: center; max-width: 246px }
}
</style>
