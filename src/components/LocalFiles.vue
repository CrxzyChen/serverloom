<script setup>
import { computed,onBeforeUnmount,ref,shallowRef } from 'vue'
import { ArrowUp, ArrowUpFromLine, FileText, Folder, FolderOpen, RefreshCw } from 'lucide-vue-next'
import { bytes } from '../lib/monitor.mjs'
const props=defineProps({session:String,disabled:Boolean,blocked:Boolean})
const emit=defineEmits(['upload','change'])
const view=shallowRef(null), busy=ref(false), issue=ref(''), checked=ref(new Set()), search=ref(''), limit=ref(300)
const filtered=computed(()=>view.value?.entries.filter(item=>item.name.toLowerCase().includes(search.value.toLowerCase()))||[])
let disposed=false
async function list(action,name) {
  if(busy.value || !props.session || disposed) return
  busy.value=true
  issue.value=''
  try {
    const result=await window.servers.listLocalFiles(props.session,{token:view.value?.token,action,name})
    if(!result || disposed)return
    view.value=result
    checked.value.clear()
    search.value=''
    limit.value=300
    emit('change',result.token)
  } catch(e) {
    issue.value=e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
    emit('change','')
  } finally {busy.value=false}
}
function select(entry) {
  if(entry.directory)return list('enter',entry.name)
  if(checked.value.has(entry.name)) checked.value.delete(entry.name)
  else checked.value.add(entry.name)
}
defineExpose({refresh:()=>view.value && list('refresh')})
onBeforeUnmount(()=>{disposed=true; emit('change','')})
</script>

<template>
  <section class="local-list" aria-label="本地文件" @drop.stop.prevent @dragover.stop.prevent>
    <header>
      <strong>本地</strong>
      <button title="选择本地目录" aria-label="选择本地目录" :disabled="busy||disabled" @click="list('choose')"><FolderOpen :size="15"/>选择目录</button>
      <button title="本地上级目录" aria-label="本地上级目录" :disabled="busy||disabled||!view||view.atRoot" @click="list('up')"><ArrowUp :size="15"/></button>
      <button title="刷新本地目录" aria-label="刷新本地目录" :disabled="busy||disabled||!view" @click="list('refresh')"><RefreshCw :size="15"/></button>
    </header>
    <code v-if="view" class="directory" :title="view.dir">{{view.dir}}</code>
    <p v-if="issue" role="alert" class="problem">{{issue}}</p>
    <div v-if="!view" class="intro">
      <FolderOpen :size="28" aria-hidden="true"/>
      <strong>{{busy?'正在载入本地目录…':'选择本地工作目录'}}</strong>
      <p>在此目录及其子目录内选择文件。确认清单后再开始传输。</p>
    </div>
    <template v-else>
      <div class="tools">
        <input type="search" aria-label="筛选本地文件" placeholder="筛选本地文件" v-model="search" :disabled="busy"/>
        <button class="primary" :disabled="busy||disabled||blocked||!!issue||!checked.size||checked.size>1000" @click="emit('upload',[...checked])"><ArrowUpFromLine :size="14"/>上传所选{{checked.size?' '+checked.size:''}}</button>
      </div>
      <p class="count" role="status">{{busy?'正在读取…':filtered.length+' 项'}}{{view.skipped?' · 已跳过 '+view.skipped+' 项':''}}{{view.truncated?' · 仅载入前 5000 项':''}}{{checked.size>1000?' · 最多选择 1000 项':''}}</p>
      <div class="local-rows">
        <div v-for="row in filtered.slice(0,limit)" :key="row.name" :class="{chosen:checked.has(row.name)}">
          <input type="checkbox" :aria-label="'勾选本地 '+row.name" v-model="checked" :value="row.name" :disabled="disabled||busy"/>
          <button :title="row.name" :disabled="busy||disabled" @click="select(row)">
            <component :is="row.directory?Folder:FileText" :size="16"/>
            <span>{{row.name}}</span><small v-if="!row.directory">{{bytes(row.size)}}</small>
          </button>
        </div>
        <p v-if="!busy&&!filtered.length">此目录中没有{{search?'匹配的':''}}文件</p>
        <button v-if="filtered.length>limit" @click="limit+=300">继续加载本地项目</button>
      </div>
    </template>
  </section>
</template>

<style scoped>
.local-list { display:flex; flex-direction:column; min-width:0; min-height:0; overflow:auto; background:var(--surface); border-right:1px solid var(--line-strong); font-size:12px; }
header,.tools { display:flex; align-items:center; gap:5px; flex-wrap:wrap; padding:6px 10px; }
header { background:var(--raised); border-bottom:1px solid var(--line); }
header strong { font-size:13px; margin-right:auto; }
.local-list button { min-height:29px; padding:5px 7px; font-size:12px; }
.local-list .directory { display:block; padding:10px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; flex:none; border-bottom:1px solid var(--line); }
.tools input { min-width:90px; flex:1; width:120px; padding:6px 8px; min-height:30px; font-size:12px; }
.intro { margin:auto; text-align:center; padding:20px 14px; max-width:260px; }
.intro svg { margin:0 auto 10px; display:block; color:var(--muted); }
.intro strong { font-size:14px; }
.local-list p { padding:6px 10px; line-height:1.6; margin:0; overflow-wrap:anywhere; }
.problem { color:var(--danger); }
.count { border-bottom:1px solid var(--line); }
.local-rows { flex:1; overflow:auto; min-height:80px; }
.local-rows>div { display:flex; gap:4px; align-items:center; padding:0 9px; min-height:39px; border-bottom:1px solid var(--line); }
.local-rows>div:hover { background:var(--raised); }
.local-rows>div.chosen { background:var(--accent-soft); }
.local-rows button { border:0; background:none; justify-content:flex-start; min-width:0; flex:1; }
.local-rows button span { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.local-rows button small { margin-left:auto; white-space:nowrap; font:12px Consolas,monospace; }
.local-rows svg { flex:none; }
.local-rows input { margin:0; accent-color:var(--accent); width:15px; height:15px; }
</style>
