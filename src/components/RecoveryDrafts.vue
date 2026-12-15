<script setup>
import {computed, onMounted, onBeforeUnmount, ref, watch} from 'vue'
import {LockKeyhole, X} from 'lucide-vue-next'

const props=defineProps({server:Object,file:Object,text:String,dirty:Boolean,disabled:Boolean,changed:Boolean})
const emit=defineEmits(['load'])
const api=window.servers, modal=ref(null), enabled=ref(false), rows=ref([])
const saving=ref(false), error=ref(''), status=ref(''), copy=ref(null)
const key=crypto.randomUUID()
const binding=computed(()=>props.file?{path:props.file.path,id:props.server.id,
  version:props.server.connectionVersion,authorizationId:props.server.authorizationId||''}:null)
let timer,change=0,disposed=false,remembered=false
async function refresh(){
  try{rows.value=(await api.draftList(binding.value)).filter(d=>d.key!==key)}
  catch{error.value='无法读取本机草稿，请检查系统加密服务或连接状态'}
}
onMounted(()=>{ if(api)refresh() })
onBeforeUnmount(()=>{disposed=true; clearTimeout(timer)})
async function persist(){
  const seq=++change
  clearTimeout(timer)
  if(!binding.value)return
  error.value=status.value=''
  if(!enabled.value||!props.dirty) {
    saving.value=false
    if(!remembered)return
    try {await api.discardDraft(key);if(seq===change)remembered=false}
    catch{if(seq===change)error.value='旧草稿未移除，请到设置中核对'}
    return
  }
  if(props.changed)return
  saving.value=true
  timer=setTimeout(async()=>{
    try {
      remembered=true
      await api.saveDraft({ref:binding.value,key,text:props.text,revision:props.file.revision})
      if(!disposed&&seq===change)status.value='本机已加密'
    } catch(e) {
      if(!disposed&&seq===change)error.value='草稿未保存 · '+e.message.replace(/^.*?Error: /,'')
    } finally {if(seq===change)saving.value=false}
  },400)
}
watch([enabled,()=>props.text,()=>props.dirty,()=>props.file?.revision,()=>props.changed],persist)
async function open(){
  copy.value=null
  error.value=''
  await refresh()
  if(!disposed)modal.value?.showModal()
}
async function choose(row){
  error.value=''
  try {
    const loaded=await api.loadDraft(binding.value,row.key)
    if(loaded.at!==row.at)throw Error()
    if(!props.file){copy.value={...loaded,path:row.path};return}
    if(props.disabled||props.changed)return
    if(props.dirty&&!window.confirm('已有未保存的编辑，确认用所选本机草稿替换编辑区？'))return
    emit('load',loaded)
    modal.value.close()
  } catch{error.value='草稿或连接已变更，请刷新后核对'}
}
async function discard(row){
  if(!window.confirm('确认从本机移除这份草稿？服务器文件不受影响。'))return
  try{await api.discardDraft(row.key,row.at);copy.value=null;await refresh()}
  catch{error.value='草稿有变化，未移除。请重新核对。'}
}
</script>
<template>
  <div v-if="!file" class="setting-row">
    <div><h3>本机加密草稿</h3><p>按文件选择是否保留。草稿独立于台账，最多 32 份。即使无法连接服务器也可查看、复制原文。</p></div>
    <button @click="open">管理草稿 · {{rows.length}}</button>
  </div>
  <template v-else>
    <label title="对本次编辑启用。停止输入约 0.4 秒后写入本机。取消勾选或保存成功会移除本次草稿。"><input type="checkbox" v-model="enabled" :disabled="changed"/>本机加密草稿</label>
    <button :class="{available:rows.length}" :disabled="disabled" @click="open"><LockKeyhole :size="13"/>恢复草稿 · {{rows.length}}</button>
    <span v-if="enabled" role="status">{{saving?'正在保存草稿…':status}}</span>
  </template>
  <span v-if="error" class="draft-error" role="alert">{{error}}</span>
  <dialog ref="modal" aria-label="本机加密草稿" @close="copy=null">
    <header><strong>本机加密草稿</strong><button aria-label="关闭本机草稿" @click="modal.close()"><X :size="16"/></button></header>
    <p>{{file?'仅列出此连接下同一路径的其他草稿。载入只更改编辑区，请核对差异后再手动保存。':'草稿仅保存在本机。恢复编辑时，请打开原服务器上的同一文件。'}}</p>
    <p v-if="!rows.length">没有其他可恢复的草稿。</p>
    <p v-if="error" role="alert" class="draft-error">{{error}}</p>
    <div v-for="row in rows" :key="row.key" class="draft-entry">
      <div><strong>{{row.name}} · {{row.path}}</strong><p>{{new Date(row.at).toLocaleString('zh-CN')}} · {{row.size}} B {{file && file.revision!==row.revision?' · 远端基准已变化':''}}</p></div>
      <button @click="choose(row)">{{file?'载入本机草稿':'查看原文'}}</button>
      <button @click="discard(row)">移除</button>
    </div>
    <textarea v-if="copy" readonly :value="copy.text" :aria-label="'草稿正文 '+copy.path"/>
  </dialog>
</template>
<style scoped>
label,header,.draft-entry{display:flex;align-items:center;gap:6px;flex-wrap:wrap}
label{min-height:28px;cursor:pointer}input{accent-color:var(--accent)}
dialog{width:min(570px,92vw);max-height:82vh;overflow:auto;padding:22px;color:var(--text);background:var(--overlay);border:1px solid var(--line-strong);border-radius:10px}
header{font-size:15px;justify-content:space-between}
p{font-size:12px;line-height:1.7;margin:8px 0;color:color-mix(in srgb,var(--text) 48%,var(--muted))}
.draft-entry{padding:12px 0;border-top:1px solid var(--line);font-size:13px}
.draft-entry>div{flex:1;min-width:min(170px,100%);overflow-wrap:anywhere}.draft-entry p{margin:3px 0 0}
textarea{width:100%;min-height:180px;resize:vertical;font:13px/1.5 Consolas,monospace}
.available{color:var(--accent)}.draft-error{color:var(--warning);overflow-wrap:anywhere}
</style>
