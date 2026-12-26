<script setup>
import { computed } from 'vue'
import { chartGeometry, bytes } from '../lib/monitor.mjs'

const props = defineProps({ data: Object, interval: Number })
const sets = [
  { name:'系统负载', keys:['load1','load5','load15'], labels:['1 分钟', '5 分钟', '15 分钟'] },
  { name:'内存', keys:['MemAvailable','MemTotal'], labels:['可用','总量'] }
]
const plots = computed(() => sets.map((set, index) => {
  const max = Math.max(1, ...set.keys.map(key => props.data.summary[key]?.max || 0))
  return { name: set.name, upper: index ? bytes(max) : max,
    lines: set.keys.map((key,i) => {
      const summary = props.data.summary[key]
      const value = summary ? (index ? bytes(summary.latest) : summary.latest) : '—'
      return { ...chartGeometry(props.data.systems[key], max, props.interval), label:set.labels[i], value, summary }
    }) }
}))
const date = t => new Date(t * 1000).toLocaleString('zh-CN', { hour12:false })
</script>
<template>
  <section class="comparison" aria-label="同一时段系统指标">
    <header><h3>系统指标对照</h3><span>固定区间 · {{ date(data.from) }} 至 {{ date(data.to) }}</span></header>
    <p v-if="!Object.keys(data.systems).length">未启用系统模块。本次只能核对网络数据。</p>
    <template v-else>
      <div v-for="plot in plots" :key="plot.name" class="plot">
        <div class="legend"><strong>{{ plot.name }}</strong><span v-for="(line,i) in plot.lines" :key="line.label" :class="'series'+i">{{ line.label }} {{ line.value }}</span></div>
        <template v-if="plot.lines.some(l => l.summary)">
          <svg viewBox="0 0 600 190" preserveAspectRatio="none" role="img" :aria-label="plot.name+'趋势，断档留空'">
            <path d="M0 20H600 M0 95H600 M0 170H600" stroke="var(--line)" fill="none"/>
            <g v-for="(line,i) in plot.lines" :key="line.label" :class="'series'+i">
              <polyline v-for="(path,j) in line.lines" :key="j" :points="path" stroke="currentColor" stroke-width="1.6" fill="none" vector-effect="non-scaling-stroke"/>
              <circle v-for="(dot,j) in line.dots" :key="'p'+j" :cx="dot[0]" :cy="dot[1]" r="3" fill="currentColor"/>
            </g>
          </svg>
          <p>纵轴上限 {{ plot.upper }} · 图例为各序列末次有效桶均值</p>
          <p v-for="line in plot.lines.filter(l => l.summary)" :key="line.label">
            {{ line.label }} · {{ line.summary.samples }} 个样本 · {{ date(line.summary.first) }} 至 {{ date(line.summary.last) }}
          </p>
        </template>
        <p v-else>区间内无有效样本</p>
      </div>
      <p v-if="data.memory">已对齐的可用内存占比 · 最近 {{ data.memory.latest }}% · 最低 {{ data.memory.min }}%</p>
    </template>
    <h3>异常线索</h3>
    <ul v-if="data.findings.length">
      <li v-for="(f,i) in data.findings" :key="i"><time v-if="f.time">{{ date(f.time) }} · </time>{{ f.text }}</li>
    </ul>
    <p v-else>有效样本未触发当前筛查规则。缺失样本不参与判断。</p>
    <p>负载为原始值，未按 CPU 核数归一。断档不连线，指标变化只能作为排查线索。</p>
  </section>
</template>
<style scoped>
.comparison { padding:16px 0; color:var(--muted); line-height:1.7; font-size:12px; overflow-wrap:anywhere; border-top:1px solid var(--line); }
.comparison h3, strong { color:var(--text); font-weight:550; }
.comparison h3 { margin:10px 0 4px; }
header, .legend { display:flex; align-items:baseline; gap:6px 16px; flex-wrap:wrap; }
.plot { padding:14px 0 10px; }
svg { width:100%; height:106px; display:block; }
.series0 { color:var(--accent); }
.series1 { color:var(--veil-violet); }
.series2 { color:var(--warning); }
ul { margin:5px 0 10px; padding-left:20px; color:var(--text); }
li::marker { color:var(--warning); }
time { color:var(--muted); }
</style>
