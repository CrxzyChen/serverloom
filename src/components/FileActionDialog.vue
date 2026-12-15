<script setup>
import { computed, nextTick, ref, shallowRef } from 'vue'
import { ArrowRight, CornerUpLeft, X } from 'lucide-vue-next'
import { bytes } from '../lib/monitor.mjs'
import { permissionText } from '../lib/file-session.js'
defineProps({ server:Object, busy:Boolean, saving:Boolean })
const emit=defineEmits(['plan','apply','transfer','interrupt'])
const dialog=ref(null), view=shallowRef(null), issue=ref(''), mode=ref(''), policy=ref('skip'), selected=ref([])
const labels={copy:'复制',move:'移动',trash:'移入回收站',restore:'还原',chmod:'修改权限'}
const validMode=computed(()=>/^[0-7]{3}$/.test(mode.value))
const title=computed(()=>{
  const v=view.value
  if(!v)return ''
  if(v.type==='properties')return '属性与权限'
  if(v.type==='recovery')return '回收站'
  if(v.type==='result')return '操作结果'
  if(v.type==='batch')return v.upload?'确认上传':'确认下载'
  return '确认'+labels[v.kind]
})
async function show(data) {
  issue.value=''
  policy.value='skip'
  selected.value=[]
  view.value=data
  mode.value=data.mode?.slice(-3)||''
  await nextTick()
  if(dialog.value && !dialog.value.open)dialog.value.showModal()
  if(dialog.value)dialog.value.scrollTop=0
}
function error(text){issue.value=text}
function close(){dialog.value?.close(); view.value=null}
function changeMode(index,bit) {
  if(!validMode.value)return
  const digits=[...mode.value]
  digits[index]=String(Number(digits[index])^bit)
  mode.value=digits.join('')
}
defineExpose({show,close,error})
</script>

<template>
  <dialog ref="dialog" class="file-action" :aria-label="title" @cancel="busy ? $event.preventDefault() : close()">
    <template v-if="view">
      <header><h2>{{title}}</h2><button type="button" aria-label="关闭操作窗口" :disabled="busy" @click="close"><X :size="15"/></button></header>
      <div class="machine">{{server.name}} · {{server.user}}@{{server.host}}:{{server.port}}</div>
      <template v-if="view.type==='properties'">
        <code class="path">{{view.path}}</code>
        <dl>
          <dt>类型</dt><dd>{{view.link?'符号链接':view.directory?'目录':'文件'}}</dd>
          <dt>大小</dt><dd>{{view.directory?'—':bytes(view.size)}}</dd>
          <dt>所有者 UID</dt><dd>{{view.uid??'未知'}}</dd>
          <dt>用户组 GID</dt><dd>{{view.gid??'未知'}}</dd>
          <dt>修改时间</dt><dd>{{new Date(view.modified).toLocaleString('zh-CN')}}</dd>
          <dt>当前权限</dt><dd>{{view.mode}} · {{permissionText(view.mode)}}</dd>
          <template v-if="view.link"><dt>链接目标</dt><dd>{{view.target}}</dd></template>
        </dl>
        <fieldset v-if="view.editable" :disabled="busy">
          <legend>修改权限</legend>
          <div class="permission"><span/><span v-for="title in ['读取','写入','执行']" :key="title">{{title}}</span></div>
          <div v-for="(group,i) in ['所有者','用户组','其他用户']" :key="group" class="permission">
            <span>{{group}}</span>
            <input v-for="(bit,j) in [4,2,1]" :key="bit" type="checkbox" :aria-label="group+['读取','写入','执行'][j]" :disabled="!validMode" :checked="validMode && !!(Number(mode[i])&bit)" @change="changeMode(i,bit)"/>
          </div>
          <label class="octal">八进制权限 <input v-model="mode" aria-label="八进制权限" inputmode="numeric" maxlength="3" :aria-invalid="!validMode"/><code>{{permissionText(mode)}}</code></label>
          <p v-if="!validMode" class="warning">请输入三位 0 至 7 的数字</p>
          <p v-else>仅修改当前项目，保留特殊权限位。目录的执行位控制能否进入。</p>
        </fieldset>
        <p v-else>不通过链接修改目标权限。</p>
      </template>
      <template v-else-if="view.type==='recovery'">
        <p>文件保留在远端原目录的隐藏路径中。还原时遇到同名项目将停止，不会覆盖。</p>
        <section class="items" v-if="view.rows.length">
          <label v-for="r in view.rows" :key="r.key" class="trash-row">
            <input type="checkbox" v-model="selected" :value="r.key" :disabled="busy" :aria-label="'还原 '+r.original"/>
            <span><code>{{r.original}}</code><small>{{r.directory?'目录':'文件'}} · {{new Date(r.at).toLocaleString('zh-CN')}}{{r.pending?' · 待核实':''}}</small><small>{{r.path}}</small></span>
          </label>
        </section>
        <p class="empty" v-else>此连接暂无回收记录</p>
      </template>
      <template v-else-if="view.type==='batch'">
        <p>{{view.entries.length-view.folders}} 个文件 · {{view.folders}} 个目录 · {{bytes(view.bytes)}}</p>
        <code class="path">目标　{{view.destination}}</code>
        <label v-if="view.conflicts.length" class="octal">发现 {{view.conflicts.length}} 个同名项目
          <select v-model="policy" :disabled="busy" aria-label="同名处理">
            <option value="skip">跳过同名项目</option><option value="rename">自动改名</option>
          </select>
        </label>
        <div class="items">
          <div v-for="(item,i) in view.entries" :key="i" class="route">
            <code>{{item.from}}</code><ArrowRight :size="14"/><code :class="{warning:item.conflict}">{{item.conflict && policy==='skip'?'跳过重名项':item.to}}</code>
          </div>
        </div>
      </template>
      <template v-else-if="view.type==='result'">
        <p>完成 {{view.done.length}} / {{view.total}} 项</p>
        <p v-for="(e,i) in view.errors" :key="'e'+i" class="problem">{{e}}</p>
        <p v-for="(w,i) in view.warnings" :key="'w'+i" class="warning">{{w}}</p>
      </template>
      <template v-else>
        <p v-if="view.kind==='trash'" class="warning">以下 {{view.items.length}} 项将在原目录改名保留，可从本机回收站还原。目录包含其全部内容。</p>
        <p v-else>共 {{view.items.length}} 项，将逐项处理。{{view.kind==='chmod'?'只更改所选项目。':'已有目标不会被覆盖。'}}</p>
        <div class="items">
          <div v-for="row in view.items" :key="row.from" class="route">
            <code>{{row.from}}</code><ArrowRight :size="14"/><code>{{row.to || (row.previous+' → '+row.mode)}}</code>
          </div>
        </div>
      </template>
      <p v-for="(line,i) in view.skipped" :key="i" class="warning">{{line}}</p>
      <p v-if="issue" class="problem" role="alert">{{issue}}</p>
      <footer>
        <span v-if="busy" role="status">{{saving?'正在写入…':'正在核对…'}}</span>
        <button v-if="saving" @click="emit('interrupt')">中止写入</button>
        <button :disabled="busy" @click="close">{{view.type==='result'?'关闭':'取消'}}</button>
        <button v-if="view.type==='properties' && view.editable" class="primary" :disabled="busy || !validMode || mode===view.mode.slice(-3)" @click="emit('plan',{kind:'chmod',paths:[view.path],mode,stamp:view.stamp})">预览修改</button>
        <button v-if="view.type==='recovery'" class="primary" :disabled="busy||!selected.length" @click="emit('plan',{kind:'restore',keys:[...selected]})"><CornerUpLeft :size="14"/>还原已选项</button>
        <button v-if="view.type==='plan'" :class="view.kind==='trash'?'danger':'primary'" :disabled="busy" @click="emit('apply',view)">确认{{labels[view.kind]}}</button>
        <button v-if="view.type==='batch'" class="primary" :disabled="busy || view.entries.every(i=>i.conflict && policy==='skip')" @click="emit('transfer',view,policy)">开始{{view.upload?'上传':'下载'}}</button>
      </footer>
    </template>
  </dialog>
</template>
<style scoped>
.file-action { width:min(580px,calc(100vw - 24px)); max-height:calc(100dvh - 32px); padding:0 18px; font-size:13px; overflow:auto; overflow-wrap:anywhere; }
header,footer,.octal,.trash-row { display:flex; flex-direction:row; align-items:center; gap:8px; }
.file-action header,.file-action footer { position:sticky; z-index:1; background:var(--overlay); padding:12px 0; }
.file-action header { top:0; justify-content:space-between; }
.file-action footer { bottom:0; flex-wrap:wrap; justify-content:flex-end; border-top:1px solid var(--line); margin-top:14px; }
.file-action h2 { font-size:16px; margin:0; }
.machine,small,.file-action dt,.file-action p { color:var(--text); line-height:1.65; }
.machine,small { display:block; font-size:12px; opacity:.83; }
.path { display:block; padding:10px 0; color:var(--text); }
.file-action dl { display:grid; grid-template-columns:108px minmax(0,1fr); row-gap:5px; margin:6px 0 12px; }
.file-action dd { margin:0; align-self:center; }
fieldset { border:0; border-top:1px solid var(--line); padding:10px 0 0; }
legend { padding:0 10px 0 0; }
.permission { display:grid; grid-template-columns:minmax(85px,2fr) repeat(3,1fr); align-items:center; min-height:28px; }
.permission>:not(:first-child) { justify-self:center; }
.file-action input[type=checkbox] { width:16px; min-width:16px; height:16px; margin:0; accent-color:var(--accent); }
.octal { margin:10px 0; flex-wrap:wrap; }
.octal input { width:74px; }
.octal input,.octal select { min-height:30px; padding:5px 8px; }
.items { overflow:auto; max-height:42dvh; margin-top:10px; border-block:1px solid var(--line); }
.route { display:grid; grid-template-columns:minmax(0,1fr) 16px minmax(0,1fr); gap:10px; align-items:center; }
.route,.trash-row { padding:9px 3px; border-bottom:1px solid var(--line); }
.trash-row:hover { background:var(--raised); }
.file-action .warning { color:var(--warning); }
.file-action .danger,.file-action .problem { color:var(--danger); }
.file-action button { min-height:30px; }
.empty { padding:24px 0; text-align:center; }
</style>
