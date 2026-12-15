<script setup>
import { nextTick, onBeforeUnmount, ref, shallowRef } from 'vue'
const emit = defineEmits(['choose'])
const entries = shallowRef([]), menu = ref(null), point = ref({})
let anchor
async function open(event, items) {
  anchor = event.currentTarget
  const rect = anchor.getBoundingClientRect()
  const x = event.type === 'contextmenu' && event.clientX ? event.clientX : rect.left
  const y = event.type === 'contextmenu' && event.clientY ? event.clientY : rect.bottom
  entries.value = items
  await nextTick()
  const el = menu.value
  if (!el) return
  point.value = { left: Math.max(6,Math.min(x,innerWidth-el.offsetWidth-6))+'px',
    top: Math.max(6,Math.min(y,innerHeight-el.offsetHeight-6))+'px' }
  el.querySelector('button:enabled')?.focus({preventScroll:true})
  document.addEventListener('pointerdown',outside,true)
  window.addEventListener('resize',close)
  window.addEventListener('blur',close)
}
function outside(e) { if (!menu.value?.contains(e.target)) close() }
function close() {
  document.removeEventListener('pointerdown',outside,true)
  window.removeEventListener('resize',close)
  window.removeEventListener('blur',close)
  entries.value=[]
}
function key(e) {
  if (e.key==='Escape' || e.key==='Tab') { close(); anchor?.focus(); return }
  if (!['ArrowDown','ArrowUp','Home','End'].includes(e.key)) return
  e.preventDefault()
  const items=Array.from(menu.value.querySelectorAll('button:enabled'))
  const i=items.indexOf(document.activeElement)
  const n=e.key==='Home'?0:e.key==='End'?items.length-1:(i+(e.key==='ArrowDown'?1:-1)+items.length)%items.length
  items[n]?.focus()
}
function choose(id) { close(); emit('choose',id) }
defineExpose({ open, close })
onBeforeUnmount(close)
</script>
<template>
  <Teleport to="body">
    <div v-if="entries.length" ref="menu" role="menu" aria-label="文件操作" class="file-menu" :style="point" @keydown.stop="key">
      <button v-for="item in entries" :key="item.id" role="menuitem" :aria-label="item.label" :aria-keyshortcuts="item.key?.replace('Ctrl','Control')" :disabled="item.disabled" :class="{separated:item.separate, caution:item.id==='trash'}" @click="choose(item.id)">
        <component :is="item.icon" :size="15" aria-hidden="true"/><span>{{item.label}}</span><kbd v-if="item.key">{{item.key}}</kbd>
      </button>
    </div>
  </Teleport>
</template>
<style scoped>
.file-menu { position:fixed; z-index:300; width:230px; max-width:calc(100vw - 12px); max-height:calc(100vh - 12px); overflow:auto; padding:4px; background:var(--overlay); border:1px solid var(--line-strong); box-shadow:0 12px 32px #0005; border-radius:7px; }
.file-menu button { width:100%; justify-content:flex-start; gap:10px; padding:6px 10px; min-height:31px; background:transparent; border:0; font-size:12px; }
.file-menu button.separated { margin-top:4px; border-top:1px solid var(--line-strong); }
.file-menu button.caution { color:var(--danger); }
.file-menu button:enabled:hover,.file-menu button:focus-visible { background:var(--accent-soft); }
.file-menu kbd { margin-left:auto; color:var(--text); opacity:.75; font:11px 'Segoe UI',sans-serif; }
</style>
