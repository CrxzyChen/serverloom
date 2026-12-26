<script setup>
import { computed } from 'vue'
import { ArrowUp } from 'lucide-vue-next'
import { resources, resourceKeys, formatReading } from '../../electron/resource-alerts.mjs'

const props = defineProps({ readings: Object, thresholds: Object, configuredOnly: Boolean })
const values = computed(() => resourceKeys.filter(key => !props.configuredOnly || props.thresholds?.[key]).map(key => {
  const rule = props.thresholds?.[key], sample = props.readings?.[key]
  const hot = !!rule && sample?.value >= rule.high
  const name = resources[key].label, value = formatReading(key, sample?.value, rule)
  const source = sample?.source || ''
  const limits = rule ? '告警 ≥ ' + formatReading(key, rule.high) + '，恢复 ≤ ' + formatReading(key, rule.clear) : ''
  const description = [name, source, value === '—' ? '暂无有效采样' : value, limits, sample?.partial && '部分设备暂无有效读数'].filter(Boolean).join(' · ')
  const percent = resources[key].unit === '%' && Number.isFinite(sample?.value)
    ? Math.min(100, Math.max(0, sample.value)) : null
  return { key, name, source, value, hot, description, percent, partial: sample?.partial }
}))
</script>
<template>
  <dl class="resource-readings" aria-label="资源采样">
    <div v-for="item in values" :key="item.key" :class="{exceeded:item.hot}" :title="item.description" :data-metric="item.key">
      <dt>{{ item.name }}<span v-if="item.source">{{ item.source }}</span></dt>
      <dd><ArrowUp v-if="item.hot" :size="13" aria-label="达到告警值"/>{{ item.value }}<small v-if="item.partial">部分</small></dd>
      <div v-if="item.percent !== null" class="usage-track" aria-hidden="true">
        <i :style="{ width: item.percent + '%' }" />
      </div>
    </div>
  </dl>
</template>
<style scoped>
.resource-readings { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,104px),1fr)); gap:8px 12px; grid-column:1/-1; margin:4px 0 0; min-width:0; line-height:1.5; font-variant-numeric:tabular-nums; }
.resource-readings>div { min-width:0; }
dt,dd { display:flex; gap:5px; align-items:center; min-width:0; margin:0; }
dt { font-size:12px; color:color-mix(in srgb,var(--text) 42%,var(--muted)); white-space:nowrap; }
dt span { overflow:hidden; text-overflow:ellipsis; }
dd { color:var(--text); font-size:13px; font-weight:500; overflow-wrap:anywhere; flex-wrap:wrap; }
.exceeded dd,small { color:var(--warning); }
small { font-size:11px; }
.usage-track { height: 4px; max-width: 90px; margin-top: 5px; background: var(--line); border-radius: 3px; overflow: hidden }
.usage-track i { display: block; height: 100%; background: var(--v-accent); border-radius: inherit }
[data-metric=memory] i { background: var(--veil-blue) }
[data-metric=disk] i { background: var(--veil-violet) }
.exceeded .usage-track i { background: var(--danger) }
</style>
