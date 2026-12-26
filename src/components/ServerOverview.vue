<script setup>
import ConnectionDiagnostics from './ConnectionDiagnostics.vue'
import ServiceStatus from './ServiceStatus.vue'
import { ref } from 'vue'
import { VeilIcon } from '@veil-kit/ui/vue'
import { Boxes, Pencil, RefreshCw } from 'lucide-vue-next'
const services=ref(false)
import { Terminal, FolderOpen, Network, ChevronRight, MessageSquare, ShieldCheck, Upload } from 'lucide-vue-next'
defineProps({ server: Object, testing: Boolean })
const emit = defineEmits(['open', 'edit', 'test', 'chat', 'migrate'])
const tools = [{ kind: 'ssh', title: 'SSH 终端', description: '持久连接 · 交互式 Shell', icon: Terminal }, { kind: 'files', title: '文件管理器', description: '浏览与编辑 · 上传与下载', icon: FolderOpen }, { kind: 'bandwidth', title: '网络监控', description: '长期采集 · 历史流量 · 实时查看', icon: Network }]
</script>
<template><section class="workspace-home"><div class="overview-title"><span class="tool-symbol"><VeilIcon icon="B163" :size="23"/></span><h1>{{ server.name }}</h1></div><p><code>{{ server.user || '用户名待补全' }}@{{ server.host }}:{{ server.port }}</code> · {{ server.group || '未分组' }}</p><p v-if="server.configStatus === 'draft'" class="pane-error">待补全：{{ server.missingFields.join('、') }}</p><p v-else>{{ server.lastConnection?.status === 'passed' ? '上次连接测试通过 · ' + new Date(server.lastConnection.checkedAt).toLocaleString('zh-CN') : '连接配置已就绪' }}</p><div class="workspace-actions"><button v-for="tool in tools" :key="tool.kind" :disabled="server.configStatus !== 'configured'" @click="emit('open', tool.kind, server)"><component :is="tool.icon" :size="20" /><span><strong>{{ tool.title }}</strong><small>{{ tool.description }}</small></span><ChevronRight :size="15" /></button></div><div class="home-secondary"><button @click="emit('edit', server)"><Pencil :size="15"/>编辑服务器</button><button class="primary" :disabled="testing || server.configStatus !== 'configured'" @click="emit('test', server)"><RefreshCw :size="15"/>{{ testing ? '测试中…' : '测试连接' }}</button><button :disabled="server.configStatus !== 'configured'" @click="services=true"><Boxes :size="15"/>服务状态</button><ConnectionDiagnostics :server="server"/><ServiceStatus v-if="services" :server="server" @close="services=false"/><button @click="emit('chat', server)"><MessageSquare :size="15" />新建 Copilot 对话</button><button @click="emit('migrate', server)"><Upload :size="15" />迁移到我的设备</button></div><div class="workspace-note"><ShieldCheck :size="17" /><span>此概览和打开的工具始终绑定 {{ server.name }}。单击左侧服务器打开概览，双击直接进入 SSH。</span></div></section></template>
