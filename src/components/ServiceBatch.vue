<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { X } from 'lucide-vue-next'
import { quietMinutes, maintenance } from '../../electron/service-health.mjs'
import { titles } from '../../electron/service-view.mjs'

const props=defineProps({preview:Object, busy:Boolean})
const emit=defineEmits(['cancel','apply'])
const dialog=ref(null), host=ref(''), scope=ref('one'), minutes=ref(60)
const {rows,anchor,at}=props.preview
const hosts=[...new Map(rows.map(r=>[r.key,r.host])).entries()]
const actions=[
  ['enable','启用并通知',w=>!w?.enabled],
  ['record','启用仅记录',w=>!w?.enabled],
  ['pause','暂停监控',w=>w?.enabled],
  ['notify','开启通知',w=>w?.enabled && !w.notify],
  ['mute','仅记录',w=>w?.enabled && w.notify],
  ['quiet','维护静默',w=>w?.enabled],
  ['end','结束静默',w=>w?.enabled && maintenance(w,at)]
].filter(([key,,test])=>(!anchor || key==='quiet' || key==='end') && rows.some(r=>test(r.watch)))
const action=ref(anchor && maintenance(anchor.watch,at)?'end':actions[0][0])
const current=computed(()=>actions.find(([key])=>key===action.value))
const eligible=computed(()=>rows.filter(r=>(!host.value || r.key===host.value) &&
  (!anchor || scope.value==='host' || anchor.uid===r.uid) && current.value[2](r.watch)))
const chosen=ref([])
watch(eligible,list=>{chosen.value=list.map(r=>r.uid)},{immediate:true})
const selected=computed(()=>eligible.value.filter(r=>chosen.value.includes(r.uid)))
const count=computed(()=>new Set(selected.value.map(r=>r.key)).size)
const starts=computed(()=>['enable','record'].includes(action.value))
const quiet=computed(()=>['quiet','end'].includes(action.value))
function apply(){
  if(!selected.value.length || props.busy) return
  emit('apply',{rows:selected.value,action:quiet.value?'maintenance':action.value,
    value:action.value==='quiet'?minutes.value:0,label:current.value[1]})
}
onMounted(()=>dialog.value.showModal())
</script>
<template>
  <dialog ref="dialog" class="watch-batch" aria-labelledby="watch-title" @cancel.prevent="!busy && emit('cancel')">
    <header>
      <h2 id="watch-title">{{anchor?'维护静默':'批量管理监控'}}</h2>
      <button :disabled="busy" aria-label="关闭监控预览" @click="emit('cancel')"><X :size="16"/></button>
    </header>
    <div class="options">
      <label v-if="anchor">范围
        <select v-model="scope" aria-label="静默范围">
          <option value="one">仅此服务</option><option value="host">此主机当前监控项</option>
        </select>
      </label>
      <label v-else>主机
        <select v-model="host" aria-label="预览主机">
          <option value="">当前筛选内全部主机</option>
          <option v-for="[key,h] of hosts" :key="key" :value="key">{{h.name}} · {{h.host}}</option>
        </select>
      </label>
      <label>操作
        <select v-model="action" aria-label="监控操作">
          <option v-for="[key,label] in actions" :key="key" :value="key">{{label}}</option>
        </select>
      </label>
      <label v-if="action==='quiet'">时长
        <select v-model="minutes" aria-label="静默时长">
          <option v-for="m in quietMinutes" :key="m" :value="m">{{m<60?m+' 分钟':m/60+' 小时'}}</option>
        </select>
      </label>
    </div>
    <p v-if="starts">授权 NodeTern 运行时每 15 分钟通过 SSH 只读查询所选服务的来源。隐藏窗口后继续，退出或暂停调度后停止。连续两次异常或恢复才确认，长时间中断单独记录。</p>
    <p v-else-if="quiet">继续检查并保留记录，静默期间不发送系统提醒。到期或提前结束后只提醒新事件。静默只适用于下方勾选项。</p>
    <p v-else-if="action==='pause'">停止所选服务的后台检查，保留变化记录和未恢复的告警。</p>
    <p v-else>继续后台检查。通知仅显示数量，维护静默仍然有效。以往事件不会补发。</p>
    <div class="summary">
      <strong>已选 {{count}} 台主机 · {{selected.length}} / {{eligible.length}} 项</strong>
      <button v-if="eligible.length>1" @click="chosen=chosen.length===eligible.length?[]:eligible.map(r=>r.uid)">
        {{chosen.length===eligible.length?'取消全选':'全选'}}
      </button>
    </div>
    <div class="selection" aria-label="确认监控清单">
      <p v-if="!eligible.length">当前范围没有适用的服务。</p>
      <label v-for="r in eligible" :key="r.uid">
        <input type="checkbox" :value="r.uid" v-model="chosen"/>
        <span><strong>{{r.name}}</strong> · {{titles[r.kind]}}{{r.kind==='docker'?' · '+r.id.slice(0,12):''}}
          <small>{{r.host.name}} · {{r.host.host}}{{r.watch?.since?' · 未恢复':''}}{{maintenance(r.watch,at)?' · 静默中':''}}</small>
        </span>
      </label>
    </div>
    <footer>
      <button :disabled="busy" @click="emit('cancel')">取消</button>
      <button class="primary" :disabled="!selected.length || busy" @click="apply">确认{{current[1]}} · {{selected.length}} 项</button>
    </footer>
  </dialog>
</template>
<style scoped>
.watch-batch{width:min(550px,94vw);max-width:94vw;max-height:94vh;box-sizing:border-box;padding:17px 19px;border:1px solid var(--line-strong);border-radius:10px;background:var(--surface);color:var(--text);font-size:13px;overflow:auto}
.watch-batch::backdrop{background:rgb(0 0 0 / 45%)}
header,footer,.summary,.options,.selection label{display:flex;align-items:center;gap:8px;justify-content:space-between}
h2{font-size:17px;margin:0;font-weight:550}
header button,.summary button{background:transparent;border:0}
button,select{min-height:31px;font:inherit}
.options{align-items:stretch;flex-wrap:wrap;margin:13px 0 10px}
.options label{display:grid;gap:5px;flex:1 1 103px;min-width:0;color:var(--secondary)}
.options label:first-child{flex-grow:2}
select{width:100%;min-width:0;text-overflow:ellipsis}
p,small{margin:8px 0;color:var(--secondary);font-size:12px;line-height:1.65}
.summary{min-height:32px}
.summary button{color:var(--accent)}
.selection{max-height:34vh;overflow:auto;border-block:1px solid var(--line)}
.selection label{flex-direction:row;justify-content:flex-start;overflow-wrap:anywhere;cursor:pointer;padding:9px 4px;margin:0}
.selection label+label{border-top:1px solid var(--line)}
.selection label:hover{background:var(--overlay)}
input{width:16px;height:16px;flex:none;accent-color:var(--accent)}
small{display:block;margin:2px 0 0}
footer{justify-content:flex-end;padding-top:14px;flex-wrap:wrap}
</style>
