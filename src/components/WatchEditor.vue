<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { X, SlidersHorizontal } from 'lucide-vue-next'
import { watchIntervals } from '../../electron/inspection-alerts.mjs'
import { resources, resourceKeys, limitFor, formatReading, validateThresholds } from '../../electron/resource-alerts.mjs'

const props = defineProps({ plan: Object, groupId: String, snapshot: Object, servers: Array, groups: Array, showLimits: Boolean })
const emit = defineEmits(['close', 'saved'])
const dialog = ref(null), error = ref(''), saving = ref(false)
const group = ref(props.plan ? '*' : props.groupId ?? '*'), query = ref('')
const groupName = props.groups.find(g => g.id === group.value)?.name
const name = ref(props.plan?.name || (groupName ? groupName + '巡检' : ''))
const interval = ref(props.plan?.intervalMinutes || 5), desktop = ref(props.plan?.desktop ?? true)
const limitsView = ref(props.showLimits)
const rules = ref(Object.fromEntries(resourceKeys.map(key => {
  const configured = props.plan?.thresholds?.[key]
  const { high, clear } = configured || resources[key]
  return [key, { enabled: !props.plan || !!configured, high, clear }]
})))
const enabled = computed(() => resourceKeys.filter(key => rules.value[key].enabled))
const thresholds = computed(() => Object.fromEntries(enabled.value.map(key => {
  const { high, clear } = rules.value[key]
  return [key, { high, clear }]
})))
const summary = computed(() => enabled.value.map(key => resources[key].label + ' ' + formatReading(key, rules.value[key].high)).join(' · '))
const problems = computed(() => {
  const errors = {}
  for (const key of enabled.value) {
    try { validateThresholds({ [key]: thresholds.value[key] }) }
    catch (e) { errors[key] = e.message }
  }
  return errors
})
const invalidLimits = computed(() => Object.keys(problems.value).length > 0)
const livePlan = computed(() => props.plan && props.snapshot.plans.find(p => p.id === props.plan.id))
const retiring = computed(() => resourceKeys.filter(key => !rules.value[key].enabled && livePlan.value?.targets.some(t => t.rules[key]?.since)))
function toggleRules() {
  const turnOn = !enabled.value.length
  for (const key of resourceKeys) rules.value[key].enabled = turnOn
}
function restoreDefaults() {
  for (const key of resourceKeys) {
    const { high, clear } = resources[key]
    Object.assign(rules.value[key], { high, clear })
  }
}
// Bind even unsaved choices to the connection that the user saw in this dialog.
const selected = ref(new Set(props.plan?.targets.filter(t => !t.invalid).map(t => t.connectionVersion)))
const changed = computed(() => props.plan && livePlan.value?.revision !== props.plan.revision)
const blocked = computed(() => new Map(props.snapshot.plans.filter(p => p.id !== props.plan?.id)
  .flatMap(plan => plan.targets.map(t => [t.id, plan.name]))))
const invalid = new Set(props.plan?.targets.filter(t => t.invalid).map(t => t.id))
const available = server => server.configStatus === 'configured' && !blocked.value.has(server.id)
const chosen = computed(() => props.servers.filter(s => available(s) && selected.value.has(s.connectionVersion)))
const shown = computed(() => props.servers.filter(server =>
  (group.value === '*' || (server.groupId || '') === group.value) &&
  (server.name + ' ' + server.host).toLowerCase().includes(query.value.toLowerCase().trim())))
const selectable = computed(() => shown.value.filter(available))
const allChosen = computed(() => selectable.value.length > 0 && selectable.value.every(s => selected.value.has(s.connectionVersion)))
const removed = computed(() => props.plan?.targets.filter(t => !chosen.value.some(s => s.connectionVersion === t.connectionVersion)) || [])
function toggleShown() {
  const clear = allChosen.value
  for (const server of selectable.value) {
    if (clear) selected.value.delete(server.connectionVersion)
    else selected.value.add(server.connectionVersion)
  }
}
function close() { if (!saving.value) emit('close') }
async function save() {
  if (saving.value || changed.value || invalidLimits.value || !chosen.value.length || !name.value.trim()) return
  saving.value = true
  error.value = ''
  try {
    const id = await window.servers.saveWatch({
      id: props.plan?.id, revision: props.plan?.revision,
      name: name.value, desktop: desktop.value, intervalMinutes: interval.value, thresholds: thresholds.value,
      targets: chosen.value.map(({ id, connectionVersion }) => ({ id, connectionVersion }))
    })
    emit('saved', id)
  } catch (e) { error.value = e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '') }
  finally { saving.value = false }
}
onMounted(() => dialog.value.showModal())
onBeforeUnmount(() => dialog.value?.close())
</script>
<template>
  <dialog ref="dialog" class="watch-editor" aria-labelledby="watch-editor-title" @cancel.prevent="close">
    <form novalidate @submit.prevent="save">
      <div class="dialog-header">
        <h2 id="watch-editor-title">{{ plan ? '编辑巡检计划' : '新建巡检计划' }}</h2>
        <button type="button" aria-label="关闭计划编辑器" :disabled="saving" @click="close"><X :size="16"/></button>
      </div>
      <div class="pages" role="group" aria-label="巡检计划设置">
        <button type="button" :aria-pressed="!limitsView" @click="limitsView=false">巡检设置</button>
        <button type="button" :aria-pressed="limitsView" @click="limitsView=true"><SlidersHorizontal :size="14"/>资源阈值 · {{ enabled.length }}/5</button>
      </div>
      <template v-if="!limitsView">
        <div class="fields">
          <label>计划名称<input v-model="name" placeholder="例如，生产节点巡检" autofocus required maxlength="48"/></label>
          <label>巡检间隔<select v-model="interval">
            <option v-for="min in watchIntervals" :key="min" :value="min">每 {{ min >= 60 ? min / 60 + ' 小时' : min + ' 分钟' }}</option>
          </select></label>
        </div>
        <div class="scope-title"><strong>选择服务器</strong><span role="status">已选 {{ chosen.length }} 台</span></div>
        <div class="picker">
          <select aria-label="筛选计划分组" v-model="group">
            <option value="*">全部分组</option>
            <option v-for="item in groups" :key="item.id" :value="item.id">{{ item.name }}</option>
            <option value="">未分组</option>
          </select>
          <input aria-label="搜索计划服务器" v-model="query" type="search" placeholder="搜索名称或地址"/>
          <button type="button" :disabled="!selectable.length" @click="toggleShown">{{ allChosen ? '取消全选' : '全选当前' }}</button>
        </div>
        <div class="choices" role="group" aria-label="巡检目标">
          <label v-for="server in shown" :key="server.id" :class="{ picked: selected.has(server.connectionVersion), locked: !available(server) }">
            <input v-model="selected" type="checkbox" :aria-label="'巡检 ' + server.name" :value="server.connectionVersion" :disabled="!available(server)"/>
            <span>{{ server.name }}</span>
            <code>{{ server.user }}@{{ server.host }}:{{ server.port }}</code>
            <small v-if="blocked.has(server.id)">已加入 {{ blocked.get(server.id) }}</small>
            <small v-else-if="server.configStatus !== 'configured'">待配置</small>
            <small v-else-if="invalid.has(server.id)" class="caution">请核对新连接</small>
          </label>
          <p v-if="!shown.length">{{ servers.length ? '没有匹配的服务器' : '请先添加服务器并配置 SSH。' }}</p>
        </div>
        <p>仅检查已勾选的服务器。新加入分组的机器需要另行勾选。</p>
        <p class="caution" v-if="removed.length">保存后将移出 {{ removed.length }} 台，相关告警仅保留历史记录。连接变更的机器需重新勾选。</p>
        <label class="delivery">
          <input v-model="desktop" type="checkbox"/>
          发送异常和恢复的桌面通知
        </label>
        <p>采集异常或采样过期连续 2 次、查询失败连续 3 次时告警。恢复也需 2 次新采样确认。</p>
        <button type="button" class="summary" @click="limitsView=true"><SlidersHorizontal :size="14"/>
          {{ invalidLimits ? '请检查资源阈值' : summary || '未启用资源告警，点击设置阈值' }}
        </button>
        <p class="caution" v-if="snapshot.paused">调度已暂停。恢复任务和巡检调度后才会运行。</p>
        <p class="caution" v-else-if="desktop && !snapshot.supported">当前系统不支持桌面通知，请查看应用内告警记录。</p>
      </template>
      <template v-else>
        <p>连续两次新采样达到告警值时提醒。连续两次降至恢复值或以下时通知恢复。</p>
        <div class="threshold-grid">
          <div class="limit-head"><span>启用指标</span><span>告警 ≥</span><span>恢复 ≤</span><span>单位</span></div>
          <div v-for="key in resourceKeys" :key="key" class="limit-row" :class="{ off:!rules[key].enabled }">
            <label><input v-model="rules[key].enabled" type="checkbox" :aria-label="'启用' + resources[key].label + '告警'"/>{{ resources[key].label }}</label>
            <input type="number" step="0.01" min="0.01" :max="limitFor(key)" v-model.number="rules[key].high"
              :aria-label="resources[key].label + '告警值'" :disabled="!rules[key].enabled" :aria-invalid="!!problems[key]" :aria-describedby="'limit-' + key"/>
            <input type="number" step="0.01" min="0" :max="limitFor(key)" v-model.number="rules[key].clear"
              :aria-label="resources[key].label + '恢复值'" :disabled="!rules[key].enabled" :aria-invalid="!!problems[key]" :aria-describedby="'limit-' + key"/>
            <span :id="'limit-' + key">{{ resources[key].unit }}</span>
            <span v-if="problems[key]" class="problem" role="alert">{{ problems[key] }}</span>
          </div>
        </div>
        <div class="rule-actions">
          <button type="button" @click="restoreDefaults">还原建议值</button>
          <button type="button" @click="toggleRules">{{ enabled.length ? '全部停用' : '全部启用' }}</button>
        </div>
        <p>磁盘取本地分区的最高使用率。入站和出站各取非回环网卡的最高速率，请按带宽调整。</p>
        <p>需采集器 0.1.0-alpha.4 或更新版本。停用资源规则后仍会检查采集器状态。</p>
      </template>
      <p v-if="retiring.length" class="caution">保存后将停止跟踪{{ retiring.map(key => resources[key].label).join('、') }}的现有告警，保留历史记录。</p>
      <div class="actions">
        <span v-if="changed || error" role="alert">{{ changed ? '计划已变更，请关闭后重新编辑。' : error }}</span>
        <button v-else-if="limitsView && (!name.trim() || !chosen.length)" type="button" class="back" @click="limitsView=false">返回填写名称和选择服务器</button>
        <button type="button" :disabled="saving" @click="close">取消</button>
        <button type="submit" class="primary" :disabled="saving || changed || invalidLimits || !name.trim() || !chosen.length">
          {{ saving ? '保存中…' : plan ? '保存修改' : snapshot.paused ? '保存计划' : '启用并检查' }}
        </button>
      </div>
    </form>
  </dialog>
</template>
<style scoped>
.watch-editor { width:580px; max-width:calc(100vw - 32px); max-height:calc(100vh - 32px); padding:0 20px; scroll-padding-bottom:70px; }
.dialog-header { padding-top:16px; }
.pages,.rule-actions { display:flex; gap:6px; align-items:center; flex-wrap:wrap; }
.pages { margin:8px 0 14px; padding:0 0 8px; border-bottom:1px solid var(--line-strong); }
.pages button,.rule-actions button,.summary,.back { padding:5px 8px; font-size:12px; min-height:28px; }
.pages button,.summary,.back { background:transparent; border-color:transparent; color:var(--text); }
.pages button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); }
.summary { margin-top:8px; color:var(--accent); text-align:left; flex-wrap:wrap; justify-content:flex-start; padding-left:0; }
.summary svg { flex:none; }
.threshold-grid { margin:14px 0 10px; font-size:12px; font-variant-numeric:tabular-nums; }
.limit-head,.limit-row { display:grid; grid-template-columns:minmax(70px,1.1fr) repeat(2,minmax(0,1fr)) 46px; align-items:center; gap:6px 14px; padding:7px 0; border-bottom:1px solid var(--line); color:var(--hint); }
.limit-row label { flex-direction:row; align-items:center; gap:10px; min-height:30px; color:var(--text); font-size:13px; cursor:pointer; }
.limit-row.off input[type=number] { opacity:.45; }
.limit-row input[aria-invalid=true] { border-color:var(--danger); }
.limit-row .problem { grid-column:1/-1; color:var(--danger); }
.rule-actions { justify-content:flex-end; }
.actions .back { margin-right:auto; color:var(--accent); white-space:normal; flex-shrink:1; }
.actions button.back { flex:1; text-align:left; justify-content:flex-start; }
h2 { margin:0; font-size:16px; }
input:not([type=checkbox]),select { font-size:13px; min-height:32px; padding:6px 9px; width:100%; min-width:0; }
input[type=checkbox] { width:15px; height:15px; margin:0; accent-color:var(--accent); flex:none; }
select:focus-visible { outline:2px solid var(--accent); outline-offset:2px; }
label { margin:0; gap:6px; }
.fields { display:grid; grid-template-columns:minmax(0,1fr) minmax(125px,32%); gap:12px; margin:12px 0 20px; }
.scope-title { display:flex; align-items:center; justify-content:space-between; font-size:12px; }
.scope-title span { color:var(--accent); }
.picker { display:grid; grid-template-columns:minmax(100px,32%) minmax(0,1fr) auto; gap:8px; margin:8px 0; }
.choices { border-block:1px solid var(--line-strong); min-height:72px; max-height:clamp(128px,28vh,254px); overflow:auto; }
.choices label,.delivery { flex-direction:row; align-items:center; gap:10px; min-height:34px; font-size:13px; cursor:pointer; }
.choices label { padding:6px 8px; flex-wrap:wrap; gap:5px 10px; overflow-wrap:anywhere; }
.choices label:hover { background:var(--raised); }
.choices span { flex:1; min-width:80px; }
.choices label.picked { background:var(--accent-soft); }
.choices label.locked { cursor:default; color:var(--hint); }
.choices code,.choices small { font-size:12px; color:var(--hint); }
.choices p { padding:14px; text-align:center; }
p { margin:6px 0 0; font-size:12px; line-height:1.6; color:var(--hint); }
.delivery { margin-top:10px; }
.delivery+p { margin:0 0 0 25px; }
.caution,.choices .caution { color:var(--warning); }
.actions { position:sticky; bottom:0; background:var(--overlay); display:flex; align-items:center; justify-content:flex-end; gap:8px; padding:14px 0 16px; }
.actions span { color:var(--danger); margin-right:auto; overflow-wrap:anywhere; font-size:12px; }
.actions button { flex:none; }
@media(max-width:420px) {
  .limit-head,.limit-row { grid-template-columns:64px repeat(2,minmax(0,1fr)) 36px; gap:5px; }
  .limit-row input[type=number] { padding:4px; }
  .watch-editor { padding:0 12px; }
  .fields,.picker { grid-template-columns:1fr; gap:6px; }
  .actions { flex-wrap:wrap; }
}
@media(max-height:560px) {
  .pages { margin:4px 0 6px; padding-bottom:4px; }
  .limit-head,.limit-row { padding-block:4px; }
  .dialog-header { padding-top:10px; }
  .fields { margin:8px 0 12px; }
  .choices { max-height:106px; }
  .delivery { margin-top:6px; }
  .actions { padding:8px 0 10px; }
}
</style>
