<script setup>
import {computed,ref} from 'vue'
import ChartFill from './ChartFill.vue'
import {chartGeometry} from '../lib/monitor.mjs'
import {resources,formatReading} from '../../electron/resource-alerts.mjs'
const props=defineProps({history:Object,focus:Object})
const emit=defineEmits(['settings'])
const gauge=computed(()=>props.history?.gauge)
const series=computed(()=>gauge.value?.series)
const points=computed(()=>series.value?.points.filter(p=>Number.isFinite(p.value))||[])
const chart=computed(()=>chartGeometry(series.value,100,props.history?.interval))
const peak=computed(()=>points.value.reduce((max,p)=>Math.max(max,p.peak),0))
const selected=ref(-1)
const point=computed(()=>points.value[selected.value]||points.value.at(-1))
const display=n=>formatReading(gauge.value.key,n)
const date=ts=>new Date(ts*1000).toLocaleString('zh-CN',{hour12:false})
const position=t=>600*(t-series.value.from)/(series.value.to-series.value.from)
function hover(e){
  const box=e.currentTarget.getBoundingClientRect()
  const x=(e.clientX-box.left)/box.width*600
  let distance=Infinity
  selected.value=-1
  for(const [index,p] of points.value.entries()){
    const dx=Math.abs(position(p.time)-x)
    if(dx<distance) {distance=dx;selected.value=index}
  }
}
function move(direction){
  const cur=selected.value<0?points.value.length-1:selected.value
  selected.value=Math.max(0,Math.min(points.value.length-1,cur+direction))
}
</script>
<template>
  <section class="gauge" aria-label="资源历史" v-if="gauge">
    <div class="heading">
      <strong>{{resources[gauge.key].label}}使用率趋势{{gauge.mount?' · '+gauge.mount:''}}</strong>
      <span v-if="points.length">区间峰值 {{display(peak)}}</span>
    </div>
    <p v-if="!gauge.supported" class="tool-caption">
      采集器未提供资源历史。升级至 0.1.0-alpha.5 或更新版本后开始记录，不补采之前的数据。
      <button @click="emit('settings')">查看升级设置</button>
    </p>
    <p v-else-if="!points.length" class="tool-caption">此时段没有该指标的有效历史记录。缺失样本不计为零。</p>
    <template v-else>
      <div class="plot">
        <aside aria-hidden="true"><span>100%</span><span>50%</span><span>0%</span></aside>
        <svg viewBox="0 0 600 190" preserveAspectRatio="none" role="img" :aria-label="resources[gauge.key].label+'使用率，方向键查看采样'" tabindex="0"
          @pointermove="hover" @pointerleave="selected=-1" @keydown.left.prevent="move(-1)" @keydown.right.prevent="move(1)">
          <path d="M0 170H600 M0 95H600 M0 20H600" class="chart-grid"/>
          <line v-if="focus" :x1="position(focus.at)" :x2="position(focus.at)" y1="12" y2="178" class="event-line"/>
          <ChartFill :areas="chart.areas" color="var(--v-accent)" />
          <polyline v-for="(line,i) in chart.lines" :key="i" :points="line" class="chart-rx"/>
          <circle v-for="(dot,i) in chart.dots" :key="'dot'+i" :cx="dot[0]" :cy="dot[1]" r="2.5" fill="var(--accent)"/>
          <circle v-if="point" :cx="Math.max(0,position(point.time))" :cy="170-point.value*1.5" r="4" fill="var(--text)"/>
        </svg>
      </div>
      <div class="bounds"><span>{{date(series.from)}}</span><span>{{date(series.to)}}</span></div>
      <div class="point" role="status" v-if="point">
        <time>{{date(point.time)}}</time><strong>均值 {{display(point.value)}}</strong>
        <span>峰值 {{display(point.peak)}}</span><span>{{point.samples}} 个样本 · 每 {{series.stepSeconds}} 秒汇总</span>
      </div>
      <p class="tool-caption">{{focus?'虚线为事件时间。':''}}移动鼠标或使用左右方向键查看读数，缺测区间留空。</p>
    </template>
  </section>
</template>
<style scoped>
.gauge { padding:16px 0 8px; border-bottom:1px solid var(--line); font-variant-numeric:tabular-nums; }
.heading,.bounds,.point { display:flex; align-items:center; justify-content:space-between; gap:8px; flex-wrap:wrap; font-size:12px; overflow-wrap:anywhere; }
.heading strong { font-size:14px; }
.plot { display:flex; align-items:stretch; gap:10px; margin:8px 0 0; }
.plot aside { display:flex; flex-direction:column; justify-content:space-between; text-align:right; font-size:11px; padding:12px 0; width:32px; }
.plot svg { display:block; flex:1; min-width:0; height:190px; cursor:crosshair; }
.event-line { stroke:var(--warning); stroke-width:1.5; stroke-dasharray:4 4; vector-effect:non-scaling-stroke; }
.bounds { font-size:11px; margin-left:42px; }
.point { background:var(--canvas); border-radius:6px; margin:14px 0 0; padding:10px; justify-content:flex-start; gap:12px; }
.point strong { color:var(--accent); }
</style>
