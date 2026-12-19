<script setup>
import { computed } from 'vue'
import { Radio } from 'lucide-vue-next'
import { categoryNames } from '../../electron/service-health.mjs'
const props=defineProps({counts:Object, selected:String, title:String, disabled:Boolean})
defineEmits(['select'])
const labels={...categoryNames,interrupted:'检查中断',quiet:'维护静默'}
const items=computed(()=>Object.entries(labels).filter(([key])=>props.counts?.[key] || props.selected===key))
</script>
<template>
  <section v-if="items.length" class="health-strip" :aria-label="title">
    <strong><Radio :size="15"/>{{title}}</strong>
    <button v-for="[key,label] in items" :key="key" :disabled="disabled"
      :data-health="key" :aria-pressed="selected===key" :aria-label="'筛选'+label+' '+counts[key]+' 项'"
      @click="$emit('select',key)">
      <i/>{{label}} <b>{{counts[key]}}</b>
    </button>
  </section>
</template>
<style scoped>
.health-strip,strong,button{display:flex;align-items:center;gap:6px}
.health-strip{margin-top:12px;padding:7px 9px;flex-wrap:wrap;gap:3px 5px;border:1px solid var(--line);border-radius:7px;background:var(--raised);font-size:12px}
strong{padding:4px 7px 4px 3px;color:var(--secondary);font-weight:500}
button{padding:3px 7px;min-height:29px;background:transparent;border:1px solid transparent;font-size:inherit;color:var(--text)}
b{font-variant-numeric:tabular-nums;font-weight:600}
i{border-radius:50%;width:6px;height:6px;background:var(--dot,var(--muted))}
[data-health=healthy]{--dot:var(--success)}
[data-health=alert],[data-health=lost]{--dot:var(--danger)}
[data-health=late],[data-health=interrupted],[data-health=uncertain],[data-health=pending]{--dot:var(--warning)}
[data-health=quiet],[data-health=interrupted]{border-color:var(--line-strong)}
button:hover:not(:disabled){background:var(--overlay)}
button[aria-pressed=true]{border-color:var(--accent);color:var(--accent);background:var(--accent-soft)}
</style>
