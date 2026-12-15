<script setup>
import {computed,onMounted,ref} from 'vue'
import {Activity,CheckCheck,History,ShieldCheck,X} from 'lucide-vue-next'
import {watchRules} from '../../electron/inspection-alerts.mjs'
import {formatReading,resourceKeys} from '../../electron/resource-alerts.mjs'
import DiagnosticReview from './DiagnosticReview.vue'
const props=defineProps({event:Object})
const emit=defineEmits(['close','monitor','quiet'])
const dialog=ref(null),error=ref(''),busy=ref(false),draft=ref(null)
const trigger=computed(()=>props.event.kind==='alert'?props.event:props.event.trigger)
const recovery=computed(()=>props.event.kind==='recovery'?props.event:props.event.recovery)
const max=computed(()=>Math.max(1,props.event.high||0,...(props.event.samples||[]).map(s=>s.value)))
const value=n=>formatReading(props.event.rule,n)
const date=t=>t?new Date(t*1000).toLocaleString('zh-CN',{hour12:false}):'—'
async function run(action) {
  busy.value=true
  error.value=''
  try {
    if(action==='diagnose')draft.value=await window.servers.incidentEvidence(props.event.seq)
    else await window.servers.acknowledgeWatch(props.event.seq)
  }catch(e){error.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')}
  finally{busy.value=false}
}
onMounted(()=>dialog.value.showModal())
</script>
<template>
  <Teleport to="body">
    <dialog ref="dialog" class="incident" aria-label="告警复盘" @cancel.prevent="emit('close')">
      <header><History :size="18"/><h2>告警复盘</h2><button aria-label="关闭复盘" @click="emit('close')"><X :size="16"/></button></header>
      <div class="identity">{{event.name}} · {{event.planName}}</div>
      <h3>{{watchRules[event.rule]}}<code v-if="event.source">{{event.source}}</code></h3>
      <div class="record" :class="{resolved:event.kind==='recovery'||event.recoveredAt}">
        <div><strong>触发</strong><time>{{date(event.since)}}</time>
          <span v-if="trigger?.value!=null">{{value(trigger.value)}} ≥ {{value(trigger.high)}}</span>
        </div>
        <div><strong>{{event.acknowledgedAt?'已确认':'未确认'}}</strong><time>{{date(event.acknowledgedAt)}}</time></div>
        <div><strong>{{recovery||event.recoveredAt?'已恢复':'无关联恢复记录'}}</strong><time>{{date(recovery?.at||event.recoveredAt)}}</time>
          <span v-if="recovery?.value!=null">{{value(recovery.value)}} ≤ {{value(recovery.clear)}}</span>
        </div>
      </div>
      <template v-if="event.samples?.length">
        <h4>事件前后采样 · 本机留存</h4>
        <div v-for="point in event.samples" :key="point.stamp" class="sample" :class="{selected:point.at===event.at}">
          <time>{{date(point.stamp)}}</time>
          <div><i :style="{width:point.value/max*100+'%'}" :class="{high:point.value>=event.high}"/></div>
          <strong>{{value(point.value)}}</strong>
        </div>
        <p>高亮显示本次事件的采样。缺测和重复采样不补点。</p>
      </template>
      <p v-else>{{resourceKeys.includes(event.rule)?'此记录未保留前后样本。':'此规则记录采集状态，不包含资源读数。'}}</p>
      <p v-if="event.silenced">本次事件处于{{event.silenced==='maintenance'?'维护窗口':'限时静默'}}内，未触发桌面通知。</p>
      <p v-if="!event.server">原连接已变更，仅能查看留存记录。</p>
      <p v-if="error" role="alert">{{error}}</p>
      <footer>
        <button v-if="event.kind==='alert'&&!event.acknowledgedAt" :disabled="busy" @click="run('ack')"><CheckCheck :size="14"/>确认告警</button>
        <button v-if="event.canSilence" :disabled="busy" @click="emit('quiet')">限时静默</button>
        <template v-if="event.server">
          <button :disabled="busy" @click="run('diagnose')"><ShieldCheck :size="14"/>预览 AI 只读诊断</button>
          <button class="primary" :disabled="busy" @click="emit('monitor')"><Activity :size="14"/>查看事发时段</button>
        </template>
      </footer>
    </dialog>
    <DiagnosticReview v-if="draft" :draft="draft" @close="draft=null"/>
  </Teleport>
</template>
<style scoped>
.incident { width:min(635px,94vw); max-height:88dvh; overflow:auto; padding:20px; font-size:13px; overflow-wrap:anywhere; font-variant-numeric:tabular-nums; }
header,footer,h3 { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
header>svg,.sample.selected { color:var(--accent); }
header button { margin-left:auto; }
h2,h3 { font-size:16px; margin:0; }
.identity,p { line-height:1.65; color:var(--text); opacity:.85; margin:14px 0 6px; font-size:12px; }
h4 { font-size:13px; margin:20px 0 8px; }
code { font-size:13px; color:var(--muted); }
.record { display:grid; grid-template-columns:repeat(auto-fit,minmax(145px,1fr)); padding:14px; background:var(--canvas); border:1px solid var(--line); border-radius:8px; margin:14px 0; gap:12px; }
.record>div { display:grid; gap:7px; align-content:start; }
.record>div:first-child strong,[role=alert] { color:var(--warning); }
.resolved>div:last-child strong { color:var(--success); }
.sample { display:grid; grid-template-columns:145px 1fr minmax(75px,auto); gap:10px; align-items:center; min-height:29px; }
time,.sample { font-size:12px; }
.sample.selected { background:var(--accent-soft); border-radius:4px; }
.sample>div { background:var(--raised); }
.sample i { display:block; height:6px; border-radius:3px; background:var(--accent); }
.sample i.high { background:var(--warning); }
.sample strong { text-align:right; }
footer { justify-content:flex-end; margin-top:18px; padding-top:15px; border-top:1px solid var(--line); }
footer button { font-size:12px; padding:6px 10px; }
</style>
