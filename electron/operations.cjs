const { randomUUID } = require('node:crypto')
const { forRenderer, targetsCurrent } = require('./store.cjs')
const { activeEvents, assessReview, incidentKey, workflow, stages } = require('./operations.mjs')
const { watchStatus } = require('./inspection-alerts.mjs')

const gone = () => new Error('告警、计划或连接已变化，请重新核对')
const requestId = value => typeof value === 'string' && /^[a-zA-Z0-9_-]{1,80}$/.test(value)

function activeIndex(state, servers) {
  const inventory = new Map(servers.map(s => [s.id, forRenderer(s)]))
  const events = new Map(state.events.map(e => [e.seq,e]))
  const index = new Map()
  for (const plan of state.plans) for (const target of plan.targets) {
    const server = inventory.get(target.id)
    for (const event of activeEvents(plan,target,server,events)) {
      const key = incidentKey(event)
      if (key) index.set(key,{ event, plan, target, server })
    }
  }
  return index
}

function current(data, input, writable = true) {
  const state = data.inspectionWatch
  const key = input?.key
  if (!state || typeof key !== 'string' || !key || key.length > 2048) throw gone()
  const active = activeIndex(state, data.servers).get(key)
  if (!active && writable) throw gone()
  const event = active?.event || state.events.find(e => incidentKey(e) === key)
  if (!event) throw gone()
  const meta = workflow(state,key)
  if (writable && (input.revision !== active.plan.revision || input.head !== meta.head))
    throw new Error('计划或处理记录已变化，请重新打开告警')
  return { ...active, event, key, state, ...meta }
}

// Keep annotations while their incident or either end of its history is visible.
// The newest manual decision survives repeated checks, even after log rotation.
function pruneActions(data) {
  const state = data.inspectionWatch
  if (!state?.actions?.length) return
  const keep = new Set(state.events.map(incidentKey).filter(Boolean))
  for (const key of activeIndex(state, data.servers).keys()) keep.add(key)
  const next = state.actions.filter(row => keep.has(row.key))
  if (next.length !== state.actions.length) {
    state.actions = next
    state.version++
  }
}
function append(state, row) {
  const items = state.actions ||= []
  const before = items.filter(item => item.key === row.key)
  if (before.length >= 12) {
    const decision = !row.stage && before.findLast(item => item.stage)
    items.splice(items.indexOf(before.find(item => item !== decision)),1)
  }
  items.push(row)
  state.version++
}

function boundHistory(rows, event, until) {
  const start = event.since - 1800
  const end = Math.min(until, (event.recoveredAt || (event.kind === 'recovery' ? event.at : until)) + 1800)
  // File and terminal receipts carry a closed category. Their original
  // details (paths, names, connection strings) must stay out of the timeline.
  const label = row => row.kind === 'tool' && typeof row.title === 'string' ? row.title.slice(0,80) :
    row.kind === 'connection' && row.activity === 'terminal' ? '已连接 SSH 终端' :
    row.kind === 'connection' && row.activity === 'files' ? '已打开文件管理器' :
    row.kind === 'command' && row.activity === 'file' ? '已完成文件操作' : ''
  return (rows || []).filter(row => label(row) &&
    Array.isArray(row.targets) && row.targets.some(p => p.id === event.serverId &&
      p.version === event.connectionVersion && p.authorizationId === (event.authorizationId || '')))
    .map(row => ({ at: Math.floor(Date.parse(row.at)/1000), label: label(row) }))
    .filter(row => row.at >= start && row.at <= end).slice(0,10)
}

class Operations {
  constructor(store, inspections, watch, storage, clock = () => Math.floor(Date.now()/1000)) {
    Object.assign(this, { store, inspections, watch, storage, clock })
  }

  async timeline(key) {
    const data = await this.store.read()
    const { event, state, plan, target, head, stage } = current(data,{ key },false)
    const actions = (state.actions || []).filter(row => row.key === key).map(row => {
      const { sealed, ...typed } = row
      if (sealed) {
        try {
          const note = JSON.parse(this.storage.decryptString(Buffer.from(sealed,'base64')))
          if (note.key !== key || note.id !== row.id || note.stage !== row.stage || typeof note.text !== 'string') throw gone()
          typed.text = note.text
        } catch { typed.unreadable = true }
      }
      return typed
    })
    return {
      key, head, stage, active: !!plan, revision: plan?.revision, actions,
      progress: target?.rules[event.rule]?.count, thresholds: plan?.thresholds?.[event.rule],
      history: boundHistory(data.history,event,this.clock())
    }
  }

  save(input) {
    return this.store.update(data => {
      const { state, key, stage } = current(data,input)
      if (typeof input.stage !== 'string' || !Object.hasOwn(stages,input.stage) ||
          typeof input.text !== 'string' || input.text.length > 360 ||
          /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f\u202a-\u202e\u2066-\u2069]/u.test(input.text))
        throw new Error('请选择处理状态，备注最多 360 字')
      const text = input.text.trim()
      if (!text && input.stage === stage) throw new Error('请更改状态或添加备注')
      const seen = state.actions?.findLast(a => a.key === key)?.seen
      const at = this.clock()
      // A sample already available before a recorded intervention cannot
      // establish its outcome. Use the next distinct collector timestamp.
      const row = { key, id: randomUUID(), at, stage: input.stage, seen:Math.max(seen || 0,at) }
      if (text) {
        if (!this.storage.isEncryptionAvailable()) throw new Error('本机加密不可用，备注未保存')
        row.sealed = this.storage.encryptString(JSON.stringify({ key, id: row.id, stage: row.stage, text })).toString('base64')
      }
      append(state,row)
    })
  }

  async recheck(input) {
    if (!requestId(input?.requestId)) throw new Error('复查编号无效')
    if (this.inspections.current) throw new Error('已有手动巡检进行中，请稍后再试')
    if (!this.watch.online() || this.watch.holds.size || this.inspections.blocked()) throw new Error('当前暂停连接，请稍后再试')
    const job = { requestId:input.requestId, review:{}, controller:new AbortController() }
    this.inspections.current = job
    const { signal } = job.controller
    const valid = () => {
      if (signal.aborted || this.inspections.current !== job || !this.watch.online() ||
          this.watch.holds.size || this.inspections.blocked()) throw new Error(job.reason || '复查已中止，未记录结果')
    }
    try {
      // Read after claiming the foreground slot. Any subsequent inventory
      // change cancels this request, including a change followed by a revert.
      const prior = await this.store.read()
      valid()
      const { event, plan, server, key } = current(prior,input)
      const review = job.review = { id:server.id, version:server.connectionVersion, authorizationId:server.authorizationId || '' }
      if (server.configStatus !== 'configured' || !targetsCurrent(prior,[review])) throw gone()
      this.watch.interrupt()
      const startedAt = this.clock()
      const row = !this.inspections.collector.workbench.available ? { state:'capacity' } :
        await this.inspections.check({ ...review, configured:true },signal,
          status => watchStatus(status,this.clock(),plan.thresholds))
      valid()
      return await this.store.update(next => {
        valid()
        const { state, target } = current(next,input)
        const at = this.clock()
        if (at < startedAt - 5 || at - startedAt > this.inspections.timeout / 1000 + 10) throw gone()
        const last = state.actions?.findLast(a => a.key === key)
        const seen = Math.max(last?.seen || 0, target.last?.state === 'ok' ? target.last.lastSample || 0 : 0)
        const result = assessReview(row, event.rule, target.rules[event.rule], seen)
        const record = { key, id:randomUUID(), at, ...result, seen: Math.max(seen, result.stamp || 0) }
        append(state,record)
        return record
      })
    } finally {
      if (this.inspections.current === job) this.inspections.current = null
      job.controller.abort()
    }
  }
}
module.exports = { Operations, pruneActions, boundHistory }
