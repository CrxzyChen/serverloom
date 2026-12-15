<script setup>
import SupportReport from './SupportReport.vue'
import { onMounted, ref } from 'vue'
import { Archive, ChevronLeft, DatabaseBackup, LockKeyhole, RefreshCw, ShieldAlert } from 'lucide-vue-next'

const props=defineProps({ isolated:Boolean })
const api=window.servers
const snapshots=ref([]), preview=ref(null), opened=ref(props.isolated)
const reason=ref(''), feedback=ref(''), error=ref(''), warning=ref('')
const confirmed=ref(false), done=ref(false), busy=ref(false)
const kinds={manual:'手动',daily:'自动',upgrade:'升级前',previous:'恢复前',legacy:'旧版升级前'}
const stamp=at=>new Date(at).toLocaleString('zh-CN',{hour12:false})
async function run(fn) {
  if (busy.value) return
  busy.value=true
  error.value=feedback.value=''
  try { await fn() } catch(e) { error.value=e.message.replace(/^Error invoking remote method .*?Error: /,'') }
  finally { busy.value=false }
}
async function refresh(first=false) {
  const result=await api.backups()
  snapshots.value=result.snapshots
  reason.value=result.reason
  warning.value=result.error
  if (first && props.isolated && result.selected) await choose(result.selected)
}
async function choose(name) {
  confirmed.value=false
  preview.value=await api.previewBackup(name)
}
function create() {
  return run(async()=>{
    await api.createBackup()
    await refresh()
    opened.value=true
    feedback.value='已在本机加密保存台账'
  })
}
function apply() {
  return run(async()=>{
    const {name,token}=preview.value
    if (!props.isolated) return api.enterRecovery(name)
    if (!confirmed.value) return
    await api.restoreBackup({name,token,confirmed:true})
    done.value=true
  })
}
onMounted(()=>{ if(api) run(()=>refresh(true)) })
</script>

<template>
  <section class="backup-center" :class="{isolated}" aria-label="备份与恢复">
    <div v-if="isolated" class="eyebrow">SERVERLOOM / RECOVERY</div>
    <header>
      <div><h3><DatabaseBackup :size="18"/>{{isolated?'本机恢复模式':'备份与恢复'}}</h3>
        <p>{{isolated?'未启动 SSH、巡检、调度或 AI。':'每天自动保存一份台账，轮换保留 7 份。新备份仅当前系统账户可解密。'}}</p></div>
      <div v-if="!isolated" class="actions">
        <button :disabled="busy" @click="opened=!opened;preview=null">{{opened?'收起备份':'查看备份'}} · {{snapshots.length}}</button>
        <button :disabled="busy" @click="create"><Archive :size="14"/>立即备份</button>
      </div>
      <SupportReport v-else/>
    </header>
    <p v-if="reason&&!done" class="attention"><ShieldAlert :size="15"/> {{reason}}</p>
    <p v-if="warning" class="attention">{{warning}}</p>
    <p v-if="busy" role="status">正在核对本机数据…</p>
    <p v-if="feedback" role="status" class="success">{{feedback}}</p>
    <p v-if="error" role="alert" class="problem">{{error}}</p>
    <div v-if="done" class="complete">
      <h3>台账已恢复，调度已暂停</h3>
      <p>原台账如存在，已另存到恢复前备份。旧任务已中断，请核对连接和计划后再分别启用。历史恢复不会自动补跑。</p>
      <button class="primary" :disabled="busy" @click="run(()=>api.leaveRecovery())">重新启动 ServerLoom</button>
    </div>
    <template v-else-if="opened">
      <div class="tools">
        <button v-if="preview" :disabled="busy" @click="preview=null;confirmed=false"><ChevronLeft :size="14"/>返回备份列表</button>
        <button v-else :disabled="busy" @click="run(()=>refresh())"><RefreshCw :size="14"/>刷新列表</button>
        <button v-if="isolated" :disabled="busy" @click="run(()=>api.leaveRecovery())">不恢复，返回应用</button>
      </div>
      <div v-if="!preview">
        <p>仅包含本机台账、分组、任务、巡检、操作记录及索引。私钥、指纹文件、附件、登录状态和会话正文另行保留。跨设备迁移请用加密连接包。</p>
        <p v-if="!snapshots.length&&!busy" class="empty">还没有可用备份。{{ isolated?'请关闭窗口后检查本机数据目录。':'点击“立即备份”创建第一份。' }}</p>
        <div class="backup-list">
          <div v-for="row in snapshots" :key="row.name" class="snapshot">
            <div v-if="row.unreadable"><strong>无法读取</strong><p>{{row.name}} · {{row.problem}}</p></div>
            <template v-else>
              <div>
                <strong>{{stamp(row.at)}} · {{kinds[row.kind]}}</strong>
                <p>{{row.version}} · {{row.servers}} 台服务器 · {{row.tasks}} 个任务 · {{row.plans}} 个巡检</p>
              </div>
              <button :disabled="busy" @click="run(()=>choose(row.name))">预览恢复</button>
            </template>
          </div>
        </div>
      </div>
      <section v-else aria-label="恢复预览" class="preview">
        <strong>{{stamp(preview.at)}} · {{preview.version}} · {{kinds[preview.kind]}}</strong>
        <p><LockKeyhole :size="13"/> {{preview.kind==='legacy'?'旧版 JSON 快照，未加密。':'当前系统账户解密及校验通过。'}}操作只影响本机台账。</p>
        <details open><summary>{{preview.servers}} 台服务器 · {{preview.tasks}} 个任务 · {{preview.plans}} 个巡检</summary>
          <div class="inventory">
            <div v-for="(s,i) in preview.inventory" :key="i">{{s.name}}　{{s.status}}</div>
            <div v-for="(name,i) in preview.tasksList" :key="'t'+i">任务　{{name}}</div>
            <div v-for="(name,i) in preview.planNames" :key="'p'+i">巡检　{{name}}</div>
          </div>
        </details>
        <p>缺少 {{preview.missing.keys}} 份私钥、{{preview.missing.hosts}} 份指定指纹文件、{{preview.missing.attachments}} 个附件。{{preview.authFile?'检测到本机登录文件，有效性需重新核对。':'未检测到登录文件，使用 AI 时可能需重新登录。'}}{{preview.conversations}} 个会话索引，正文可用性取决于原本机数据。</p>
        <p class="attention">恢复前将保留现有台账。旧队列中 {{preview.pending}} 个未结束任务将标为中断。所有计划停用，核对目标后才能恢复调度。</p>
        <label v-if="isolated"><input type="checkbox" v-model="confirmed" :disabled="busy"/>我已核对内容，确认替换本机台账</label>
        <button class="primary" :disabled="busy||(isolated&&!confirmed)" @click="apply">{{isolated?'确认恢复台账':'进入恢复模式'}}</button>
      </section>
    </template>
  </section>
</template>

<style scoped>
.backup-center{--hint:color-mix(in srgb,var(--text) 46%,var(--muted));padding:24px 0;border-bottom:1px solid var(--line);font-size:12px;line-height:1.65;overflow-wrap:anywhere;container-type:inline-size}
.backup-center.isolated{height:100dvh;overflow:auto;padding:clamp(20px,5vw,44px);background:var(--surface);font-size:13px}
.eyebrow{margin-bottom:16px}
header,.tools,.actions,.snapshot,h3,label{display:flex;align-items:center;flex-wrap:wrap;gap:8px}
header,.tools,.snapshot{justify-content:space-between}
header>div:first-child,.snapshot>div{flex:1;min-width:min(210px,100%)}
h3{font-size:15px}.isolated h3{font-size:21px}
p{margin:6px 0 0;color:var(--hint)}
p svg{vertical-align:middle}.attention{color:var(--warning)}.success{color:var(--success)}.problem{color:var(--danger)}
.tools,.complete,.backup-list,.preview{margin-top:16px}
.backup-list{max-height:340px;overflow:auto}.isolated .backup-list{max-height:none}
.snapshot{border-top:1px solid var(--line);padding:12px 0}.snapshot p{margin:2px 0 0}
.empty{padding:16px 0}strong{font-weight:550;font-variant-numeric:tabular-nums}
details{margin:15px 0;border-block:1px solid var(--line);padding:10px 0}
summary{cursor:pointer;line-height:28px}summary:focus-visible{outline:2px solid var(--accent)}
.inventory{max-height:145px;overflow:auto;color:var(--hint)}label{margin-top:10px;cursor:pointer}label input{accent-color:var(--accent);width:15px;height:15px}
.primary{margin-top:14px}
@container(max-width:410px){header>div:first-child{flex-basis:100%}.actions{margin-top:4px}.snapshot{align-items:flex-start}}
</style>
