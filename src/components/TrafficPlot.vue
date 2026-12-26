<script setup>
import { computed, ref, watch } from 'vue'
import { bytes, chartGeometry, trafficSamples } from '../lib/monitor.mjs'
import ChartFill from './ChartFill.vue'

const props = defineProps({ rx: Object, tx: Object, interval: Number, maximum: Number, eventX: Number })
const charts = computed(() => [props.rx, props.tx].map((data,i) => ({
  name: i ? 'chart-tx' : 'chart-rx',
  color: i ? 'var(--veil-blue)' : 'var(--v-accent)',
  ...chartGeometry(data, props.maximum, props.interval)
})))
const samples = computed(() => trafficSamples(props.rx, props.tx))
const scale = computed(() => props.rx || props.tx)
const index = ref(-1)
const point = computed(() => samples.value[index.value])
const cursor = computed(() => {
  if (!point.value) return null
  const {from,to} = scale.value
  return Math.min(600, Math.max(0, (point.value.time-from)/Math.max(1,to-from)*600))
})
watch(samples, () => { index.value = -1 })

function hover(event) {
  const values = samples.value
  if (!values.length) return
  const rect = event.currentTarget.getBoundingClientRect()
  const {from,to,stepSeconds} = scale.value
  const time = from + (event.clientX-rect.left)/rect.width*(to-from)
  let lo = 0, hi = values.length-1
  while (lo < hi) {
    const mid = Math.floor((lo+hi)/2)
    if (values[mid].time < time) lo = mid+1
    else hi = mid
  }
  if (lo && time-values[lo-1].time < values[lo].time-time) lo--
  const tolerance = Math.max(stepSeconds || 0, props.interval || 0, 1)
  index.value = Math.abs(values[lo].time-time) <= tolerance ? lo : -1
}
function move(direction) {
  const last = samples.value.length-1
  if (last < 0) return
  index.value = index.value < 0 ? (direction < 0 ? last : 0)
    : Math.min(last, Math.max(0,index.value+direction))
}
</script>

<template>
  <div class="traffic-plot">
    <svg viewBox="0 0 600 190" preserveAspectRatio="none" role="img" tabindex="0"
      aria-label="历史网卡接收和发送速率，断档不连接，左右方向键查看读数"
      @pointermove="hover" @pointerleave="index=-1" @blur="index=-1" @keydown.esc="index=-1"
      @keydown.left.prevent="move(-1)" @keydown.right.prevent="move(1)">
      <path d="M0 170H600 M0 132.5H600 M0 95H600 M0 57.5H600 M0 20H600" class="chart-grid"/>
      <ChartFill v-for="chart in charts" :key="chart.name" :areas="chart.areas" :color="chart.color"/>
      <line v-if="eventX!=null" :x1="eventX" :x2="eventX" y1="12" y2="178" stroke="var(--warning)" stroke-dasharray="4 4"/>
      <template v-for="chart in charts" :key="chart.name">
        <polyline v-for="(line,i) in chart.lines" :key="'line'+i" :points="line" :class="chart.name"/>
        <circle v-for="(dot,i) in chart.dots" :key="'dot'+i" :cx="dot[0]" :cy="dot[1]" r="2" :class="chart.name"/>
      </template>
      <line v-if="point" :x1="cursor" :x2="cursor" y1="10" y2="175" stroke="var(--muted)" stroke-dasharray="3 3"/>
    </svg>
    <output v-if="point" :class="{left:cursor>300}">
      <time>{{ new Date(point.time*1000).toLocaleString('zh-CN',{hour12:false}) }}</time>
      <span>接收　{{bytes(point.rx,true)}}</span>
      <span>发送　{{bytes(point.tx,true)}}</span>
    </output>
  </div>
</template>

<style scoped>
.traffic-plot { position: relative; cursor: crosshair }
output {
  display: grid; position: absolute; top: 6px; right: 8px; gap: 3px;
  max-width: calc(100% - 16px); padding: 10px 13px; pointer-events: none;
  border: 1px solid var(--edge); border-radius: 11px;
  color: var(--accent); background: var(--menu); box-shadow: var(--v-shadow);
  font-size: 12px; font-variant-numeric: tabular-nums;
}
output.left { left: 8px; right: auto }
time { color: var(--secondary); font-size: 11px }
span:last-child { color: var(--veil-blue) }
</style>
