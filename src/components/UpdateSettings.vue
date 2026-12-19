<script setup>
import { computed } from 'vue'
import MarkdownMessage from './MarkdownMessage.vue'
const props = defineProps({ state: { type: Object, required: true } })
const emit = defineEmits(['action'])
const locked = computed(() => !props.state.version || !['idle','current','available','error'].includes(props.state.phase))
const size = bytes => (bytes / 1048576).toFixed(1) + ' MiB'
function settings(key, value) { emit('action','updateSettings',{channel:props.state.channel,autoCheck:props.state.autoCheck,[key]:value}) }
</script>
<template>
  <section id="software-updates" class="update-settings" aria-labelledby="update-heading">
    <div class="update-heading"><div><h3 id="update-heading">关于与更新</h3><p>NodeTern 巡燕 · {{state.version}} · {{state.installed?'安装版':'便携版 / 开发环境'}}</p></div><button :disabled="locked" @click="emit('action','checkUpdate')">{{state.phase==='checking'?'正在检查…':'检查更新'}}</button></div>
    <div class="update-preferences"><label>更新通道<select aria-label="更新通道" :value="state.channel" :disabled="locked" @change="settings('channel',$event.target.value)"><option value="stable">Stable · 稳定版</option><option value="beta">Beta · 公测版</option><option value="alpha">Alpha · 预览版</option></select></label><label class="update-check"><input type="checkbox" :checked="state.autoCheck" :disabled="locked" @change="settings('autoCheck',$event.target.checked)"/>自动检查更新</label></div>
    <p>{{state.channel==='beta'?'仅接收 Beta 和正式版，不接收后续 Alpha。':state.channel==='alpha'?'接收 Alpha、Beta 和正式版。':'仅接收正式版。'}}切换通道只检查更高版本。</p>
    <p v-if="!state.installed">便携版可查看新版本并下载；安装一次安装版后，即可在软件内升级。</p>
    <div class="update-result" role="status" aria-live="polite">
      <p v-if="state.phase==='current'">当前通道暂无更新。</p>
      <p v-if="state.error" class="update-error">{{state.error}}</p>
      <template v-if="state.available">
        <div class="release-summary">
          <strong>新版本 {{state.available.version}}</strong>
          <span v-if="state.installed && state.available.assets?.length">安装包 {{size(state.available.assets[0].size)}}</span>
        </div>
      </template>
      <div v-if="state.phase==='downloading'">
        <div class="release-summary"><p>正在下载并校验 {{state.progress}}%</p><span v-if="state.transferred">已传输 {{size(state.transferred)}}</span></div>
        <progress :value="state.progress" max="100" aria-label="更新下载进度"/>
      </div>
      <p v-if="state.phase==='picking'">请选择刚下载的 ZIP 或 EXE 文件。</p>
      <div v-if="state.phase==='verifying'">
        <p>正在本机核对 SHA-256 · {{state.progress}}%</p>
        <progress :value="state.progress" max="100" aria-label="核对文件进度"/>
      </div>
      <p v-if="!state.installed && state.verified" class="update-verified">文件大小和 SHA-256 一致 · {{state.verified}}</p>
      <p v-if="state.phase==='canceling'">正在取消下载…</p>
      <p v-if="state.phase==='ready'">安装包校验通过。重启前会等待任务和文件操作完成，正常退出不会安装。</p>
      <p v-if="state.phase==='confirming'">请在系统对话框中确认是否更新。</p>
      <p v-if="state.phase==='resuming'">正在恢复任务调度…</p>
      <p v-if="state.phase==='waiting'">等待当前工作完成：{{state.blockers?.tasks||0}} 个执行任务，{{state.blockers?.operations||0}} 个操作。新任务已暂停；等待审批的任务仍需你处理。</p>
      <p v-if="state.phase==='waiting' && state.blockers?.fileEditorDirty">请在文件管理器中保存或放弃修改，随后将继续更新。</p>
      <p v-if="state.phase==='installing'">正在准备安装并重启…</p>
    </div>
    <div class="update-actions">
      <button v-if="state.installed && state.available && ['available','error'].includes(state.phase)" class="primary" @click="emit('action','downloadUpdate')">{{state.phase==='error'?'重试下载':'下载更新'}}</button>
      <button v-if="state.phase==='downloading'" @click="emit('action','cancelUpdate')">取消下载</button>
      <button v-if="state.phase==='ready'" class="primary" @click="emit('action','installUpdate')">重启并更新</button>
      <button v-if="state.phase==='ready'" @click="emit('action','cancelUpdate')">稍后再说</button>
      <button v-if="state.phase==='waiting'" @click="emit('action','cancelUpdate')">取消等待</button>
      <button @click="emit('action','openRelease')">{{state.installed?'打开版本下载页':'前往发布页下载'}}</button>
      <button v-if="!state.installed && state.phase==='available' && state.available?.assets?.some(asset=>asset.sha256)" @click="emit('action','verifyUpdate')">核对下载文件</button>
      <button v-if="state.phase==='verifying'" @click="emit('action','cancelUpdate')">取消核对</button>
    </div>
    <div v-if="state.available" class="release-details" :key="state.available.version">
        <details name="update-files"><summary>查看更新日志</summary><MarkdownMessage :source="state.available.notes || '此版本未提供更新说明。'"/></details>
        <details name="update-files" v-if="state.available.assets?.length">
          <summary>文件与校验值</summary>
          <div class="release-file" v-for="asset in state.available.assets" :key="asset.name">
            <strong>{{asset.name}}</strong> · {{size(asset.size)}}
            <code v-if="asset.sha512">SHA-512 (Base64)　<span>{{asset.sha512}}</span></code>
            <code v-else-if="asset.sha256">SHA-256　<span>{{asset.sha256}}</span></code>
            <p v-else>发布页未提供此文件的 SHA-256。</p>
          </div>
          <p>校验值用于核对文件内容。安装前请另行确认发布者。</p>
        </details>
    </div>
    <p v-if="state.checkedAt">上次检查：{{new Date(state.checkedAt).toLocaleString()}}</p>
  </section>
</template>
<style scoped>
.release-details{margin-top:12px;overflow-wrap:anywhere}.release-details details{border-top:1px solid var(--line)}
.release-file code span{user-select:all}.update-settings .update-verified{color:var(--accent)}
.release-summary{display:flex;align-items:baseline;flex-wrap:wrap;gap:4px 12px}.release-summary span{font-size:12px;color:var(--muted)}
.release-file{padding:12px 0;border-top:1px solid var(--line);font-size:12px;line-height:1.6;user-select:text}
.release-file code{display:block;margin-top:5px;font-size:12px;overflow-wrap:anywhere}
.update-settings{padding:28px 0;border-bottom:1px solid var(--line);min-width:0;scroll-margin-top:20px}.update-heading{display:flex;justify-content:space-between;gap:12px;align-items:center}.update-heading button{flex-shrink:0}.update-settings p{font-size:12px;line-height:1.8;margin-top:8px;color:var(--muted)}.update-preferences{display:flex;gap:18px;align-items:center;flex-wrap:wrap;margin-top:18px}.update-preferences label{display:flex;gap:8px;align-items:center;font-size:12px}.update-preferences select{max-width:100%;padding:7px}.update-check input{accent-color:var(--accent)}.update-actions{display:flex;gap:8px;flex-wrap:wrap;margin-top:12px}.update-result{margin-top:12px;overflow-wrap:anywhere}.update-result strong{font-size:13px}.release-details summary{cursor:pointer;font-size:12px;padding:10px 0;min-height:28px}.update-error{color:var(--danger)!important}progress{width:100%;height:6px;accent-color:var(--accent)}details{max-height:280px;overflow:auto}
</style>
