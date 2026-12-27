<script setup>
import { computed, ref, nextTick, watch } from 'vue'
import { X, LockKeyhole, QrCode } from 'lucide-vue-next'
import LanMigration from './LanMigration.vue'
const props = defineProps({ servers: Array })
const emit = defineEmits(['changed', 'notice'])
const dialog = ref(null), mode = ref('export'), ids = ref([]), passphrase = ref(''), repeat = ref(''), includeKeys = ref(false), includeNotes = ref(false), busy = ref(false), error = ref(''), staged = ref(null), rows = ref(null), choices = ref([]), trust = ref(false)
const lan = ref(false), locked = ref(false), candidates = ref([])
const candidateIds = computed(() => candidates.value.map(s => s.id))
const exportServers = computed(() => candidates.value.filter(s => ids.value.includes(s.id)))
const hasKeyFile = server => server.authType === 'privateKey' && !!server.privateKeyPath
const fileKeyCount = computed(() => exportServers.value.filter(hasKeyFile).length)
watch(fileKeyCount, count => { if (!count) includeKeys.value = false })
function switchMethod(useLan) {
  lan.value = useLan
  locked.value = false
  passphrase.value = repeat.value = error.value = ''
}
function keyLabel(server) {
  if (server.authType === 'sshAgent') return 'SSH Agent 无法导出'
  if (!hasKeyFile(server)) return '未配置私钥文件'
  return includeKeys.value ? '包含私钥' : '不含私钥'
}
let previousFocus
function reset() { switchMethod(false); includeKeys.value = false; includeNotes.value = false; error.value = ''; rows.value = null; choices.value = []; trust.value = false }
function show() { previousFocus = document.activeElement; dialog.value.showModal(); nextTick(() => dialog.value.querySelector('input')?.focus()) }
function openExport(selectedIds) {
  if (busy.value || dialog.value.open) return
  reset()
  const selected = new Set(selectedIds)
  candidates.value = props.servers.filter(s => selected.has(s.id)).map(s => ({ ...s }))
  ids.value = candidateIds.value.slice(0, 100)
  mode.value = 'export'
  show()
}
async function openImport(file) { if (busy.value || dialog.value.open) return; reset(); mode.value = 'import'; show(); busy.value = true; try { staged.value = await window.servers.selectMigration(file); if (!staged.value) { busy.value = false; close() } } catch (e) { error.value = e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '') } finally { busy.value = false } }
function close() { if (busy.value) return; if (staged.value) window.servers.discardMigration(staged.value.token); staged.value = null; reset(); dialog.value.close(); previousFocus?.focus() }
async function run() {
  if (busy.value || lan.value || (mode.value === 'export' && !ids.value.length)) return
  busy.value = true; error.value = ''
  try {
    if (mode.value === 'export') {
      if (passphrase.value !== repeat.value) throw new Error('两次口令不一致')
      const result = await window.servers.exportMigration({ ids: [...ids.value], passphrase: passphrase.value, includeKeys: includeKeys.value, includeNotes: includeNotes.value })
      passphrase.value = ''; repeat.value = ''
      if (result.saved) { emit('notice', '加密连接包已保存：' + result.path); busy.value = false; close() }
    } else if (!rows.value) {
      const result = await window.servers.previewMigration({ token: staged.value.token, passphrase: passphrase.value }); passphrase.value = ''; rows.value = result.rows; choices.value = result.rows.map(row => row.duplicate || row.revoked ? 'skip' : 'add')
    } else {
      const result = await window.servers.commitMigration({ token: staged.value.token, choices: [...choices.value], trustHosts: trust.value }); staged.value = null; emit('changed'); emit('notice', `已导入 ${result.imported} 台服务器，选择服务器即可打开或测试连接`); busy.value = false; close()
    }
  } catch (e) { error.value = e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, ''); if (mode.value === 'import') passphrase.value = '' } finally { busy.value = false }
}
defineExpose({ openExport, openImport })
</script>
<style scoped>
.migration-method, .target-summary { display: flex; align-items: center; gap: 6px; margin-top: 14px }
.migration-method { background: var(--inset); padding: 4px; border: 1px solid var(--line); border-radius: 14px; flex-wrap: wrap }
.migration-method button { flex: 1 1 auto; border-color: transparent; background: transparent; min-height: 36px }
.migration-method button[aria-pressed=true] { color: var(--accent); background: var(--accent-soft); border-color: var(--line-strong) }
.target-summary { justify-content: space-between; font-size: 13px }
.target-summary button { color: var(--accent); font-size: 12px }
.migration-targets { display: grid; gap: 2px; margin: 8px 0 12px; max-height: 18vh; overflow-y: auto }
.migration-targets label.check-label { margin: 0; padding: 6px 8px; border-radius: 9px; min-height: 36px; cursor: pointer }
.migration-targets label:hover { background: var(--v-hover) }
.migration-targets span { overflow-wrap: anywhere; flex: 1; padding: 0; background: none; font-size: 13px; color: var(--text) }
.migration-targets small { max-width: 41%; text-align: right }
#migration-keys-hint {
  display: block;
  margin-top: 6px;
  font-size: 13px;
  color: var(--secondary);
}
#migration-keys-hint.missing-key { color: var(--warning); }
</style>
<template><dialog ref="dialog" class="migration-dialog" @cancel.prevent="close"><form @submit.prevent="run"><div class="dialog-header"><h2>{{ mode === 'export' ? '迁移到我的设备' : rows ? '预览连接包' : '导入连接包' }}</h2><button type="button" :disabled="busy" aria-label="关闭迁移对话框" @click="close"><X :size="18" /></button></div>
<template v-if="mode === 'export'">
  <div v-if="!locked" class="export-options">
    <div class="migration-method" role="group" aria-label="迁移方式">
      <button type="button" :aria-pressed="!lan" @click="switchMethod(false)"><LockKeyhole :size="16"/>加密连接包</button>
      <button type="button" :aria-pressed="lan" @click="switchMethod(true)"><QrCode :size="16"/>扫码迁移到手机</button>
    </div>
    <div class="target-summary">
      <strong>已选 {{ exportServers.length }} / {{ candidates.length }} 台</strong>
      <button type="button" @click="ids = ids.length ? [] : candidateIds.slice(0, 100)">{{ ids.length ? '清空选择' : candidates.length > 100 ? '选择前 100 台' : '全选' }}</button>
    </div>
    <div class="migration-targets">
      <label v-for="server in candidates" :key="server.id" class="check-label">
        <input type="checkbox" v-model="ids" :value="server.id" :disabled="!ids.includes(server.id) && ids.length >= 100" />
        <span>{{ server.name }} · {{ server.user }}@{{ server.host }}:{{ server.port }}</span>
        <small>{{ keyLabel(server) }}</small>
      </label>
    </div>
    <small v-if="candidates.length > 100">每次最多迁移 100 台，请分批选择。</small>
    <label class="check-label">
      <input type="checkbox" v-model="includeKeys" :disabled="!fileKeyCount" aria-describedby="migration-keys-hint" />
      包含私钥（用于自己的另一台设备）
    </label>
    <small id="migration-keys-hint" role="status" :class="{ 'missing-key': !includeKeys || fileKeyCount < ids.length }">
      <template v-if="!ids.length">请先选择要迁移的服务器。</template>
      <template v-else-if="!fileKeyCount">所选连接没有可导出的私钥文件。SSH Agent 中的密钥无法导出，请在新设备上另配身份。</template>
      <template v-else-if="!includeKeys">当前不包含私钥。要在手机上沿用电脑的 SSH 私钥，请勾选「包含私钥」。</template>
      <template v-else>将为 {{ fileKeyCount }} 台连接加密打包私钥。{{ lan ? '请只向本人手机发送。' : '请将连接包与口令分开传递。' }}<template v-if="fileKeyCount < ids.length">其余 {{ ids.length - fileKeyCount }} 台需在新设备上另配身份。</template></template>
    </small>
    <label class="check-label"><input type="checkbox" v-model="includeNotes" />包含用途与备注</label>
    <template v-if="!lan">
      <label>加密口令<input v-model="passphrase" type="password" required minlength="10" maxlength="256" autocomplete="new-password" /></label>
      <label>确认口令<input v-model="repeat" type="password" required minlength="10" maxlength="256" autocomplete="new-password" /></label>
    </template>
  </div>
  <LanMigration v-if="lan" :servers="exportServers" :include-keys="includeKeys" :include-notes="includeNotes"
    @locked="locked = $event" @close="close" @file="switchMethod(false)" />
</template>
<template v-else-if="!rows"><p>{{ staged?.name || '请选择 .servers 加密连接包' }}</p><label>连接包口令<input v-model="passphrase" type="password" required minlength="10" maxlength="256" autocomplete="off" /></label><p>也可将 .servers 文件拖入工作区。解密后先预览，不立即写入配置。</p></template><template v-else><p>核对服务器、认证与主机指纹。重复连接默认跳过；更新会保留该连接的 ID。</p><div class="migration-preview"><section v-for="row in rows" :key="row.index"><div class="preview-heading"><strong>{{ row.config.name }}</strong><select v-model="choices[row.index]" :aria-label="'导入方式 ' + row.config.name"><option value="skip">跳过</option><option v-if="!row.duplicate && !row.revoked" value="add">新增连接</option><option v-if="row.existingId && !row.revoked" value="replace">更新已有连接</option></select></div><code>{{ row.config.user || '未填用户名' }}@{{ row.config.host }}:{{ row.config.port }}</code><p>{{ row.config.group || '未分组' }} · {{ row.keyIncluded ? '包含私钥，将保存到本机新路径' : '未携带私钥；新增连接可能需要补全认证' }}</p><p v-if="row.ambiguous || row.revoked" class="form-error">{{ row.revoked ? '该主机密钥在本机已被撤销，只能跳过' : '本机存在多个相同连接，只能跳过' }}</p><p v-if="row.hostConflict" class="form-error">主机指纹与本机记录不同，请核实后再导入。仅为导入连接使用此包中的指纹，不修改系统记录。</p><p v-for="fingerprint in row.fingerprints" :key="fingerprint" class="fingerprint">包内：{{ fingerprint }}</p><p v-if="!row.fingerprints.length">未携带指纹，首次连接需在本机核实。</p><p v-for="fingerprint in row.hostConflict ? row.localFingerprints : []" :key="fingerprint" class="fingerprint">本机：{{ fingerprint }}</p></section></div><label v-if="rows.some(r => r.fingerprints.length)" class="check-label"><input v-model="trust" type="checkbox" />我已核对并信任连接包中的服务器主机指纹</label></template><p v-if="error" class="form-error" role="alert">{{ error }}</p><div v-if="!lan" class="dialog-actions"><span class="local-encryption"><LockKeyhole :size="14" />本机加密处理</span><button type="button" :disabled="busy" @click="close">取消</button><button class="primary" :disabled="busy || (mode === 'export' && !ids.length) || (mode === 'import' && !staged) || (rows && choices.every(c => c === 'skip'))">{{ busy ? '处理中…' : mode === 'export' ? '导出加密连接包' : rows ? '确认导入' : '解密并预览' }}</button></div></form></dialog></template>
