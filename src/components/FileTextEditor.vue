<script setup>
import { computed, nextTick, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { ChevronDown, ChevronUp, Search, X } from 'lucide-vue-next'
import { replaceMatches, markedLine } from '../lib/file-editor.mjs'

const props=defineProps({ name:String, value:String, readonly:Boolean })
const emit=defineEmits(['input'])
const input=ref(null), field=ref(null), top=ref(0), left=ref(0), height=ref(600)
const query=ref(''), substitute=ref(''), open=ref(false), replacing=ref(false), feedback=ref('')
const lineHeight=21, padding=12
const lines=computed(()=>props.value.split('\n'))
const digits=computed(()=>Math.max(3,String(lines.value.length).length))
const first=computed(()=>Math.max(0,Math.floor(top.value/lineHeight)-4))
const shown=computed(()=>lines.value.slice(first.value,first.value+Math.ceil(height.value/lineHeight)+10)
  .map((line,index)=>({number:first.value+index+1,tokens:markedLine(line,open.value?query.value:'')})))
const offset=computed(()=>first.value*lineHeight+padding-top.value+'px')
const occurrences=computed(()=>{
  if (!open.value || !query.value) return 0
  let n=0,i=0
  while ((i=props.value.indexOf(query.value,i))!==-1) { n++;i+=query.value.length }
  return n
})

function focus() { input.value?.focus() }
function sync() {
  if (!input.value) return
  top.value=input.value.scrollTop
  left.value=input.value.scrollLeft
  height.value=input.value.clientHeight
}
let resize
onMounted(()=>{
  resize=new ResizeObserver(sync)
  resize.observe(input.value)
  sync()
})
onBeforeUnmount(()=>resize?.disconnect())
watch(()=>props.value,()=>nextTick(sync))
watch([query,substitute],()=>{feedback.value=''})
defineExpose({focus,search})

async function search(replace=false) {
  const node=input.value
  const selected=node.value.slice(node.selectionStart,node.selectionEnd)
  if (selected && selected.length<=512 && !selected.includes('\n')) query.value=selected
  open.value=true
  replacing.value=replace
  feedback.value=''
  await nextTick()
  field.value.focus()
  field.value.select()
}
function close() {
  open.value=false
  focus()
}
function find(previous=false) {
  const node=input.value, word=query.value, text=node.value
  if (!word || !occurrences.value) return
  const start=node.selectionStart
  let index=previous ? (start>=word.length ? text.lastIndexOf(word,start-word.length) : -1)
    : text.indexOf(word,node.selectionEnd)
  if (index===-1) index=previous ? text.lastIndexOf(word) : text.indexOf(word)
  if (index===-1) return
  focus()
  node.setSelectionRange(index,index+word.length)
  const before=text.slice(0,index), line=before.split('\n').length-1
  node.scrollTop=Math.max(0,padding+line*lineHeight-node.clientHeight/2)
  const ruler=document.createElement('span')
  ruler.className='measure'
  ruler.style.cssText='position:absolute;visibility:hidden;white-space:pre;tab-size:4;font:inherit'
  ruler.textContent=before.slice(before.lastIndexOf('\n')+1)
  node.parentElement.appendChild(ruler)
  const x=ruler.getBoundingClientRect().width
  ruler.remove()
  node.scrollLeft=Math.max(0,x-node.clientWidth/3)
  feedback.value=''
  sync()
}
function replace(all) {
  if (props.readonly || !occurrences.value || !query.value) return
  const node=input.value
  let next=substitute.value, count=1
  if (all) {
    try {
      const result=replaceMatches(node.value,query.value,substitute.value)
      next=result.text
      count=result.count
    } catch(e) { feedback.value=e.message;return }
    node.select()
  } else if (node.value.slice(node.selectionStart,node.selectionEnd)!==query.value) find()
  focus()
  // Let Chromium keep the replacement as one native undo step.
  const changed=document.execCommand(next?'insertText':'delete',false,next)
  if (!changed) {
    node.setRangeText(next,node.selectionStart,node.selectionEnd,'end')
    node.dispatchEvent(new Event('input',{bubbles:true}))
  }
  feedback.value='已替换 '+count+' 处'
}
function key(event) {
  if (event.isComposing) return
  const action=event.key.toLowerCase()
  if ((event.ctrlKey||event.metaKey) && (action==='f'||action==='h')) {
    event.preventDefault()
    search(action==='h')
  } else if (open.value && action==='escape') {
    event.preventDefault()
    close()
  } else if (open.value && action==='f3') {
    event.preventDefault()
    find(event.shiftKey)
  }
}
</script>

<template>
  <section class="code-editor" @keydown="key">
    <div v-if="open" class="find-bar">
      <div>
        <Search :size="15"/>
        <input ref="field" v-model="query" aria-label="查找文本" placeholder="查找文本" maxlength="512" @keydown.enter.prevent="find($event.shiftKey)"/>
        <small role="status">{{ feedback || (query ? occurrences+' 处' : '区分大小写') }}</small>
        <button :disabled="!occurrences" aria-label="上一处" title="上一处 (Shift+F3)" @click="find(true)"><ChevronUp :size="15"/></button>
        <button :disabled="!occurrences" aria-label="下一处" title="下一处 (F3)" @click="find()"><ChevronDown :size="15"/></button>
        <button :aria-expanded="replacing" @click="replacing=!replacing">替换</button>
        <button aria-label="关闭查找" title="关闭查找 (Esc)" @click="close"><X :size="15"/></button>
      </div>
      <div v-if="replacing">
        <input v-model="substitute" aria-label="替换为" placeholder="替换为" maxlength="4096" @keydown.enter.prevent="replace(false)"/>
        <button :disabled="readonly || !occurrences" @click="replace(false)">替换当前</button>
        <button :disabled="readonly || !occurrences" @click="replace(true)">全部替换</button>
      </div>
    </div>
    <div class="code-space" :style="{'--line-height':lineHeight+'px','--code-padding':padding+'px'}">
      <div class="numbers" aria-hidden="true" :style="{width:'calc('+digits+'ch + 22px)'}">
        <div :style="{transform:'translateY('+offset+')'}">
          <div v-for="line in shown" :key="line.number">{{ line.number }}</div>
        </div>
      </div>
      <div class="code-area">
        <div class="paint" aria-hidden="true" :style="{transform:'translate('+(-left+padding)+'px,'+offset+')'}">
          <div v-for="line in shown" :key="line.number" class="paint-line"><span v-for="(token,i) in line.tokens" :key="i" :class="token.type">{{ token.text }}</span></div>
        </div>
        <textarea ref="input" class="file-editor-input" :aria-label="'编辑 ' + name" :value="value" :readonly="readonly"
          spellcheck="false" autocapitalize="off" autocomplete="off" wrap="off" @scroll="sync" @input="feedback='';emit('input',$event)"></textarea>
      </div>
    </div>
  </section>
</template>

<style scoped>
.code-editor { flex:1; display:flex; flex-direction:column; min-height:0; min-width:0; }
.find-bar { flex:none; border-bottom:1px solid var(--line); padding:6px 12px; }
.find-bar>div { display:flex; gap:5px; align-items:center; flex-wrap:wrap; }
.find-bar>div+div { margin-top:5px; }
.find-bar input { flex:1 1 96px; min-width:60px; font:12px/18px Consolas,monospace; padding:5px 8px; }
.find-bar small { color:var(--muted); font-size:12px; }
.find-bar button { min-height:28px; min-width:28px; font-size:12px; padding:4px 6px; }
.find-bar button[aria-expanded=true] { color:var(--accent); background:var(--accent-soft); }
.code-space { flex:1; min-height:0; min-width:0; display:flex; background:var(--canvas); font:13px/var(--line-height) Consolas,'Cascadia Mono',monospace; font-variant-ligatures:none; }
.numbers { flex:none; text-align:right; user-select:none; color:var(--muted); overflow:hidden; padding:0 10px; background:var(--surface); border-right:1px solid var(--line); }
.code-area { position:relative; flex:1; min-width:0; overflow:hidden; }
.paint { position:absolute; top:0; left:0; pointer-events:none; user-select:none; color:var(--text); }
.paint-line,.code-area .file-editor-input { tab-size:4; font:inherit; font-variant-ligatures:none; letter-spacing:normal; white-space:pre; overflow-wrap:normal; }
.paint-line { height:var(--line-height); }
.code-area .file-editor-input { margin:0; position:absolute; inset:0; height:100%; padding:var(--code-padding); background:transparent; color:transparent; caret-color:var(--text); }
.file-editor-input::selection { background:color-mix(in srgb,var(--accent) 32%,transparent); color:transparent; }
.paint .match { background:color-mix(in srgb,var(--warning) 22%,transparent); color:var(--warning); outline:1px solid var(--warning); }
.paint .comment { color:var(--muted); }
.paint .key { color:var(--accent); }
.paint .number,.paint .keyword { color:var(--warning); }
.paint .string { color:var(--success); }
@media (forced-colors:active) {
  .paint { display:none; }
  .code-area .file-editor-input { color:CanvasText; }
}
</style>
