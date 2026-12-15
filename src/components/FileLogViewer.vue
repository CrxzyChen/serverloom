<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowDownToLine, ArrowUpToLine, ChevronDown, ChevronUp, Pause, Play, RefreshCw, Search, X } from 'lucide-vue-next'
import { bytes } from '../lib/monitor.mjs'
const props=defineProps({path:String,session:String,active:Boolean,stale:Boolean,offline:Boolean,busy:Boolean})
const emit=defineEmits(['close','ask','retry'])
const page=ref(null), log=ref(null), selected=ref(''), query=ref('')
const visible=ref(!document.hidden), loading=ref(false), following=ref(false), error=ref(''), notice=ref('')
const available=computed(()=>!!props.session && props.active && visible.value && !props.stale && !props.offline)
const cursor=computed(()=>page.value?.cursor)
const visibleText=computed(()=>{
  const source=page.value?.text || '', key=query.value.toLowerCase()
  if (!key) return source
  return source.split(/\r\n?|\n/).filter(line=>line.toLowerCase().includes(key)).join('\n')
})
let timer, generation=0, disposed=false
function schedule() {
  clearTimeout(timer)
  if (!disposed && available.value && following.value && !loading.value)
    timer=setTimeout(()=>load('follow'),2000)
}
function pause() {
  following.value=false
  clearTimeout(timer)
  generation++
}
function toggle() {
  if (following.value) return pause()
  following.value=true
  notice.value=''
  load('tail')
}
async function load(mode) {
  if (loading.value || !available.value || disposed) return
  clearTimeout(timer)
  const token=++generation
  loading.value=true
  error.value=''
  try {
    const result=await window.servers.readLog(props.session,props.path,mode,
      cursor.value ? {...cursor.value}:undefined)
    if (token!==generation || !available.value || disposed || result.unchanged) return
    if (result.reset) notice.value='文件已截断或轮转，已重新定位到末尾'
    else if (result.skipped) notice.value='新增内容超过一页，仅显示最近 64 KiB'
    else if (mode!=='follow') notice.value=''
    selected.value=''
    page.value=result
    await nextTick()
    if (log.value) log.value.scrollTop=mode==='tail'||mode==='follow'||mode==='before' ? log.value.scrollHeight:0
  } catch(e) {
    if (generation!==token || disposed) return
    pause()
    error.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
  } finally {
    loading.value=false
    if (generation!==token && !disposed && available.value && !page.value && !error.value) load('tail')
    else schedule()
  }
}
function move(mode) {
  pause()
  load(mode)
}
function selection() {
  const range=window.getSelection()
  if (!range || range.isCollapsed || !log.value?.contains(range.anchorNode) || !log.value.contains(range.focusNode)) {
    selected.value=''
    return
  }
  if (following.value) pause()
  selected.value=range.toString()
}
function ask() {
  if (!available.value || !selected.value || selected.value.length>24000) return
  pause()
  emit('ask',{path:props.path,snippet:true,text:selected.value})
}
function visibility() { visible.value=!document.hidden }
watch([available,()=>props.session],([enabled,session],[,previous])=>{
  generation++
  clearTimeout(timer)
  if (!enabled) return
  if (!page.value || session!==previous) load('tail')
  else schedule()
})
watch(query,async()=>{
  selected.value=''
  await nextTick()
  if(log.value) log.value.scrollTop=following.value?log.value.scrollHeight:0
})
onMounted(()=>{
  document.addEventListener('visibilitychange',visibility)
  document.addEventListener('selectionchange',selection)
  load('tail')
})
onBeforeUnmount(()=>{
  disposed=true
  pause()
  document.removeEventListener('visibilitychange',visibility)
  document.removeEventListener('selectionchange',selection)
})
</script>
<template>
  <section class="log-viewer" aria-label="日志查看器">
    <header>
      <strong :title="path">{{ path }}</strong>
      <button :disabled="!available || loading" title="重新读取最新一页" aria-label="刷新日志" @click="move('tail')"><RefreshCw :size="15"/></button>
      <button class="follow" :aria-pressed="following" :disabled="!available || (loading && !following)" @click="toggle">
        <Pause v-if="following" :size="14"/><Play v-else :size="14"/>{{following?'暂停跟随':'跟随日志'}}
      </button>
      <button aria-label="关闭日志" title="关闭日志" @click="emit('close')"><X :size="16"/></button>
    </header>
    <div class="log-tools">
      <label><Search :size="14"/><input v-model="query" type="search" maxlength="256" aria-label="过滤当前日志页" placeholder="过滤当前页 · 忽略大小写"/></label>
      <div>
        <button :disabled="!available || loading || !cursor?.start" aria-label="日志开头" title="日志开头" @click="move('head')"><ArrowUpToLine :size="15"/></button>
        <button :disabled="!available || loading || !cursor?.start" @click="move('before')"><ChevronUp :size="14"/>上一页</button>
        <button :disabled="!available || loading || !cursor || cursor.end>=cursor.size || page.pending" @click="move('after')">下一页<ChevronDown :size="14"/></button>
        <button :disabled="!available || loading" aria-label="日志末尾" title="日志末尾" @click="move('tail')"><ArrowDownToLine :size="15"/></button>
      </div>
    </div>
    <div v-if="offline || stale || error" role="alert" class="log-error">
      {{stale?'服务器配置已变化，请核对后重新打开。':offline?'连接已断开，保留上次读取内容。':error}}
      <button v-if="offline && !stale" :disabled="busy" @click="emit('retry')">重新连接</button>
      <button v-else-if="available" @click="move('tail')">重试</button>
    </div>
    <p v-if="notice || page?.pending" role="status">{{notice}} {{page?.pending?'末尾字符尚未写完':''}}</p>
    <pre v-show="visibleText" tabindex="0" ref="log" aria-label="日志正文" @pointerdown="following && pause()"
      @wheel="following && $event.deltaY<0 && pause()">{{ visibleText }}</pre>
    <div v-if="!visibleText" class="empty">{{loading?'正在读取…':query?'本页无匹配内容':page?'此页暂无内容':'未读取日志'}}</div>
    <footer>
      <span v-if="cursor" :title="cursor.start+'–'+cursor.end+' / '+cursor.size+' B'">{{bytes(cursor.start)}} – {{bytes(cursor.end)}} / {{bytes(cursor.size)}}</span>
      <span v-if="following" class="running">{{available?'每 2 秒刷新':'跟随已挂起'}}</span>
      <span v-else>{{selected.length>24000?'请选取 24,000 字以内的片段':selected?'已选 '+selected.length+' 字':'选取日志片段后可分析'}}</span>
      <button :disabled="!available || !selected || selected.length>24000" @mousedown.prevent @click="ask">交给 Copilot</button>
    </footer>
  </section>
</template>
<style scoped>
.log-viewer { flex:1; min-height:0; display:flex; flex-direction:column; overflow:auto; color:var(--text); font-size:12px; }
header,.log-tools,footer,.log-error { display:flex; align-items:center; gap:6px; padding:7px 12px; flex-wrap:wrap; border-bottom:1px solid var(--line); }
header { background:var(--raised); }
header strong { flex:1; min-width:60px; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; font:13px Consolas,monospace; }
button { font-size:12px; min-width:28px; min-height:28px; padding:5px 7px; gap:5px; }
.follow[aria-pressed=true],.running { color:var(--success); }
.log-tools label,.log-tools>div { display:flex; align-items:center; gap:5px; }
.log-tools label { flex:1 1 165px; color:var(--muted); }
input { min-width:0; min-height:28px; font-size:12px; padding:4px 7px; }
p,.log-error { margin:0; padding:6px 12px; color:var(--warning); overflow-wrap:anywhere; }
pre,.empty { flex:1; margin:0; padding:12px 14px; min-height:75px; background:var(--canvas); }
pre { user-select:text; overflow:auto; font:13px/1.65 Consolas,'Cascadia Mono',monospace; tab-size:4; }
footer { color:var(--muted); border-top:1px solid var(--line); border-bottom:0; justify-content:space-between; font-variant-numeric:tabular-nums; }
.empty { display:grid; place-items:center; color:var(--muted); }
</style>
