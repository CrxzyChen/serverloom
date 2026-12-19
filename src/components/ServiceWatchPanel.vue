<script setup>
import { computed, nextTick, ref } from 'vue'
import { Bell, BellOff, Pause, Radio } from 'lucide-vue-next'
import { localDate, titles } from '../../electron/service-view.mjs'
import { stageNames, activeIncident, category, readingTime, maintenance, interrupted, baseline, interruptionAfter } from '../../electron/service-health.mjs'
import ServiceTimeline from './ServiceTimeline.vue'

const props=defineProps({row:Object, busy:Boolean, batch:String, now:Number})
const emit=defineEmits(['change','quiet','stage'])
const confirming=ref(false)
const prompt=ref(null)
function confirm() {
  confirming.value=true
  nextTick(()=>prompt.value?.scrollIntoView({block:'center'}))
}
const monitor=computed(()=>props.row.watch)
const gap=computed(()=>monitor.value?.health?.gap)
const incident=computed(()=>activeIncident(monitor.value))
const delivery={posted:'已提交系统', muted:'仅记录', unsupported:'系统不支持通知',
  pending:'通知结果未知', failed:'通知提交失败', maintenance:'维护静默', history:'补查时已取得读数'}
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
          <button :disabled="busy" @click="emit('quiet')">{{maintenance(monitor,now)?'管理静默':'维护静默'}}</button>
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
      <p>连续两次明确异常或恢复才确认。长时间没有有效读数时单独提醒。只保存本机记录，系统通知仅显示数量。</p>
      <div class="buttons">
        <button class="primary" :disabled="busy" @click="choose('on')">监控并通知</button>
        <button :disabled="busy" @click="choose('silent')">仅记录</button>
        <button @click="confirming=false">取消</button>
      </div>
    </div>
    <template v-if="monitor">
      <p v-if="monitor.checkedAt">上次尝试 · {{localDate(monitor.checkedAt)}} · {{monitor.status}}
        <span v-if="category(monitor,now)==='late'" class="caution"> · 检查延迟或时间异常</span>
        <span v-else-if="monitor.pendingAt" class="caution"> · {{monitor.since?'恢复':'异常'}}待确认 1/2</span>
      </p>
      <p v-else-if="monitor.enabled">等待首次后台检查</p>
      <p>上次有效读数 · {{readingTime(monitor)?localDate(readingTime(monitor)):'尚无记录'}}
        <span v-if="monitor.enabled && maintenance(monitor,now)" class="selected"> · 静默至 {{localDate(monitor.quietUntil)}}</span>
      </p>
      <p v-if="interrupted(monitor,now) && (!gap || gap.end)" class="caution">
        检查中断 · 自 {{localDate(baseline(monitor)+interruptionAfter)}} 起已超过有效读数间隔
      </p>
      <div v-if="gap" class="notice" :class="{match:batch && batch===gap.batch}">
        <strong v-if="batch && batch===gap.batch" class="selected">本次通知 · {{row.host.name}} · {{row.name}}</strong>
        <span class="caution">{{gap.end?'上次检查中断':'检查中断'}} · {{localDate(gap.from+interruptionAfter)}} 至 {{gap.end?localDate(gap.end):'现在'}}</span>
        <span>{{delivery[gap.delivery]}}</span>
      </div>
      <p v-if="monitor.enabled && monitor.since && monitor.requiresHealth && row.kind==='docker'">健康检查失败后需两次健康检查通过，单独显示运行中不会确认恢复。</p>
      <div v-if="incident" class="stages" role="group" aria-label="本次告警处理状态">
        <span>处理状态</span>
        <button v-for="(label,key) of stageNames" :key="key" :disabled="busy"
          :aria-pressed="key===(incident.stage||'new')" @click="emit('stage',key)">{{label}}</button>
      </div>
      <ServiceTimeline :watch="monitor" :now="now"/>
      <div v-for="e in monitor.events" :key="e.at+'-'+e.kind" class="notice" :class="{match:batch && batch===e.batch}">
        <strong v-if="batch && batch===e.batch" class="selected">本次通知 · {{row.host.name}} · {{row.name}}</strong>
        <span :class="e.kind==='alert'?'alarm':'ok'">{{e.kind==='alert'?'服务异常':'服务恢复'}} · {{e.status}}</span>
        <time>{{localDate(e.at)}}</time>
        <span>{{delivery[e.delivery]}}</span>
        <small v-if="e.stageAt">标为{{stageNames[e.stage]}} · {{localDate(e.stageAt)}}</small>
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
.stages{display:flex;align-items:center;flex-wrap:wrap;margin:10px 0 3px;gap:4px;font-size:12px;color:var(--secondary)}
.stages span{margin-right:6px}
.stages button{padding:3px 8px;font-size:12px;min-height:29px}
.stages button[aria-pressed=true]{color:var(--accent);background:var(--accent-soft);border-color:var(--accent)}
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
