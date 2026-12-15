<script setup>
import {ref} from 'vue'
import {FileDown,X} from 'lucide-vue-next'
const dialog=ref(null),report=ref(null),busy=ref(false),message=ref(''),done=ref(false)
const error=e=>e.message.replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
async function preview(){
  if(busy.value)return
  message.value=''
  done.value=false
  report.value=null
  busy.value=true
  if(!dialog.value.open)dialog.value.showModal()
  try {report.value=await window.servers.supportPreview()}
  catch(e){message.value=error(e)}
  finally{busy.value=false}
}
async function save(){
  if(busy.value||!report.value)return
  busy.value=true
  message.value=''
  try {
    done.value=await window.servers.supportExport(report.value.token)
    if(done.value)message.value='已保存到所选位置。'
  }catch(e){message.value=error(e)}
  finally{busy.value=false}
}
</script>
<template>
  <button :disabled="busy" @click="preview"><FileDown :size="14"/>预览诊断摘要</button>
  <Teleport to="body">
    <dialog ref="dialog" class="support" aria-label="本机诊断摘要" @close="report=null">
      <header><h2>本机诊断摘要</h2><button aria-label="关闭摘要" @click="dialog.close()"><X :size="16"/></button></header>
      <p>仅包含本机版本、组件状态和已留存的错误分类、次数与时间。不会导出服务器信息、凭据、对话、命令或日志正文。</p>
      <pre v-if="report" aria-label="待导出的内容" tabindex="0">{{report.body}}</pre>
      <p>请核对后在 5 分钟内另存为新文件。不会自动上传或发送。</p>
      <p v-if="message" role="status" :class="done?'ok':'problem'">{{message}}</p>
      <footer><button :disabled="busy" @click="preview">重新生成</button><button class="primary" :disabled="!report||busy||done" @click="save">另存为 JSON</button></footer>
    </dialog>
  </Teleport>
</template>
<style scoped>
.support { width:min(640px,93vw); max-height:87dvh; overflow:auto; padding:18px; }
header,footer { display:flex; align-items:center; justify-content:space-between; gap:10px; }
footer { justify-content:flex-end; margin-top:14px; }
h2 { font-size:16px; margin:0; }
p { font-size:12px; line-height:1.65; color:var(--text); margin:10px 0; }
pre { max-height:44dvh; overflow:auto; color:var(--text); background:var(--canvas); border-radius:8px; border:1px solid var(--line); padding:15px; margin:12px 0; white-space:pre-wrap; overflow-wrap:anywhere; font:12px/1.55 Consolas,monospace; }
.ok { color:var(--success); }.problem { color:var(--warning); }
</style>
