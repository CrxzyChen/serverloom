<script setup>
import {ref,computed,onMounted,onBeforeUnmount} from 'vue'
import {BellOff,X} from 'lucide-vue-next'
import {watchRules} from '../../electron/inspection-alerts.mjs'
import {resourceKeys} from '../../electron/resource-alerts.mjs'
const props=defineProps({plan:Object,servers:Array,preset:Object,observedAt:Number})
const emit=defineEmits(['close'])
const dialog=ref(null),busy=ref(false),error=ref('')
const rule=ref(props.preset?.rule||''),serverId=ref(props.preset?.serverId||'')
const mode=ref('quiet'),minutes=ref(60)
const local=t=>new Date(t-new Date(t).getTimezoneOffset()*60000).toISOString().slice(0,16)
const begin=ref(local(Date.now())),until=ref(local(Date.now()+3600000))
const clockOffset=Math.max(0,(props.observedAt||0)-Date.now()/1000)
const now=ref(Date.now()/1000+clockOffset)
const date=at=>new Date(at*1000).toLocaleString('zh-CN',{month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false})
const name=id=>props.servers.find(s=>s.id===id)?.name||'已移除'
const targets=computed(()=>props.plan.targets.filter(t=>!t.invalid))
const windows=computed(()=>(props.plan.silences||[]).filter(w=>w.end>now.value).sort((a,b)=>a.start-b.start))
const keys=computed(()=>Object.keys(watchRules).filter(k=>!resourceKeys.includes(k)||props.plan.thresholds?.[k]))
const revision=props.plan.revision
async function submit(cancel) {
  if(busy.value)return
  busy.value=true
  error.value=''
  try {
    const maintenance=mode.value==='maintenance'
    const target=targets.value.find(t=>t.id===serverId.value)
    const input=cancel?{cancel}:{maintenance,rule:rule.value,serverId:serverId.value,connectionVersion:target?.connectionVersion,
      start:maintenance?new Date(begin.value).getTime()/1000:undefined,
      end:maintenance?new Date(until.value).getTime()/1000:Math.floor(Date.now()/1000+clockOffset)+minutes.value*60}
    await window.servers.silenceWatch({id:props.plan.id,revision,...input})
    if(!cancel)emit('close')
  } catch(e){error.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')}
  finally{busy.value=false}
}
let timer
onMounted(()=>{dialog.value.showModal();timer=setInterval(()=>now.value=Date.now()/1000+clockOffset,10000)})
onBeforeUnmount(()=>clearInterval(timer))
</script>
<template>
  <Teleport to="body">
    <dialog ref="dialog" class="quiet" aria-label="静默与维护" @cancel.prevent="emit('close')">
      <header><BellOff :size="18"/><h2>静默与维护</h2><button aria-label="关闭静默设置" @click="emit('close')"><X :size="16"/></button></header>
      <p>{{plan.name}} · 继续检查并记录异常和恢复。窗口期间暂停对应的桌面通知，结束后不补发。</p>
      <section v-if="windows.length">
        <div class="row" v-for="w in windows" :key="w.id">
          <div><strong>{{w.serverId?name(w.serverId):'全部主机'}} · {{watchRules[w.rule]||'全部规则'}}</strong>
            <span>{{w.maintenance?'维护':'静默'}} · {{date(w.start)}} 至 {{date(w.end)}}</span>
          </div>
          <button :disabled="busy" @click="submit(w.id)">{{w.start>now?'取消窗口':'提前结束'}}</button>
        </div>
      </section>
      <form @submit.prevent="submit()">
        <div class="modes">
          <button type="button" :aria-pressed="mode==='quiet'" @click="mode='quiet'">立即静默</button>
          <button type="button" :aria-pressed="mode==='maintenance'" @click="mode='maintenance'">维护窗口</button>
        </div>
        <div class="fields">
          <label>静默主机<select v-model="serverId"><option value="">计划内全部主机</option><option v-for="t in targets" :key="t.id" :value="t.id">{{name(t.id)}}</option></select></label>
          <label>静默规则<select v-model="rule"><option value="">全部规则</option><option v-for="k in keys" :key="k" :value="k">{{watchRules[k]}}</option></select></label>
          <template v-if="mode==='maintenance'">
            <label>开始时间（本机）<input type="datetime-local" v-model="begin" required/></label>
            <label>结束时间（本机）<input type="datetime-local" v-model="until" required/></label>
          </template>
          <label v-else>静默时长<select v-model="minutes"><option v-for="n in [15,30,60,120,240,480,1440]" :key="n" :value="n">{{n<60?n+' 分钟':n/60+' 小时'}}</option></select></label>
        </div>
        <p v-if="!plan.desktop">当前计划仅在应用内记录事件，启用桌面通知后窗口才会影响提醒。</p>
        <p role="alert" v-if="error">{{error}}</p>
        <footer><button type="button" @click="emit('close')">取消</button><button class="primary" :disabled="busy||revision!==plan.revision||!targets.length">{{mode==='quiet'?'开始静默':'添加维护窗口'}}</button></footer>
      </form>
    </dialog>
  </Teleport>
</template>
<style scoped>
.quiet { width:min(540px,94vw); font-size:13px; max-height:86dvh; overflow:auto; padding:20px; }
header,footer,.modes,.row { display:flex; align-items:center; gap:8px; }
h2 { font-size:16px; margin:0; }
header>svg { color:var(--accent); }
header button,.row button { margin-left:auto; flex:none; }
p,.row span { font-size:12px; line-height:1.7; color:var(--text); opacity:.85; margin:10px 0; overflow-wrap:anywhere; }
.row span { display:block; margin:3px 0 0; }
.row { padding:10px 12px; background:var(--canvas); border-bottom:1px solid var(--line); overflow-wrap:anywhere; }
section { max-height:175px; overflow:auto; margin-bottom:14px; }
.modes { border-bottom:1px solid var(--line); padding-bottom:10px; margin:15px 0; }
.modes button[aria-pressed=true] { color:var(--accent); background:var(--accent-soft); }
.fields { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(204px,100%),1fr)); gap:14px; }
label { display:flex; flex-direction:column; min-width:0; font-size:12px; gap:7px; }
input,select { width:100%; min-width:0; font-size:13px; }
[role=alert] { color:var(--warning); }
footer { margin-top:20px; justify-content:flex-end; }
</style>
