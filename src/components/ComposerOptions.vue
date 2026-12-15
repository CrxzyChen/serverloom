<script setup>
import { computed, nextTick, ref } from 'vue'
import { Plus, Bot, ListChecks, Cpu, Brain, ChevronDown, RefreshCw, Shield, ShieldCheck, ShieldAlert, LockKeyhole, Check } from 'lucide-vue-next'
const props=defineProps({settings:Object,models:Array,modes:Array,loading:Boolean,error:String,saving:Boolean,attaching:Boolean})
const emit=defineEmits(['settings','refresh','attach'])
const menu=ref('')
const permissionButton = ref(null)
const permissionMenu = ref(null)
const permissionModes = [
  { value: 'default', label: '标准权限', icon: Shield, description: '服务器和定时任务工具可直接运行。Codex 发起的本机审批需确认。' },
  { value: 'approval', label: '逐次审批', icon: ShieldCheck, description: '固定只读检查直接运行。执行远程命令、更改配置等操作需逐次批准。' },
  { value: 'readonly', label: '只读检查', icon: LockKeyhole, description: '仅允许检查连接、硬件等固定查询。禁止任意远程命令和本机提权。' },
  { value: 'full', label: '完全访问权限', icon: ShieldAlert, description: '使用当前 Windows 账户的文件和网络权限运行本机操作，关闭沙箱及逐次审批。' },
]
const permission = computed(() => permissionModes.find(option => option.value === props.settings.permissionMode) || permissionModes[0])
const permissionTitle = computed(() => props.settings.mode === 'plan'
  ? `权限模式 · ${permission.value.label}（Agent 生效，Plan 只读）`
  : `权限模式 · ${permission.value.label}`)
const model=computed(()=>props.models.find(m=>m.model===props.settings.model))
const effortLabels={none:'无',minimal:'极低',low:'低',medium:'中',high:'高',xhigh:'更高',max:'最高',ultra:'Ultra',persistent:'持续推理'}
function toggle(which){menu.value=menu.value===which?'':which}
function choose(patch){emit('settings',patch);menu.value=''}
async function openPermissions() {
  menu.value = 'permission'
  await nextTick()
  permissionMenu.value?.querySelector('[aria-checked="true"]')?.focus()
}
function closePermissions() {
  menu.value = ''
  permissionButton.value?.focus()
}
function permissionKey(event) {
  if (event.key === 'Escape') {
    event.stopPropagation()
    closePermissions()
    return
  }
  const items = [...permissionMenu.value.querySelectorAll('button')]
  const index = items.indexOf(event.target)
  const positions = { ArrowDown: (index + 1) % items.length, ArrowUp: (index + items.length - 1) % items.length, Home: 0, End: items.length - 1 }
  if (Object.hasOwn(positions, event.key)) {
    event.preventDefault()
    items[positions[event.key]].focus()
  }
}
function choosePermission(value) {
  closePermissions()
  if (value !== props.settings.permissionMode) emit('settings', { permissionMode: value })
}
</script>
<template><div class="composer-options" @keydown.esc="menu = ''" @focusout="event => { if (!event.currentTarget.contains(event.relatedTarget)) menu = '' }">
<button type="button" class="compose-option attach-option" aria-label="添加附件" title="添加附件 · 支持拖入文件和粘贴截图" :disabled="attaching" @click="emit('attach')"><Plus :size="16"/><span class="option-label">{{ attaching?'添加中':'附件' }}</span></button>
<div class="option-anchor"><button type="button" class="compose-option" :aria-expanded="menu==='mode'" aria-label="选择工作模式" :title="settings.mode==='plan'?'Plan · 规划模式':'Agent · 执行模式'" :disabled="saving||!models.length" @click="toggle('mode')"><ListChecks v-if="settings.mode==='plan'" :size="15"/><Bot v-else :size="15"/><span class="option-label">{{ settings.mode==='plan'?'Plan':'Agent' }}</span><ChevronDown class="option-chevron" :size="11"/></button><div v-if="menu==='mode'" class="composer-menu" role="menu"><button v-for="mode in modes" :key="mode.mode" type="button" role="menuitemradio" :aria-checked="settings.mode===mode.mode" @click="choose({mode:mode.mode})">{{ mode.mode==='plan'?'Plan · 先研究并制定计划':'Agent · 执行任务' }}</button></div></div>
<div class="option-anchor permission-option" @focusout="event => { if (menu === 'permission' && !event.currentTarget.contains(event.relatedTarget)) menu = '' }">
  <button ref="permissionButton" type="button" class="compose-option" aria-label="选择权限模式" aria-haspopup="menu"
    :aria-expanded="menu === 'permission'" :title="permissionTitle" :disabled="saving || !model"
    @click="menu === 'permission' ? closePermissions() : openPermissions()" @keydown.down.prevent="openPermissions" @keydown.up.prevent="openPermissions">
    <component :is="permission.icon" :size="15" :class="{ 'permission-full': permission.value === 'full' && settings.mode !== 'plan' }"/><span class="option-label">{{ permission.label }}</span><ChevronDown class="option-chevron" :size="11"/>
  </button>
  <div v-if="menu === 'permission'" ref="permissionMenu" class="composer-menu permission-menu" role="menu" aria-label="权限模式" @keydown="permissionKey">
    <small v-if="settings.mode === 'plan'" class="permission-note">Plan 仅执行只读检查。所选权限在 Agent 模式下生效。</small>
    <button v-for="option in permissionModes" :key="option.value" type="button" role="menuitemradio" tabindex="-1"
      :aria-checked="permission.value === option.value" @click="choosePermission(option.value)">
      <span class="permission-title">{{ option.label }}<Check v-if="permission.value === option.value" :size="14"/></span>
      <small>{{ option.description }}</small>
    </button>
  </div>
</div>
<div class="option-anchor model-option"><button type="button" class="compose-option" aria-label="选择模型" :aria-expanded="menu==='model'" :title="model?.displayName||error||'获取模型'" :disabled="saving" @click="toggle('model')"><Cpu :size="15"/><span class="option-label">{{ loading?'加载中':model?.displayName||settings.model||'选择模型' }}</span><ChevronDown class="option-chevron" :size="11"/></button><div v-if="menu==='model'" class="composer-menu model-menu" role="menu"><p v-if="error" role="alert">{{ error }}</p><button type="button" @click="emit('refresh')"><RefreshCw :size="13"/>{{ loading?'正在刷新':'刷新模型列表' }}</button><button v-for="item in models" :key="item.id" type="button" role="menuitemradio" :aria-checked="settings.model===item.model" :title="item.description" @click="choose({model:item.model})"><strong>{{ item.displayName }}</strong><small>{{ item.description }}</small></button></div></div>
<div class="option-anchor"><button type="button" class="compose-option" aria-label="选择推理强度" :aria-expanded="menu==='effort'" :title="'推理强度：'+(effortLabels[settings.effort]||settings.effort||'默认')" :disabled="saving||!model" @click="toggle('effort')"><Brain :size="15"/><span class="option-label">{{ effortLabels[settings.effort]||settings.effort||'默认' }}</span><ChevronDown class="option-chevron" :size="11"/></button><div v-if="menu==='effort'" class="composer-menu effort-menu" role="menu"><button v-for="item in model?.supportedReasoningEfforts" :key="item.reasoningEffort" type="button" role="menuitemradio" :aria-checked="settings.effort===item.reasoningEffort" :title="item.description" @click="choose({effort:item.reasoningEffort})">{{ effortLabels[item.reasoningEffort]||item.reasoningEffort }}<small>{{ item.description }}</small></button></div></div>
</div></template>
