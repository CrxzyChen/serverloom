<script setup>
import { computed, nextTick, ref } from 'vue'
import { Bell, BellOff, Pause, Radio } from 'lucide-vue-next'
import { localDate, titles } from '../../electron/service-view.mjs'

const props=defineProps({row:Object, busy:Boolean, batch:String, now:Number})
const emit=defineEmits(['change'])
const confirming=ref(false)
const prompt=ref(null)
function confirm() {
  confirming.value=true
  nextTick(()=>prompt.value?.scrollIntoView({block:'center'}))
}
const monitor=computed(()=>props.row.watch)
const delivery={posted:'已提交系统', muted:'仅记录', unsupported:'系统不支持通知',
  pending:'通知结果未知', failed:'通知提交失败'}
function choose(mode) {
  confirming.value=false
  emit('change',mode)
}
</script>
<template>
  <section class="service-monitor" aria-label="后台监控">
    <div class="monitor-line">
      <strong><Radio :size="15"/> 后台监控</strong>
      <span v-if="monitor?.since" class="alarm">{{localDate(monitor.since)}} 起未恢复</span>
      <span v-else-if="monitor?.enabled">{{monitor.notify?'通知已开启':'仅记录'}} · 每 15 分钟</span>
      <span v-else>{{monitor?'已暂停':'未开启'}}</span>
      <div class="buttons">
        <template v-if="monitor?.enabled">
          <button :disabled="busy" @click="choose(monitor.notify?'silent':'on')">
            <component :is="monitor.notify?BellOff:Bell" :size="14"/>{{monitor.notify?'仅记录':'开启通知'}}
          </button>
          <button :disabled="busy" @click="choose('pause')"><Pause :size="14"/>暂停监控</button>
        </template>
        <button v-else-if="!confirming" :disabled="busy" @click="confirm">
          <Bell :size="14"/>{{monitor?'继续监控':'开启监控'}}
        </button>
      </div>
    </div>
    <div v-if="confirming" ref="prompt" class="consent">
      <strong>{{row.host.name}} · {{titles[row.kind]}} · {{row.name}}</strong>
      <p>允许 NodeTern 运行时每 15 分钟通过此主机的 SSH 连接只读查询该来源，窗口隐藏时也会执行。退出应用或暂停调度后停止。</p>
      <p>连续两次明确异常或恢复才提醒。只保存本机记录，系统通知仅显示数量。也可选择仅记录，不发通知。</p>
      <div class="buttons">
        <button class="primary" :disabled="busy" @click="choose('on')">监控并通知</button>
        <button :disabled="busy" @click="choose('silent')">仅记录</button>
        <button @click="confirming=false">取消</button>
      </div>
    </div>
    <template v-if="monitor">
      <p v-if="monitor.checkedAt">上次后台检查 · {{localDate(monitor.checkedAt)}} · {{monitor.status}}
        <span v-if="monitor.enabled && (now-monitor.checkedAt>1810 || monitor.checkedAt>now+5)" class="caution"> · 检查延迟或时间异常</span>
        <span v-else-if="monitor.pendingAt" class="caution"> · {{monitor.since?'恢复':'异常'}}待确认 1/2</span>
      </p>
      <p v-else-if="monitor.enabled">等待首次后台检查</p>
      <p v-if="monitor.enabled && monitor.since && monitor.requiresHealth && row.kind==='docker'">健康检查失败后需两次健康检查通过，单独显示运行中不会确认恢复。</p>
      <div v-for="e in monitor.events" :key="e.at+'-'+e.kind" class="notice" :class="{match:batch && batch===e.batch}">
        <strong v-if="batch && batch===e.batch" class="selected">本次通知 · {{row.host.name}} · {{row.name}}</strong>
        <span :class="e.kind==='alert'?'alarm':'ok'">{{e.kind==='alert'?'服务异常':'服务恢复'}} · {{e.status}}</span>
        <time>{{localDate(e.at)}}</time>
        <span>{{delivery[e.delivery]}}</span>
        <small v-if="e.kind==='recovery'">对应 {{localDate(e.since)}} 的异常</small>
      </div>
    </template>
  </section>
</template>
<style scoped>
.service-monitor{padding:0 0 12px;margin-bottom:12px;border-bottom:1px solid var(--line);overflow-wrap:anywhere}
.monitor-line,.buttons,strong,.notice{display:flex;align-items:center;flex-wrap:wrap;gap:7px}
.monitor-line span,p,.notice{color:var(--secondary);font-size:12px;line-height:1.6}
strong{font-size:14px}
.buttons{margin-left:auto}
button{min-height:32px;gap:5px;font-size:13px}
p{margin:7px 0 0}
.consent{padding:12px;margin-top:10px;border:1px solid var(--line-strong);border-radius:8px}
.consent .buttons{margin-top:11px}
.notice{margin-top:7px;gap:4px 13px;padding:5px 0}
.notice small{width:100%;font-size:12px}
.match{background:var(--accent-soft);border-radius:5px;padding:8px}
.selected{color:var(--accent);font-size:12px}
.monitor-line .alarm,.alarm{color:var(--danger)}.ok{color:var(--success)}.caution{color:var(--warning)}
@media (max-width:950px){.monitor-line .buttons{margin-left:0}}
</style>
