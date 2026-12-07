<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { RefreshCw, Settings2, Activity, Download, Upload } from 'lucide-vue-next'
import BandwidthPane from './BandwidthPane.vue'
import { seriesPaths, bytes } from '../lib/monitor.mjs'
const props=defineProps({server:Object,active:Boolean}),emit=defineEmits(['ask'])
const state=ref(null),catalog=ref([]),rx=ref(null),tx=ref(null),busy=ref(false),error=ref(''),progress=ref(''),realtime=ref(false),settings=ref(false),installReview=ref(false),nic=ref(''),hours=ref(1),lastRead=ref(0),maintenance=ref(false)
const config=ref({intervalSeconds:5,budgetMiB:1024,modules:['network','system']})
const uninstallReview=ref(false)
const diagnostic=ref(null)
let timer,disposed=false
const unsubscribe=window.servers.onEvent(e=>{if(e.method==='collector/progress'&&e.params.serverId===props.server.id)progress.value=e.params.message})
const interfaces=computed(()=>[...new Set(catalog.value.filter(m=>m.name==='network.rx_bytes').map(m=>m.entity))])
const maximum=computed(()=>Math.max(1024,...[...(rx.value?.points||[]),...(tx.value?.points||[])].map(p=>p.value||0)))
const statusText=computed(()=>error.value?'查询失败 · 显示上次数据':!state.value?'正在查询':!state.value.installed?'尚未安装':state.value.data?.error?'采集异常':Date.now()/1000-(state.value.data?.lastSample||0)>Math.max(30,config.value.intervalSeconds*3)?'采样已过期':'正在采集')
const latest=data=>{const p=data?.points?.at(-1);return p&&p.invalid===0?p.value:null}
const message=e=>String(e?.message||e).replace(/^Error invoking remote method '[^']+': (?:Error: )?/,'')
const total=data=>data?.points?.reduce((sum,p)=>sum+p.total,0)
function paths(data){return data?seriesPaths(data.points,data.from,data.to,maximum.value,data.stepSeconds):[]}
async function load(){
 clearTimeout(timer);if(disposed||busy.value||maintenance.value||!props.active||realtime.value||document.hidden)return
 busy.value=true
 try{
  const to=Math.floor(Date.now()/1000),from=to-hours.value*3600
  const result=await window.servers.collectorSnapshot(props.server.id,{from,to,entity:nic.value});state.value={installed:result.installed,data:result.status}
  diagnostic.value=result.diagnostic||null
  if(result.unavailable){error.value=result.error;return}
  if(result.installed){
   if(!settings.value&&!installReview.value&&result.status.config)config.value={...result.status.config}
   catalog.value=result.catalog;nic.value=result.entity;rx.value=result.rx;tx.value=result.tx
  }
  lastRead.value=Date.now();error.value=''
 }catch(e){error.value=message(e)}finally{busy.value=false;if(!disposed&&props.active&&!realtime.value)timer=setTimeout(load,15000)}
}
async function install(){
 clearTimeout(timer)
 maintenance.value=true;progress.value='准备部署';error.value=''
 try{await window.servers.collectorInstall(props.server.id,JSON.parse(JSON.stringify(config.value)));installReview.value=false;settings.value=false}
 catch(e){error.value=message(e);maintenance.value=false;return}finally{maintenance.value=false}
 await load()
}
async function manage(action){clearTimeout(timer);maintenance.value=true;error.value='';progress.value=action==='start'?'正在启动并验证采集服务':'正在维护采集服务';try{const result=await window.servers.collectorManage(props.server.id,action);if(result.completed===false){diagnostic.value=result.diagnostic;error.value=result.message;return}if(action==='uninstall'){uninstallReview.value=false;settings.value=false;rx.value=null;tx.value=null}}catch(e){error.value=message(e);maintenance.value=false;return}finally{maintenance.value=false}await load()}
function analyze(){emit('ask',{serverId:props.server.id,text:`请通过 servers_monitor_query 查询并分析 ${props.server.name} 的网络历史。网卡 ${nic.value}，UTC Unix 秒范围 ${rx.value?.from} 至 ${rx.value?.to}。检查数据完整性，再分析异常；不根据网卡流量猜测进程归因。`})}
function visibility(){if(!document.hidden)load()}
document.addEventListener('visibilitychange',visibility)
watch([()=>props.active,realtime,hours,nic],()=>{if(!busy.value)load()},{immediate:true})
onBeforeUnmount(()=>{disposed=true;clearTimeout(timer);unsubscribe();document.removeEventListener('visibilitychange',visibility)})
</script>
<template>
 <section class="tool-pane monitor-pane">
  <div class="tool-toolbar monitor-toolbar"><Activity :size="16"/><strong>{{server.name}} / 网络监控</strong><span class="tool-status" role="status">{{maintenance?progress:statusText}}</span><button :disabled="busy||maintenance" aria-label="刷新监控" title="刷新监控" @click="load"><RefreshCw :size="15"/></button><button v-if="state?.installed" :disabled="maintenance" aria-label="监控设置" title="监控设置" @click="settings=!settings"><Settings2 :size="15"/></button></div>
  <p v-if="error" class="pane-error" role="alert">{{error}} <button :disabled="busy||maintenance" @click="load">重试查询</button></p>
  <p v-else-if="state?.data?.error" class="pane-error" role="alert">采集服务：{{state.data.error}}</p>
  <div v-if="diagnostic" class="monitor-progress"><div class="monitor-actions"><button :disabled="busy||maintenance" @click="manage('start')">启动并验证</button><button :disabled="busy||maintenance" @click="settings=true">打开修复设置</button></div><details><summary>服务状态与启动日志</summary><p>服务 {{diagnostic.properties?.ActiveState||'未知'}} / {{diagnostic.properties?.SubState||'未知'}} · 退出状态 {{diagnostic.properties?.ExecMainStatus||'未知'}}</p><pre style="white-space:pre-wrap;overflow-wrap:anywhere;max-height:240px;overflow:auto">{{diagnostic.logs||diagnostic.diagnosticError||'暂无可读取日志'}}</pre><p>{{diagnostic.rawError}}</p></details></div>
  <div v-if="maintenance" class="monitor-progress" role="status">{{progress||'正在维护采集服务…'}} · 关闭视图不会撤销远程操作</div>
  <template v-if="realtime"><div class="monitor-mode"><button @click="realtime=false">返回长期监控</button><span>实时模式仅在此页面可见时采样</span></div><BandwidthPane :server="server" :active="active" @ask="emit('ask',$event)"/></template>
  <div v-else class="monitor-content">
   <section v-if="state&&!state.installed&&!installReview" class="monitor-welcome"><div class="eyebrow">PERSISTENT NETWORK MONITORING</div><h2>启用长期网络监控</h2><p>在此服务器持续记录带宽与流量。关闭客户端后仍继续采集，历史数据保存在服务器本机。</p><p>通过现有 SSH 安装轻量服务，无需开放公网端口。</p><div class="monitor-actions"><button class="primary" @click="installReview=true">安装并启用</button><button @click="realtime=true">仅查看实时数据</button></div><small>首版支持 Linux x64 / ARM64 与 systemd，需要管理员权限。</small></section>
   <section v-if="installReview||settings" class="monitor-settings">
    <h3>{{state?.installed?'采集器设置与升级':'安装采集器'}}</h3>
    <p>安装系统服务并设置开机启动；数据保存在服务器，查询沿用当前 SSH 账户。需要 root 或已配置的免交互 sudo 权限。</p>
    <div class="monitor-fields"><label>采集间隔（秒）<input v-model.number="config.intervalSeconds" type="number" min="5" max="300" :disabled="maintenance"/></label><label>存储预算（MiB）<input v-model.number="config.budgetMiB" type="number" min="64" max="102400" :disabled="maintenance"/></label></div>
    <p>保留策略：5 秒桶 48 小时、分钟数据 30 天、小时数据 365 天。较慢采样不会补造数据。预算不足时优先清理最旧的高精度数据。</p>
    <p><code>/var/lib/serverloom-collector</code> · 默认启用网络与系统模块</p>
    <div class="monitor-actions"><button :disabled="busy||maintenance" @click="install">{{state?.installed?'保存配置并安装内置版本':'确认并安装'}}</button><button :disabled="maintenance" @click="installReview=false;settings=false">取消</button></div>
    <template v-if="state?.installed"><p>当前采集器 {{state.data?.version}} · 查询协议 {{state.data?.protocol}}</p><div class="monitor-actions"><button :disabled="maintenance||busy" @click="manage('stop')">停止采集</button><button :disabled="maintenance||busy" @click="manage('start')">启动采集</button><button :disabled="maintenance||busy" @click="manage('disable')">停用并取消开机启动</button><button @click="realtime=true">仅查看实时数据</button><button :disabled="maintenance||busy" @click="uninstallReview=true">卸载采集器</button></div><p>停用保留全部历史数据。关闭 Tab 不会停止采集。</p>
    <div v-if="uninstallReview" role="group" aria-label="确认卸载采集器"><p>将停止服务并删除已标记为 ServerLoom 管理的采集器程序、旧程序及 systemd 服务文件。配置、历史数据、查询账户与组保留，重新安装后可继续使用历史。</p><p><code>/usr/local/lib/serverloom-collector/{collector,previous,collector.next}</code><br/><code>/etc/systemd/system/serverloom-collector.service</code></p><div class="monitor-actions"><button :disabled="maintenance||busy" @click="manage('uninstall')">确认卸载，保留历史</button><button @click="uninstallReview=false">取消卸载</button></div></div></template>
   </section>
   <template v-if="state?.installed&&!installReview">
    <div class="monitor-filters"><label>网卡 <select v-model="nic" :disabled="busy||maintenance"><option v-for="name in interfaces" :key="name">{{name}}</option></select></label><label>时间 <select v-model.number="hours" :disabled="busy||maintenance"><option :value="1">最近 1 小时</option><option :value="24">最近 24 小时</option><option :value="168">最近 7 天</option><option :value="720">最近 30 天</option></select></label><span>{{busy?'正在查询…':lastRead?'最近查询 '+new Date(lastRead).toLocaleTimeString():'等待数据'}}</span></div>
    <div class="monitor-metrics"><div><span><Download :size="13"/> 接收速率</span><strong>{{bytes(latest(rx),true)}}</strong></div><div><span><Upload :size="13"/> 发送速率</span><strong>{{bytes(latest(tx),true)}}</strong></div><div><span>区间接收 · 已记录</span><strong>{{bytes(total(rx))}}</strong></div><div><span>区间发送 · 已记录</span><strong>{{bytes(total(tx))}}</strong></div></div>
    <div class="monitor-chart"><div class="chart-heading"><strong>带宽趋势</strong><span>纵轴上限 {{bytes(maximum,true)}}</span></div><svg viewBox="0 0 600 190" preserveAspectRatio="none" role="img" aria-label="历史网卡接收和发送速率，断档不连接"><path d="M0 170H600 M0 95H600 M0 20H600" class="chart-grid"/><polyline v-for="(path,i) in paths(rx)" :key="'rx'+i" :points="path" class="chart-rx"/><polyline v-for="(path,i) in paths(tx)" :key="'tx'+i" :points="path" class="chart-tx"/></svg><div class="chart-heading"><span>{{rx?new Date(rx.from*1000).toLocaleString():'—'}}</span><span>{{rx?new Date(rx.to*1000).toLocaleString():'—'}}</span></div><p class="chart-legend"><span>接收</span><span>发送</span>分辨率 {{rx?.resolutionSeconds||'—'}} 秒 · 缺失数据留空</p></div>
    <p v-if="!rx?.points?.length" class="list-empty">此时间范围暂无历史数据。采集器需要至少两次采样才能计算速率。</p>
    <p class="tool-caption">累计仅包含有效采样，区间边界按数据桶近似计算。虚拟接口可能重复计数；网卡流量不等于云厂商计费流量。</p>
    <div class="monitor-footer"><span>服务器存储 {{bytes(state.data?.storageBytes)}} · 最后采样 {{state.data?.lastSample?new Date(state.data.lastSample*1000).toLocaleString():'尚未完成'}}</span><button :disabled="!rx||busy" @click="analyze">让 Copilot 分析此区间</button></div>
    <table class="monitor-modules"><thead><tr><th>采集模块</th><th>状态</th><th>说明</th></tr></thead><tbody><tr v-for="(module,name) in state.data?.modules" :key="name"><td>{{name}}</td><td>{{module.available?'正常':'不可用'}}</td><td>{{module.error||'共享调度、历史存储与查询接口'}}</td></tr></tbody></table>
   </template>
   <p v-if="!state&&!error" class="list-empty">正在检查服务器采集器…</p>
  </div>
 </section>
</template>
