<script setup>
import { computed, ref } from 'vue'
import { ChevronDown, ChevronRight } from 'lucide-vue-next'
import { serviceTimeline, pointNames } from '../../electron/service-health.mjs'
import { localDate } from '../../electron/service-view.mjs'
const props=defineProps({watch:Object,now:Number})
const open=ref(false), days=ref(1), selected=ref(-1)
const bins=computed(()=>serviceTimeline(props.watch,props.now,days.value))
const index=computed(()=>selected.value<0?bins.value.length-1:selected.value)
const current=computed(()=>bins.value[index.value])
const short=t=>localDate(t).slice(5,16)
const caption=b=>short(b.from)+' 至 '+short(b.to)+' · '+pointNames[b.code]+
  (b.gaps.length && b.code!=='gap'?' · 含中断':'')+' · '+b.points.length+' 条记录'
const receipts=computed(()=>props.watch.events.filter(e=>e.at>=current.value.from &&
  (e.at<current.value.to || index.value===bins.value.length-1 && e.at===current.value.to)))
</script>
<template>
  <div class="watch-timeline">
    <div class="head">
      <button :aria-expanded="open" @click="open=!open">
        <component :is="open?ChevronDown:ChevronRight" :size="14"/>监控历史
      </button>
      <template v-if="open">
        <button v-for="d in [1,7]" :key="d" :aria-pressed="days===d" @click="days=d;selected=-1">{{d===1?'24 小时':'7 天'}}</button>
      </template>
    </div>
    <template v-if="open">
      <div class="bars" role="group" aria-label="选择检查时段">
        <button v-for="(b,i) in bins" :key="i" :title="caption(b)" :data-point="b.code"
          :aria-label="caption(b)" :aria-pressed="i===index" @click="selected=i"><i :class="{mixed:b.gaps.length && b.code!=='gap'}"/></button>
      </div>
      <div class="scale"><span>{{short(bins[0].from)}}</span><span>每格 {{days===1?1:6}} 小时</span><span>现在</span></div>
      <div class="legend">
        <span v-for="k in ['g','b','u','gap','p','empty']" :key="k" :data-point="k">
          <i/>{{k==='u'?'失联或待核对':pointNames[k]}}
        </span>
      </div>
      <div class="detail">
        <strong>{{caption(current)}}</strong>
        <div v-for="gap in current.gaps" :key="gap.from" class="gap">检查中断 · {{short(gap.from)}} 至 {{short(gap.to)}}</div>
        <div v-for="e in receipts" :key="e.at">{{localDate(e.at)}} · {{e.kind==='alert'?'确认异常':'确认恢复'}}</div>
        <div v-if="current.points.length" class="points">
          <span v-for="(p,i) in current.points" :key="i" :data-point="p.code"><i/>{{localDate(p.at).slice(-8)}} {{pointNames[p.code]}}</span>
        </div>
        <div v-else>此时段没有后台读数，无法判断服务状态。</div>
      </div>
    </template>
  </div>
</template>
<style scoped>
.watch-timeline{margin-top:10px;color:var(--secondary);font-size:12px}
.head,.scale,.legend,.legend span,.points,.points span{display:flex;align-items:center;gap:6px;flex-wrap:wrap}
.head button{min-height:30px;gap:4px;background:transparent;border-color:transparent;font-size:13px;padding:3px 7px}
.head button:first-child{padding-left:0;margin-right:auto}
.head button[aria-pressed=true]{background:var(--accent-soft);color:var(--accent)}
.bars{display:flex;margin:7px 0 3px}
.bars button{flex:1;padding:3px 1px;min-width:0;border:0;background:transparent;border-radius:3px}
.bars button[aria-pressed=true],.bars button:hover{box-shadow:inset 0 0 0 1px var(--accent)}
i{display:block;border-radius:2px;background:var(--fill,var(--line-strong));width:9px;height:9px}
.bars i{height:22px;width:100%}
.bars i.mixed{background:repeating-linear-gradient(125deg,var(--fill) 0 4px,transparent 4px 6px)}
[data-point=g]{--fill:var(--success)}
[data-point=b]{--fill:var(--danger)}
[data-point=w],[data-point=e],[data-point=u]{--fill:var(--warning)}
[data-point=s],[data-point=p]{--fill:var(--muted)}
[data-point=gap]{--fill:repeating-linear-gradient(125deg,var(--warning) 0 2px,transparent 2px 4px)}
.scale{justify-content:space-between}
.legend,.points{gap:5px 13px;margin:8px 0}
.detail{line-height:1.7;padding:9px 11px;background:var(--canvas);border-radius:6px;max-height:170px;overflow:auto}
.detail strong{font-weight:500;color:var(--text)}
.points{font-variant-numeric:tabular-nums}
.gap{color:var(--warning)}
</style>
