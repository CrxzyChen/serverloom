const incidents = require('./watch-incidents.cjs')
const { pruneActions } = require('./operations.cjs')
const { randomUUID } = require('node:crypto')
const { connectionVersion } = require('./store.cjs')
const { watchIntervals, watchStatus, breakStreaks, recordObservation } = require('./inspection-alerts.mjs')
const { resourceKeys, validateThresholds, updateThresholds } = require('./resource-alerts.mjs')

const emptyState = () => ({ plans: [], events: [], sequence: 0, readThrough: 0, version: 0 })
const active = plan => plan.enabled === true && watchIntervals.includes(plan.intervalMinutes) &&
  Number.isSafeInteger(plan.nextAt) && plan.targets.some(t => !t.invalid)
const eligible = (server, target) => server?.configStatus === 'configured' && connectionVersion(server) === target.connectionVersion
const matches = (plan, ref) => !!plan && plan.id === ref?.id && plan.revision === ref.revision
function findPlan(state, ref) {
  const plan = state.plans.find(p => matches(p, ref))
  if (!plan) throw new Error('巡检计划已变更，请重新打开后再操作')
  return plan
}

function savePlan(state, servers, value, now) {
  const old = value?.id ? findPlan(state, value) : null
  const name = typeof value?.name === 'string' ? value.name.trim() : ''
  if (!name || name.length > 48 || /[\x00-\x1f]/.test(name)) throw new Error('请输入 1–48 字的计划名称')
  if (state.plans.some(p => p !== old && p.name === name)) throw new Error('此计划名称已使用')
  if (!watchIntervals.includes(value.intervalMinutes) || typeof value.desktop !== 'boolean') throw new Error('巡检间隔或通知选项无效')
  const thresholds = validateThresholds(value.thresholds === undefined ? old?.thresholds : value.thresholds)
  const rulesChanged = resourceKeys.filter(key => thresholds[key]?.high !== old?.thresholds?.[key]?.high ||
    thresholds[key]?.clear !== old?.thresholds?.[key]?.clear)
  if (!Array.isArray(value.targets) || !value.targets.length || value.targets.length > servers.length) throw new Error('请选择要巡检的服务器')
  const inventory = new Map(servers.map(server => [server.id, server]))
  const existing = new Map(old?.targets.map(t => [t.id, t]))
  const used = new Set(state.plans.filter(p => p !== old).flatMap(p => p.targets.map(t => t.id)))
  const targets = value.targets.map(t => {
    if (!eligible(inventory.get(t?.id), t)) throw new Error('连接已变更或未配置，请重新核对巡检目标')
    if (used.has(t.id)) throw new Error('同一服务器只能加入一个巡检计划')
    used.add(t.id)
    const previous = existing.get(t.id)
    if (previous && !previous.invalid && previous.connectionVersion === t.connectionVersion) return previous
    return { id: t.id, connectionVersion: t.connectionVersion, rules: {} }
  })
  const changed = rulesChanged.length || old?.intervalMinutes !== value.intervalMinutes ||
    targets.length !== existing.size || targets.some(t => t !== existing.get(t.id))
  if (rulesChanged.length) for (const t of targets) updateThresholds(t, rulesChanged, thresholds)
  const plan = {
    id: old?.id || randomUUID(), revision: randomUUID(), name, intervalMinutes: value.intervalMinutes,
    desktop: value.desktop, enabled: old?.enabled ?? true, targets, thresholds, lastAt: old?.lastAt,
    nextAt: changed ? now : old.nextAt
  }
  if (changed) Object.assign(plan, { scheduledSince: now, lastScheduledAt: 0, lastManualAt: 0, lastAt: undefined, scheduledFailures: 0 })
  if (old?.intervalMinutes !== plan.intervalMinutes) targets.forEach(breakStreaks)
  if (old) {
    // Do not extend an all-host maintenance window silently to a new inventory.
    if(targets.some(t=>t!==existing.get(t.id)))old.silences=(old.silences||[]).filter(w=>w.serverId&&targets.some(t=>t.id===w.serverId&&t===existing.get(t.id)))
    Object.assign(old,plan)
    incidents.pruneSilences(old,now)
  }
  else state.plans.push(plan)
  return plan.id
}

function statistics(state) {
  const targets = state.plans.flatMap(p => p.targets)
  return {
    enabled: state.plans.filter(active).length,
    invalid: targets.filter(t => t.invalid).length,
    open: targets.filter(t => !t.invalid).reduce((n, t) => n + Object.values(t.rules).filter(r => r.since).length, 0),
    unread: state.events.filter(event => event.seq > state.readThrough).length
  }
}

// Round-robin the plans that became due together. A slow group should not
// consume every worker before a smaller group's first probe even starts.
function dispatchQueue(plans) {
  const queue = []
  let groups = plans.map(plan => ({ plan, targets: plan.targets.filter(t => !t.invalid) }))
  for (let i = 0; groups.length; i++) {
    for (const { plan, targets } of groups) queue.push({ plan, target: targets[i] })
    groups = groups.filter(group => group.targets.length > i + 1)
  }
  return queue
}

// Scheduling is owned by the desktop main process. No renderer timer, Codex
// session, queued prompt, or connection other than the fixed status probe.
class InspectionWatch {
  constructor(store, inspections, {
    clock = () => Math.floor(Date.now() / 1000), changed = () => {}, notify = () => {},
    online = () => true, automatic = true, supported = true
  } = {}) {
    Object.assign(this, { store, inspections, clock, changed, notify, online, automatic, supported })
    this.state = emptyState()
    this.holds = new Set()
    this.serial = 0
    this.paused = false
    this.offline = false
    this.running = null
  }
  async init() {
    const data = await this.store.read()
    this.committed(data)
    // A restart is a gap in observation. Keep open incidents and sample
    // watermarks, but never confirm a transition with one pre-exit result.
    if (this.state.plans.length) await this.edit(state => {
      for (const plan of state.plans) {
        plan.targets.forEach(breakStreaks)
        if (!plan.scheduledSince) plan.scheduledSince = this.clock()
      }
    })
    if (this.state.plans.some(p => p.lastAt > this.clock() + 5)) this.recheck = true
    this.ready = true
    this.arm()
  }

  // These two hooks are invoked by the Store for all serialized writers, including
  // migration and Agent edits. A changed connection stays disabled even on revert.
  prepare(data) {
    const state = data.inspectionWatch
    if (!state?.plans.length) { pruneActions(data); return }
    const inventory = new Map(data.servers.map(s => [s.id, s]))
    const pauseChanged = !!data.scheduler?.paused !== this.paused
    for (const plan of state.plans) {
      let invalidate = false
      for (const target of plan.targets) {
        if (!target.invalid && !eligible(inventory.get(target.id), target)) {
          target.invalid = true
          invalidate = true
        }
        if (pauseChanged) breakStreaks(target)
      }
      if (pauseChanged && !data.scheduler?.paused) plan.nextAt = this.clock()
      if (invalidate) { incidents.pruneSilences(plan,this.clock()); plan.revision = randomUUID(); state.version++ }
    }
    pruneActions(data)
  }
  committed(data) {
    const state = data.inspectionWatch || emptyState()
    const paused = !!data.scheduler?.paused
    if (state.version === this.state.version && paused === this.paused) return
    this.state = state
    this.paused = paused
    if (!state.plans.some(active)) { this.offline = false; this.error = '' }
    if (paused || this.running?.plans.some(ref => !state.plans.some(p => matches(p, ref)))) this.interrupt()
    this.publish()
    this.arm()
  }
  snapshot() {
    return {
      ...this.state,
      ...(this.state.actions ? {actions:this.state.actions.map(({sealed, ...row})=>row)} : {}),
      observedAt:this.clock(), serial: this.serial, stats: statistics(this.state), paused: this.paused, offline: this.offline,
      running: this.running?.plans.map(p => p.id) || [], held: this.holds.size > 0,
      progress: { ...this.running?.progress },
      supported: this.supported, notificationFailed: !!this.notificationFailed, error: this.error || ''
    }
  }
  publish() {
    this.serial++
    this.changed(this.snapshot())
  }
  edit(fn) {
    return this.store.update(data => {
      const state = data.inspectionWatch ||= emptyState()
      const result = fn(state, data.servers)
      state.version++
      return result
    })
  }
  save(value) {
    return this.edit((state, servers) => savePlan(state, servers, value, this.clock()))
  }
  enable(ref) {
    if (typeof ref?.enabled !== 'boolean') throw new Error('巡检计划状态无效')
    return this.edit(state => {
      const plan = findPlan(state, ref)
      plan.enabled = ref.enabled
      plan.revision = randomUUID()
      plan.targets.forEach(breakStreaks)
      if (plan.enabled) {
        plan.nextAt = plan.scheduledSince = this.clock()
        plan.lastScheduledAt = plan.scheduledFailures = 0
      }
    })
  }
  remove(ref) {
    return this.edit(state => {
      const plan = findPlan(state, ref)
      state.plans = state.plans.filter(p => p !== plan)
    })
  }
  acknowledge(value) {
    return this.edit(state=>{
      if(Number.isSafeInteger(value))return incidents.acknowledge(state,value,this.clock())
      const plan=findPlan(state,value)
      const target=plan.targets.find(t=>t.id===value.serverId && !t.invalid)
      const rule=target && Object.hasOwn(target.rules,value.rule) && target.rules[value.rule]
      if(!rule?.since || rule.since!==value.since || rule.openSeq!==value.openSeq)
        throw new Error('异常状态已变化，请重新核对')
      const event=state.events.find(e=>e.kind==='alert' && e.planId===plan.id && e.serverId===target.id &&
        e.connectionVersion===target.connectionVersion && e.rule===value.rule && e.since===rule.since &&
        (!rule.openSeq||rule.openSeq===e.seq))
      if(event)return incidents.acknowledge(state,event.seq,this.clock())
      // An unresolved incident can outlive all 200 retained event rows.
      rule.acknowledgedAt ||= this.clock()
    })
  }
  silence(value) {
    return this.edit(state=>incidents.setSilence(findPlan(state,value),value,this.clock()))
  }
  markRead(seq) {
    return this.edit(state => {
      if (!Number.isSafeInteger(seq) || seq < 0 || seq > state.sequence) throw new Error('告警记录编号无效')
      state.readThrough = Math.max(state.readThrough, seq)
    })
  }
  // A batch ID stays unique even after restoring an old ledger with reused
  // sequence numbers. Never resend a notice when its receipt is uncertain.
  async recordDelivery(batch, status) {
    if (!this.state.events.some(e => e.batch === batch && e.delivery !== 'failed')) return
    try {
      await this.edit(state => {
        for (const event of state.events) {
          if (event.batch !== batch || event.delivery === 'failed') continue
          event.delivery = status
          event.deliveryAt = this.clock()
        }
      })
    } catch {
      this.error = '通知状态未能保存，请在告警记录中核对。'
      this.publish()
    }
  }
  interrupt() {
    this.running?.controller.abort()
  }
  suspend(reason) {
    this.holds.add(reason)
    this.interrupt()
    clearTimeout(this.timer)
    this.publish()
  }
  resume(reason) {
    this.holds.delete(reason)
    this.interrupt()
    this.recheck = true
    this.publish()
    this.arm()
  }
  shutdown() {
    this.ready = false
    clearTimeout(this.timer)
    this.interrupt()
  }
  arm(retry = 0) {
    clearTimeout(this.timer)
    if (!this.automatic || !this.ready || this.paused || this.holds.size || this.running) return
    const plans = this.state.plans.filter(active)
    if (!plans.length) return
    const now = this.clock()
    const due = Math.min(...plans.map(p => p.nextAt))
    const delay = retry || (this.offline ? 15 : this.recheck ? 0 : Math.min(15, Math.max(0, due - now)))
    this.timer = setTimeout(() => {
      // Recover from a moved local clock or a timer suspended without a power event.
      if (Math.abs(this.clock() - (now + delay)) > 30) this.recheck = true
      void this.tick().catch(() => {
        this.error = '未能保存巡检结果，稍后自动重试'
        this.publish()
        this.arm(30)
      })
    }, delay * 1000)
    this.timer.unref?.()
  }
  async tick(ref) {
    const defer = message => {
      if (ref) throw new Error(message)
      this.arm(3)
    }
    if (!this.ready || this.holds.size || this.paused || this.inspections.blocked()) return defer('调度已暂停，请稍后再试')
    if (this.running || this.inspections.current) return defer('已有巡检进行中，请完成后再试')
    const now = this.clock()
    const selected = ref && findPlan(this.state, ref)
    if (selected && !active(selected)) throw new Error('请启用巡检计划并确认连接')
    const plans = this.state.plans.filter(p => active(p) && (this.recheck || (selected ? p === selected : p.nextAt <= now)))
    if (!plans.length) return this.arm()
    if (!this.online()) {
      this.recheck = true
      if (!this.offline) { this.offline = true; this.publish() }
      this.arm()
      if (ref) throw new Error('本机网络未连接，联网后会重新检查')
      return
    }
    this.offline = false
    const job = this.running = {
      plans, controller: new AbortController(), fresh: !!this.recheck, startedAt: now,
      progress: Object.fromEntries(plans.map(plan => [plan.id, 0]))
    }
    const { signal } = job.controller
    const valid = () => !signal.aborted && !this.inspections.blocked() && !this.inspections.current
    this.publish()
    let retry = 0
    try {
      const queue = await this.collect(job, valid)
      if (!valid() || queue.some(item => !item.row)) return
      if (!this.online()) { this.offline = this.recheck = true; return }
      // Concurrent probes complete out of order. Sequence numbers and the
      // bounded feed follow observation time, never the order of dispatch.
      queue.sort((a, b) => a.row.checkedAt - b.row.checkedAt)
      const batch = randomUUID()
      const alerts = await this.store.update(data => {
        const state = data.inspectionWatch
        if (!valid() || data.scheduler?.paused || !state) return
        const current = new Map(state.plans.map(p => [p.id, p]))
        if (plans.some(p => !matches(current.get(p.id), p))) return
        // Never commit to the detached snapshot: settings, other plans, or read
        // markers may have changed while these SSH calls were in flight.
        const targets = new Map(state.plans.flatMap(p => p.targets.map(t => [t.id, t])))
        const inventory = new Map(data.servers.map(s => [s.id, s]))
        const finished = this.clock()
        const events = [], desktop = [], failures = new Map()
        for (const { plan, target, row } of queue) {
          const pinned = targets.get(target.id)
          if (!pinned || pinned.invalid || !eligible(inventory.get(target.id), pinned)) continue
          const timing = { fresh: job.fresh, startedAt: job.startedAt, dueAt: plan.nextAt }
          const changes=recordObservation(pinned,row,plan.intervalMinutes,timing)
          const latest=current.get(plan.id)
          if (['failed', 'timeout', 'capacity', 'clock', 'unknown', 'incompatible', 'absent', 'empty', 'unconfigured'].includes(row.state))
            failures.set(plan.id, (failures.get(plan.id) || 0) + 1)
          incidents.sampleHistory(pinned,row,state.events,plan.id)
          for (const change of changes) {
            const event = { ...change, seq: ++state.sequence, planId: plan.id, serverId: target.id, connectionVersion: target.connectionVersion }
            incidents.enrich(state,event,latest,pinned,row,inventory.get(target.id),finished)
            events.push(event)
            event.origin = selected === plan ? 'manual' : 'scheduled'
            event.delivery = event.silenced ? 'muted' : !latest.desktop ? 'local' : !this.supported ? 'unsupported' : 'pending'
            if (event.delivery === 'pending') {
              event.batch = batch
              desktop.push({ kind: change.kind, rule: change.rule })
            }
          }
        }
        for (const plan of plans) {
          const saved = current.get(plan.id)
          incidents.pruneSilences(saved,finished)
          saved.lastAt = finished
          if (selected === plan) saved.lastManualAt = finished
          else {
            saved.lastScheduledAt = finished
            saved.scheduledFailures = failures.get(plan.id) || 0
          }
          if (job.fresh || !ref || saved.nextAt <= finished) saved.nextAt = finished + 60 * saved.intervalMinutes
        }
        state.events = events.reverse().concat(state.events).slice(0, 200)
        state.version++
        return desktop
      })
      if (!valid() || !alerts) return
      this.error = ''
      this.recheck = false
      // Persist first. Restarting the desktop must not replay notifications.
      if (alerts.length && this.supported) {
        this.notificationFailed = false
        this.latestBatch = batch
        let failure
        const failed = () => {
          if (failure) return
          if (this.latestBatch === batch) { this.notificationFailed = true; this.publish() }
          failure = this.recordDelivery(batch, 'failed')
        }
        try { this.notify(alerts, failed, { batch, count: alerts.length }) } catch { failed() }
        await (failure || this.recordDelivery(batch, 'posted'))
      }
    } catch (error) {
      retry = 30
      this.error = '未能保存巡检结果，稍后自动重试'
      throw new Error(this.error, { cause: error })
    } finally {
      job.controller.abort()
      this.running = null
      this.publish()
      this.arm(retry)
    }
  }
  async collect(job, valid) {
    const queue = dispatchQueue(job.plans)
    const { signal } = job.controller
    const { workbench } = this.inspections.collector
    let index = 0, reported = job.startedAt
    const worker = async () => {
      while (valid() && index < queue.length) {
        const item = queue[index++]
        const { id, connectionVersion: version } = item.target
        const start = this.clock()
        const row = !workbench.available ? { state: 'capacity' }
          : await this.inspections.check({ id, version, configured: true }, signal, status => watchStatus(status, this.clock(), item.plan.thresholds))
        if (!valid()) return
        const now = this.clock()
        this.offline = !this.online()
        if (this.offline || now < start - 5 || now - start > this.inspections.timeout / 1000 + 10) {
          this.recheck = true
          job.controller.abort()
          return
        }
        item.row = { ...row, checkedAt: row.checkedAt ?? now }
        job.progress[item.plan.id]++
        if (now - reported >= 2) { reported = now; this.publish() }
      }
    }
    const count = Math.min(3, Math.max(1, workbench.available), queue.length)
    await Promise.all(Array.from({ length: count }, worker))
    return queue
  }
}

module.exports = { InspectionWatch }
