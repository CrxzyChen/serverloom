<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowUp, Download, FileText, Folder, Pencil, RefreshCw, Save, Upload, X } from 'lucide-vue-next'
import { applyTextareaInput, textareaText } from '../lib/file-text.mjs'

const props = defineProps({ server: Object, initialPath: String })
const emit = defineEmits(['ask', 'dirty'])
const directory = ref('/'), pathInput = ref('/'), entries = ref([]), selected = ref(null)
const busy = ref(false), saving = ref(false), error = ref(''), notice = ref('')
const preview = ref(null), editing = ref(false), draft = ref(''), editor = ref(null), editButton = ref(null)
const originalText = computed(() => textareaText(preview.value?.text || ''))
const dirty = computed(() => editing.value && draft.value !== preview.value?.text)
const editorText = computed(() => textareaText(draft.value))
const editorStatus = ref('')
let id, disposed = false, opener
const join = name => (directory.value === '/' ? '/' : directory.value + '/') + name
const size = bytes => bytes < 1024 ? bytes + ' B' : bytes < 1048576 ? (bytes / 1024).toFixed(1) + ' KiB' : (bytes / 1048576).toFixed(1) + ' MiB'

async function run(fn) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await fn()
  } catch (e) {
    error.value = e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/, '')
  } finally { busy.value = false }
}
async function connect() {
  if (id) await window.servers.closeTool(id)
  const result = await window.servers.openTool({ serverId: props.server.id, kind: 'files' })
  if (disposed) { await window.servers.closeTool(result.id); return }
  id = result.id
  return result.home
}
async function list(target) {
  const data = await window.servers.listFiles(id, target)
  directory.value = pathInput.value = data.path
  entries.value = data.entries
  selected.value = null
  preview.value = null
  notice.value = data.truncated ? '目录超过 2000 项，仅展示前 2000 项' : `${entries.value.length} 个项目`
}
function open(entry, button) {
  selected.value = entry
  run(async () => {
    const filePath = join(entry.name)
    if (preview.value?.path !== filePath) preview.value = null
    if (entry.directory || entry.link) {
      try { await list(filePath); return } catch (e) { if (entry.directory) throw e }
    }
    const data = await window.servers.previewFile(id, filePath)
    preview.value = { name: entry.name, path: filePath, ...data }
    opener = button
  })
}
function transfer(upload) {
  run(async () => {
    const result = await window.servers.transferFile(id, upload ? directory.value : join(selected.value.name), upload)
    if (result.completed) { await list(directory.value); notice.value = upload ? '上传完成' : '下载完成' }
  })
}
function retry() {
  run(async () => {
    const target = id ? directory.value : props.initialPath
    const home = await connect()
    if (!home) return
    if (editing.value) editorStatus.value = '已重新连接'
    else await list(target || home)
  })
}
function canClose() {
  if (saving.value) return false
  return !dirty.value || window.confirm(`放弃对“${preview.value.name}”的未保存修改？`)
}
defineExpose({ canClose })
watch(dirty, value => emit('dirty', value), { flush: 'sync' })
watch(() => props.initialPath, value => {
  if (!value || !id || busy.value || !canClose()) return
  run(async () => { await list(value); editing.value = false; draft.value = '' })
})
onMounted(retry)
onBeforeUnmount(() => {
  disposed = true
  if (id) window.servers.closeTool(id).catch(() => {})
})

async function startEditing() {
  if (!preview.value?.revision || busy.value) return
  draft.value = preview.value.text
  error.value = editorStatus.value = ''
  editing.value = true
  await nextTick()
  editor.value?.focus()
}
function changeDraft(event) {
  const value = event.target.value
  const original = preview.value.text
  const defaultEnding = original.match(/\r\n|[\r\n]/)?.[0] || '\n'
  draft.value = value === originalText.value ? original : applyTextareaInput(draft.value, value, defaultEnding)
  editorStatus.value = ''
}
async function save() {
  if (busy.value || !dirty.value) return
  await run(async () => {
    saving.value = true
    try {
      const file = preview.value
      const result = await window.servers.saveFile(id, file.path, draft.value, file.revision)
      const entry = entries.value.find(item => item.name === file.name)
      if (entry) { entry.size = result.size; entry.modified = result.modified }
      preview.value = { ...file, text: draft.value, revision: result.revision }
      editorStatus.value = '已保存'
    } finally { saving.value = false }
  })
}
async function reloadFile() {
  if (busy.value || !canClose()) return
  await run(async () => {
    const file = preview.value
    const data = await window.servers.previewFile(id, file.path)
    preview.value = { ...file, ...data }
    draft.value = data.text
    editing.value = !!data.revision
    editorStatus.value = '已重新读取'
  })
}
async function leaveEditor() {
  if (busy.value || !canClose()) return
  editing.value = false
  draft.value = error.value = ''
  await nextTick()
  editButton.value?.focus()
}
async function closePreview() {
  preview.value = null
  await nextTick()
  opener?.focus()
}
function editorKey(event) {
  if (editing.value && (event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
    event.preventDefault()
    save()
  }
}
</script>

<template>
  <section class="tool-pane files-pane">
      <form v-show="!editing" class="tool-toolbar" @submit.prevent="run(() => list(pathInput))">
        <button type="button" aria-label="上级目录" :disabled="busy" @click="run(() => list(directory.replace(/\/[^/]+\/?$/, '') || '/'))"><ArrowUp :size="15" /></button>
        <input v-model="pathInput" :disabled="busy" aria-label="服务器目录" />
        <button aria-label="刷新目录" :disabled="busy"><RefreshCw :size="15" /></button>
        <button type="button" :disabled="busy" @click="transfer(true)"><Upload :size="15" />上传</button>
        <button type="button" :disabled="busy || !selected || selected.directory" @click="transfer(false)"><Download :size="15" />下载</button>
      </form>
      <div v-if="error && !editing" class="pane-error" role="alert">{{ error }}<button :disabled="busy" @click="retry">重新连接</button></div>
      <div v-show="!editing" class="tool-caption">{{ server.name }} · {{ busy ? '正在读取 / 传输…' : notice }}</div>
      <div v-show="!editing" class="file-table">
        <table>
          <thead><tr><th>名称</th><th>大小</th><th>权限</th><th>修改时间</th></tr></thead>
          <tbody>
            <tr v-for="entry in entries" :key="entry.name" :class="{ selected: selected?.name === entry.name }" @click="selected = entry">
              <td><button :disabled="busy" @click="open(entry, $event.currentTarget)"><Folder v-if="entry.directory" :size="16" /><FileText v-else :size="16" />{{ entry.name }}{{ entry.link ? ' ↗' : '' }}</button></td>
              <td>{{ entry.directory ? '—' : size(entry.size) }}</td><td>{{ entry.mode }}</td><td>{{ new Date(entry.modified).toLocaleString('zh-CN') }}</td>
            </tr>
          </tbody>
        </table>
        <p v-if="!entries.length && !busy && !error" class="list-empty">此目录为空</p>
      </div>
    <section v-if="preview" class="file-preview" :class="{ editing }" :aria-label="editing ? '文件编辑器' : '文件预览'" @keydown="editorKey">
      <div class="tool-toolbar">
        <strong :title="preview.path">{{ preview.name }}</strong>
        <template v-if="editing">
          <span class="file-editor-status" :class="{ dirty }" role="status">{{ saving ? '正在保存…' : busy ? '正在连接 / 读取…' : editorStatus || (dirty ? '未保存' : '') }}</span>
          <button class="primary" :disabled="busy || !dirty" title="保存文件 (Ctrl+S / ⌘S)" @click="save"><Save :size="15" />保存</button>
          <button aria-label="退出编辑" title="退出编辑" :disabled="busy" @click="leaveEditor"><X :size="16" /></button>
        </template>
        <template v-else>
          <span v-if="preview.editReason">{{ preview.editReason }}</span>
          <button v-if="preview.revision" ref="editButton" :disabled="busy" @click="startEditing"><Pencil :size="15" />编辑</button>
          <button @click="emit('ask', { serverId: server.id, text: `请分析服务器 ${server.name} 的文件 ${preview.path}，先只读检查。` })">交给 Copilot</button>
          <button aria-label="关闭文件预览" @click="closePreview"><X :size="16" /></button>
        </template>
      </div>
      <template v-if="editing">
        <div class="file-editor-path" :title="preview.path">{{ preview.path }}</div>
        <div v-if="error" class="pane-error" role="alert">
          {{ error }}
          <button :disabled="busy" @click="retry">重新连接</button>
          <button :disabled="busy" @click="reloadFile">重新读取</button>
        </div>
        <textarea ref="editor" class="file-editor-input" :aria-label="'编辑 ' + preview.name" :value="editorText" :readonly="busy" spellcheck="false" autocapitalize="off" wrap="off" @input="changeDraft"></textarea>
      </template>
      <pre v-else>{{ preview.text }}</pre>
    </section>
  </section>
</template>
