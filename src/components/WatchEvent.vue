<script setup>
import {computed,onMounted,ref,watch} from 'vue'
import {Activity,CheckCheck,History,ShieldCheck,X} from 'lucide-vue-next'
import {watchRules,notificationLabels} from '../../electron/inspection-alerts.mjs'
import {formatReading,resourceKeys} from '../../electron/resource-alerts.mjs'
import DiagnosticReview from './DiagnosticReview.vue'
import IncidentWork from './IncidentWork.vue'
import {logCounts,countSummary} from '../../electron/incident-context.mjs'
const props=defineProps({event:Object,snapshot:Object})
const emit=defineEmits(['close','monitor','quiet','terminal'])
const dialog=ref(null),error=ref(''),busy=ref(false),draft=ref(null)
const related=ref(false),snippet=ref('')
const work=ref(null), discard=ref(null), pending=ref('')
function leave(action) {
  if (work.value?.saving) return
  if (!work.value?.dirty) { emit(action);return }
  pending.value=action
  if (!discard.value.open) discard.value.showModal()
}
function confirmLeave() {
  discard.value.close()
  emit(pending.value)
}
const counts=computed(()=>logCounts(snippet.value))
watch(()=>props.event.seq,()=>{related.value=false;snippet.value='';draft.value=null})
const trigger=computed(()=>props.event.kind==='alert'?props.event:props.event.trigger)
const recovery=computed(()=>props.event.kind==='recovery'?props.event:props.event.recovery)
const max=computed(()=>Math.max(1,props.event.high||0,...(props.event.samples||[]).map(s=>s.value)))
const value=n=>formatReading(props.event.rule,n)
const date=t=>t?new Date(t*1000).toLocaleString('zh-CN',{hour12:false}):'—'
async function run(action) {
  busy.value=true
  error.value=''
  try {
    if(action==='diagnose'){
      const seq=props.event.seq
      const next=await window.servers.incidentEvidence(seq,{related:related.value,counts:counts.value})
      if(seq===props.event.seq)draft.value=next
    }
    else await window.servers.acknowledgeWatch(props.event.ackRef || props.event.seq)
  }catch(e){error.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')}
  finally{busy.value=false}
}
onMounted(()=>dialog.value.showModal())
</script>
<template>
  <Teleport to="body">
    <dialog ref="dialog" class="incident" aria-label="告警复盘" @cancel.prevent="leave('close')">
      <header><History :size="18"/><h2>告警复盘</h2><button aria-label="关闭复盘" @click="leave('close')"><X :size="16"/></button></header>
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
      <IncidentWork ref="work" :event="event" :snapshot="snapshot"/>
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
      <p v-else-if="event.delivery">{{ event.origin === 'manual' ? '手动检查' : '自动检查' }} · {{notificationLabels[event.delivery]}}
        <time v-if="event.deliveryAt">{{date(event.deliveryAt)}}</time>
        <template v-if="event.delivery==='posted'"> · 实际显示取决于系统通知和免打扰设置。</template>
      </p>
      <p v-if="!event.server">原连接已变更，仅能查看留存记录。</p>
      <details v-else-if="!event.synthetic" class="context">
        <summary>补充复盘信息 · 可选{{related || counts ? '（已选择）' : ''}}</summary>
        <label><input type="checkbox" v-model="related"> 加入同一目标、计划前后 30 分钟的事件，最多 6 条</label>
        <label for="event-log">粘贴相关日志，在本机统计关键词</label>
        <textarea id="event-log" v-model="snippet" maxlength="4096" rows="3" spellcheck="false"
          placeholder="最多 4096 个字符，原文不会进入诊断摘要"/>
        <p v-if="counts">{{countSummary(counts)}} <button @click="snippet=''">清空日志</button></p>
      </details>
      <p v-if="error" role="alert">{{error}}</p>
      <footer>
        <button v-if="event.kind==='alert'&&!event.acknowledgedAt" :disabled="busy" @click="run('ack')"><CheckCheck :size="14"/>确认告警</button>
        <button v-if="event.canSilence" :disabled="busy" @click="leave('quiet')">限时静默</button>
        <template v-if="event.server">
          <button v-if="!event.synthetic" :disabled="busy" @click="run('diagnose')"><ShieldCheck :size="14"/>预览 AI 只读诊断</button>
          <button v-if="event.server.configStatus==='configured'" :disabled="busy" @click="leave('terminal')">打开终端</button>
          <button class="primary" :disabled="busy" @click="leave('monitor')"><Activity :size="14"/>查看事发时段</button>
        </template>
      </footer>
    </dialog>
    <dialog ref="discard" class="discard-note" aria-label="放弃处理记录">
      <h2>放弃未保存的修改？</h2>
      <p>当前处理状态或备注还没有保存到本机。</p>
      <footer>
        <button autofocus @click="discard.close()">继续编辑</button>
        <button @click="confirmLeave">放弃修改</button>
      </footer>
    </dialog>
    <DiagnosticReview v-if="draft" :draft="draft" @close="draft=null"/>
  </Teleport>
</template>
<style scoped>
.discard-note { width:min(370px,92vw); padding:20px; }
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
.context { margin-top:14px; color:var(--muted); font-size:12px; }
.context summary { color:var(--text); cursor:pointer; }
.context label { display:flex; gap:6px; align-items:center; margin:12px 0 6px; }
.context input { margin:0; width:16px; height:16px; }
.context textarea { width:100%; resize:vertical; font:inherit; color:var(--text); background:var(--canvas); border:1px solid var(--line); border-radius:6px; padding:8px; }
.context p { margin:6px 0; }
footer { justify-content:flex-end; margin-top:18px; padding-top:15px; border-top:1px solid var(--line); }
footer button { font-size:12px; padding:6px 10px; }
</style>
