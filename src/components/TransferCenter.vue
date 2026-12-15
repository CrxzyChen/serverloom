<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { ArrowDownToLine, ArrowUpFromLine, ListFilter, Pause, Play, RotateCcw, X } from 'lucide-vue-next'
import { bytes } from '../lib/monitor.mjs'
const api=window.servers
const dialog=ref(null), queue=shallowRef({revision:-1,items:[]}), problem=ref(''), filter=ref('all'), now=ref(Date.now())
const labels={running:'传输中',paused:'已暂停',cancelling:'正在取消',completed:'已完成',failed:'未完成',cancelled:'已取消'}
const outcomes={pending:'未开始',completed:'完成',failed:'失败',warning:'完成，有提醒',cancelled:'取消'}
const active=row=>['running','paused','cancelling'].includes(row.state)||row.reopening
const reviews=computed(()=>queue.value.reviews||[])
const pending=computed(()=>reviews.value.filter(r=>!r.result).length)
const checking=ref('')
const operation={save:'保存',upload:'上传',download:'下载'}
const states={matches:'内容摘要一致',differs:'内容或长度不同',absent:'不存在',unknown:'无法确认',present:'存在，未校验内容',other:'目录、链接或其他类型',original:'仍为原版本',unchanged:'源文件属性一致',changed:'源文件已变化'}
async function review(row) {
  if (checking.value) return
  problem.value=''
  checking.value=row.id
  try { await api.reviewFile(row.id) } catch(e){ failed(e) }
  finally { checking.value=''; refresh() }
}
const live=computed(()=>queue.value.items.filter(active))
const unfinished=computed(()=>queue.value.items.filter(row=>row.canRetry && row.expires>now.value))
const rows=computed(()=>filter.value==='all'?queue.value.items:filter.value==='running'?live.value:unfinished.value)
const picking=ref(''), options=shallowRef([]), picked=ref([])
let timer
function receive(value) {
  if (!value || value.revision<queue.value.revision) return
  if (!value.progress) { queue.value=value;return }
  if (value.revision!==queue.value.revision+1) return refresh()
  const patch=value.progress
  queue.value={...queue.value,revision:value.revision,items:queue.value.items.map(item=>item.key===patch.key?{...item,...patch}:item)}
}
function refresh(){api?.transferSnapshot?.().then(receive).catch(e=>{problem.value=e.message})}
function open() {
  now.value=Date.now()
  filter.value=pending.value && !live.value.length ? 'review' : 'all'
  problem.value=picking.value=''
  refresh()
  if(!dialog.value.open)dialog.value.showModal()
}
function failed(e) {
  problem.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
  refresh()
}
async function choose(row) {
  if (picking.value===row.key) {picking.value='';return}
  problem.value=''
  try {
    options.value=await api.transferChoices(row.key)
    picked.value=[]
    picking.value=row.key
  } catch(e) {failed(e)}
}
function command(row,action,choices) {
  problem.value=''
  if (action==='retry') picking.value=''
  api.transferControl(row.key,action,choices).catch(failed)
}
onMounted(()=>{
  refresh()
  timer=setInterval(()=>{now.value=Date.now()},10000)
})
onBeforeUnmount(()=>clearInterval(timer))
defineExpose({open,receive,busy:computed(()=>live.value.length>0)})
</script>
<template>
  <button type="button" class="transfers-trigger" aria-label="传输中心" title="传输中心" :class="{live:live.length, issue:!live.length&&(unfinished.length||pending)}" @click="open">
    <ListFilter :size="14"/><span>传输</span>{{live.length||unfinished.length||pending||''}}
  </button>
  <Teleport to="body">
    <dialog ref="dialog" class="transfer-center" aria-label="传输中心">
      <header>
        <h2>传输中心</h2>
        <button aria-label="关闭传输中心" @click="dialog.close()"><X :size="16"/></button>
      </header>
      <nav aria-label="筛选传输任务">
        <button v-for="(label,key) in {all:'全部',running:'进行中',retry:'未完成'}" :key="key" :aria-pressed="filter===key" @click="filter=key">{{label}} {{key==='all'?queue.items.length:key==='running'?live.length:unfinished.length}}</button>
        <button v-if="reviews.length" :aria-pressed="filter==='review'" @click="filter='review'">结果核对 {{reviews.length}}</button>
      </nav>
      <p v-if="filter==='review'" class="tip">仅在本次运行中保留最近 40 项。只读核对会短暂连接原主机，仅读取文件属性及不超过 8 MiB 的目标内容以比对摘要，不写入、不清理。</p>
      <p v-else class="tip">本次运行显示最近 40 条记录。断线后 10 分钟内可核对并重试，退出应用后断点失效。</p>
      <p v-if="problem" class="error" role="alert">{{problem}}</p>
      <template v-if="filter==='review'">
        <article v-for="row in reviews" :key="row.id" class="review">
          <div class="summary">
            <strong>{{row.name}} · {{operation[row.kind]}}</strong>
            <span :class="row.result?.target.state==='matches'?'completed':'paused'">{{row.result?states[row.result.target.state]:row.committing?'提交待核对':'中断待核对'}}</span>
            <time>{{new Date(row.at).toLocaleTimeString('zh-CN')}}</time>
          </div>
          <dl>
            <template v-for="(label,field) in {source:'原路径',target:'目标',stage:'暂存项'}" :key="field">
              <dt>{{label}}</dt>
              <dd><code>{{row[field]}}</code>
                <span v-if="row.result?.[field]">{{states[row.result[field].state]}}{{row.result[field].size!=null?' · '+bytes(row.result[field].size):''}}</span>
              </dd>
            </template>
          </dl>
          <div class="controls">
            <span v-if="row.result" class="verdict">{{new Date(row.result.at).toLocaleTimeString('zh-CN')}} · {{row.result.target.state==='matches'?'目标与本次内容相同，无需重复写入':row.kind==='save'?'请在编辑器中重新核对版本':row.result.retrySafe?'可回到未完成列表决定是否重试':'请核对路径和文件后重新选择'}}</span>
            <div class="actions"><button :disabled="!!checking" @click="review(row)">{{checking===row.id?'正在核对…':row.result?'重新核对':'只读核对结果'}}</button></div>
          </div>
        </article>
      </template>
      <template v-else>
      <p v-if="!rows.length" class="empty">暂无{{filter==='running'?'进行中的':filter==='retry'?'可重试的':''}}传输任务</p>
      <article v-for="row in rows" :key="row.key">
        <div class="summary">
          <component :is="row.upload ? ArrowUpFromLine : ArrowDownToLine" :size="16"/>
          <strong>{{row.name}} · {{row.upload?'上传':'下载'}}</strong>
          <span v-if="row.detached && active(row)">后台</span>
          <span :class="row.state" role="status">{{row.reopening?'正在重连':row.resumed?'已发起重试':labels[row.state]}}</span>
          <time>{{new Date(row.at).toLocaleTimeString('zh-CN')}}</time>
        </div>
        <code>{{row.path}}</code>
        <progress v-if="active(row)" :value="row.bytes" :max="row.size || 1" aria-label="文件传输进度"/>
        <div class="controls">
          <span>完成 {{row.count}} / {{row.total}} 项</span>
          <span v-if="active(row) && row.size">{{bytes(row.bytes)}} / {{bytes(row.size)}} {{row.state==='running'?bytes(row.speed||0,true):''}}</span>
          <span v-if="row.checkpoint && row.canRetry" class="paused">断点 {{bytes(row.checkpoint)}}</span>
          <div class="actions">
            <button v-if="row.state==='running'" @click="command(row,'pause')"><Pause :size="13"/>暂停</button>
            <button v-if="row.state==='paused'" @click="command(row,'resume')"><Play :size="13"/>继续</button>
            <button v-if="['running','paused'].includes(row.state)" @click="command(row,'cancel')">取消传输</button>
            <button v-if="row.reopening" @click="command(row,'cancel')">取消重连</button>
            <template v-if="row.canRetry && row.expires>now">
              <button v-if="row.retryCount>1" :aria-expanded="picking===row.key" @click="choose(row)">选择未完成项</button>
              <button v-if="row.needsReview" @click="filter='review'">先核对结果</button>
              <button v-else-if="picking!==row.key" class="primary" @click="command(row,'retry')"><RotateCcw :size="13"/>{{row.checkpoint?'断点续传':'重试未完成项'}}{{row.retryCount>1?' '+row.retryCount:''}}</button>
            </template>
          </div>
        </div>
        <div v-if="row.canRetry && row.expires>now && picking===row.key" class="retry-list">
          <p>勾选需要重试的项目。若父目录也未创建，请一并勾选。</p>
          <div>
            <label v-for="item in options" :key="item.id">
              <input v-model="picked" type="checkbox" :value="item.id"/>{{item.path}}{{item.directory?'/':''}}
            </label>
          </div>
          <button :disabled="!picked.length" class="primary" @click="command(row,'retry',[...picked])">重试所选 {{picked.length}} 项</button>
        </div>
        <details v-if="row.errors.length||row.warnings.length||row.results.length>1">
          <summary>查看详情{{row.total>100?'（前 100 项）':''}}</summary>
          <p v-for="(line,i) in row.errors" :key="'e'+i" class="error">{{line}}</p>
          <p v-for="(line,i) in row.warnings" :key="'w'+i" class="paused">{{line}}</p>
          <div v-for="(item,i) in row.results" :key="i">{{outcomes[item.state]}} · {{item.path}}</div>
        </details>
      </article>
      </template>
    </dialog>
  </Teleport>
</template>
<style scoped>
.transfers-trigger { flex:none; background:transparent; font-size:11px; min-height:22px; border:0; padding:2px 5px; color:var(--text); }
.transfers-trigger.live,.transfer-center .running { color:var(--accent); }
.transfers-trigger.issue,.transfer-center .paused { color:var(--warning); }
.transfer-center { width:min(650px,calc(100vw - 24px)); max-height:85dvh; background:var(--surface); color:var(--text); padding:0 18px 12px; overflow:auto; font-size:13px; overflow-wrap:anywhere; }
.review dl { margin:12px 0; background:var(--canvas); padding:12px; border-radius:7px; display:grid; grid-template-columns:48px minmax(0,1fr); gap:10px 6px; font-size:12px; }
.review dt,.review dd { margin:0; line-height:1.55; }
.review dt { color:var(--muted); }
.review dd span { display:block; font-size:12px; color:var(--accent); margin-top:3px; }
.transfer-center .review dd code { margin:0; white-space:pre-wrap; overflow-wrap:anywhere; }
.verdict { flex:1 1 240px; }
.transfer-center header,.transfer-center nav,.summary,.controls,.actions { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
.transfer-center header { position:sticky; top:0; background:var(--surface); padding:14px 0; z-index:1; justify-content:space-between; }
.transfer-center h2 { margin:0; font-size:16px; }
.transfer-center nav { padding:0; }
.transfer-center nav button { width:auto; margin:0; }
.transfer-center button { font-size:12px; padding:5px 9px; min-height:29px; }
.transfer-center button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); }
.transfer-center article { padding:14px 0; border-top:1px solid var(--line-strong); }
.transfer-center .tip,.controls,.transfer-center time { line-height:1.6; font-size:12px; color:var(--text); }
.transfer-center .tip,.transfer-center time { opacity:.8; }
.transfer-center .tip { margin:8px 0 12px; }
.retry-list { font-size:12px; margin:8px 0; }
.retry-list>div { max-height:160px; overflow:auto; background:var(--canvas); padding:6px; margin:6px 0; }
.retry-list label { display:flex; flex-direction:row; align-items:center; gap:7px; min-height:28px; cursor:pointer; }
.retry-list input { width:14px; height:14px; flex:none; accent-color:var(--accent); }
.transfer-center .empty { padding:30px 0; text-align:center; }
.transfer-center code { display:block; margin:8px 0; }
.transfer-center .actions,.transfer-center time { margin-left:auto; }
.transfer-center progress { height:6px; width:100%; display:block; margin-bottom:8px; accent-color:var(--accent); }
.transfer-center .completed { color:var(--success); }
.transfer-center .failed,.transfer-center .error { color:var(--danger); }
.transfer-center details { margin-top:7px; font-size:12px; line-height:1.8; }
.transfer-center summary { cursor:pointer; }
@media(max-width:850px){.transfers-trigger span { display:none; }}
</style>
