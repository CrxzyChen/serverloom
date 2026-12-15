<script setup>
import { computed, ref } from 'vue'
import { History, RefreshCw } from 'lucide-vue-next'
const props=defineProps({ rows:Array, servers:Map, busy:Boolean })
defineEmits(['refresh'])
const query=ref(''), filter=ref('all'), trace=ref('')
const names={server:'资产',recovery:'恢复',task:'任务',turn:'结果',approval:'审批',command:'命令',connection:'连接',hardware:'硬件',tool:'工具'}
const issue=row=>['unknown','failed','rejected','interrupted'].includes(row.phase)
function targets(row) {
  return (row.serverIds||[]).map(id=>{
    const live=props.servers.get(id), pin=row.targets?.find(t=>t.id===id)
    return !live || pin && (pin.version!==live.connectionVersion || pin.authorizationId!==(live.authorizationId||''))
      ? '原连接 '+id.slice(0,8) : live.name
  }).join('、')
}
const filtered=computed(()=>props.rows.filter(row=>{
  if(trace.value) return row.operationId===trace.value
  if(filter.value==='tool' && row.kind!=='tool' || filter.value==='issue' && !issue(row))return false
  return [row.title,row.detail,targets(row),row.operationId,row.runId].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())
}))
</script>
<template>
  <section class="history-page">
    <div class="eyebrow">ACTIVITY / AUDIT TRAIL</div>
    <h1>操作记录</h1>
    <p>本机保留最近 500 条记录。新工具记录按任务和操作编号关联，不保存命令及输出正文。</p>
    <div class="filters">
      <template v-if="!trace">
        <input type="search" v-model="query" aria-label="搜索操作记录" placeholder="搜索服务器、任务或操作编号"/>
        <select v-model="filter" aria-label="记录类型"><option value="all">全部记录</option><option value="tool">AI 工具</option><option value="issue">异常或中止</option></select>
      </template>
      <button v-else @click="trace=''">返回记录列表</button>
      <button :disabled="busy" @click="$emit('refresh')" aria-label="重新读取操作记录"><RefreshCw :size="14"/>刷新</button>
    </div>
    <div v-if="!filtered.length" class="history-empty"><History :size="28"/><h3>{{rows.length?'没有匹配记录':'还没有操作记录'}}</h3></div>
    <div v-for="entry in filtered" :key="entry.id" class="history-row">
      <span class="history-kind">{{names[entry.kind]||'记录'}}</span>
      <div>
        <strong :class="{attention:issue(entry)}">{{entry.title}}</strong>
        <p>{{entry.detail}}</p>
        <p v-if="entry.serverIds?.length">目标 · {{targets(entry)}}</p>
        <button class="trace" v-if="entry.operationId&&!trace" @click="trace=entry.operationId">查看操作过程</button>
      </div>
      <time>{{new Date(entry.at).toLocaleString('zh-CN')}}</time>
    </div>
  </section>
</template>
<style scoped>
.history-page{min-width:0;container-type:inline-size}
.filters{display:flex;align-items:center;flex-wrap:wrap;gap:8px;margin:18px 0 6px}
.filters input{flex:1;min-width:min(170px,100%)}.filters :is(input,select){height:34px;padding:6px 10px}
.attention{color:var(--warning)}
.trace{margin-top:6px;font-size:12px;min-height:28px;color:var(--accent);border:none;padding:0;background:none}
.history-row p,.history-row time,.history-page>p{color:color-mix(in srgb,var(--text) 40%,var(--muted))}
.history-page .history-row{padding:15px 0}
@container(max-width:430px){.history-row{flex-wrap:wrap;gap:8px 12px}.history-row time{flex-basis:100%;padding-left:0}}
</style>
