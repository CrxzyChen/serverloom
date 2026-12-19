const { randomUUID } = require('node:crypto')
const { describe, failures } = require('./service-view.mjs')
const { hostKey, lookup, current } = require('./service-follows.cjs')
const { probeServices } = require('./service-status.cjs')
const { period: interval, interruptionAfter, quietMinutes, stageNames, disposition, lifecycle,
  recordHealth, activeIncident, healthCounts, interrupted } = require('./service-health.mjs')

const stale = () => new Error('连接或监控设置已变化，请重新打开关注服务')
const enabled = row => row.watch?.enabled === true
const dueNow = (row, now) => enabled(row) && (row.watch.due <= now || row.watch.due > now + interval + 5)
// While offline, the 30-second connectivity retry is not a monitoring
// attempt. Record only a due observation or the first overdue gap.
const offlineDue = (w,now) => w?.enabled && (w.due<=now || w.due>now+interval+5) &&
  (w.health?.state!=='e' || now-w.checkedAt>=interval || now<w.checkedAt-5 ||
   interrupted(w,now) && w.health?.gap?.end!==0)
const signature = rows => JSON.stringify(rows.filter(enabled).map(r => [r.uid, r.watch.revision]))

// Keep the scheduled evidence separate from interactive reads. Never infer
// recovery from a new container under the old name or from incomplete output.
function evidence(row, source) {
  const unknown = status => ({status, verdict:'unknown'})
  if (!source) return unknown('连接中断')
  if (source.state==='offline') return unknown('本机离线')
  if (source.partial) return unknown('列表不完整')
  if (source.state !== 'ok') return unknown(failures[source.state] || '查询失败')
  if (source.skew) return unknown('主机时间偏差')
  const item = source.items.find(x => x.id === row.id)
  if (!item) return unknown(row.kind === 'docker' && source.items.some(x => x.name === row.name)
    ? '同名容器已更换' : '未再列出')
  const [tone, status] = describe(row.kind, item)
  if (tone === 'bad') return {status, verdict:'bad', unhealthy:item.health === 'unhealthy'}
  if (tone !== 'ok') return unknown(status)
  if (row.kind === 'docker') {
    if (item.health !== 'healthy' && row.watch.requiresHealth) return unknown('缺少健康检查结果')
  } else if (!['running','exited'].includes(item.sub) || (item.result && item.result !== 'success')) {
    return unknown('运行结果待核对')
  }
  return {status, verdict:'good'}
}

function advance(row, source, at, batch, supported = true) {
  const old = row.watch
  const w = decide(row, source, at, batch, supported)
  if (old===w) return w
  const rollback = at<old.checkedAt || at<old.since
  const seen = source?.state==='ok' && !source.partial && !source.skew &&
    source.items.some(item=>item.id===row.id)
  const state = rollback?'u':w.verdict==='good'?'g':w.verdict==='bad'?'b':seen?'w':
    !source || ['timeout','offline'].includes(source.state)?'e':'u'
  return {...w,health:recordHealth(old,state,at,batch,supported)}
}

function decide(row, source, at, batch, supported) {
  const w = row.watch
  if (!enabled(row) || !Number.isSafeInteger(at) || at <= 0) return w
  if (at === w.checkedAt) return w
  const {status, verdict, unhealthy} = evidence(row, source)
  const next = {...w, checkedAt:at, due:at + interval, status, verdict, pendingAt:0}
  if (at < w.checkedAt || at < w.since) {
    return {...next, status:'本机时间待核对', verdict:'unknown', requiresHealth:!!w.since && w.requiresHealth}
  }
  const open = !!w.since
  const prior = w.pendingAt && at - w.pendingAt <= interruptionAfter ? w.pendingAt : 0
  next.requiresHealth = !!unhealthy || (w.requiresHealth && (open || !!prior && verdict === 'bad'))
  if (verdict === 'unknown' || open === (verdict === 'bad')) return next
  // A quick retry is not an independent confirmation. Use elapsed time
  // between observations, not the transition timestamp supplied by systemd.
  if (!prior || at - prior < 60) return {...next, pendingAt:prior || at}
  const delivery = disposition(w,at,supported)
  const event = {
    kind:open ? 'recovery' : 'alert', at, since:w.since || at, firstAt:prior, status,
    delivery, batch:delivery === 'pending' ? batch : ''
  }
  next.since = open ? 0 : at
  if (open) next.requiresHealth = false
  next.events = [event, ...w.events].slice(0,12)
  return next
}

function configure(w, mode, at) {
  if (!['on','silent','pause'].includes(mode) || (mode === 'pause' && !w?.enabled)) throw stale()
  const active = mode !== 'pause'
  const notify = active ? mode === 'on' : w.notify
  if (w?.enabled === active && w.notify === notify) return w
  return {
    checkedAt:0, since:0, events:[],
    ...w, enabled:active, notify, revision:randomUUID(),
    health:active && w?.enabled ? w.health : lifecycle(w,active,at),
    startedAt:active && !w?.enabled ? at : w.startedAt,
    due:active && !w?.enabled ? at + (w?.checkedAt === at ? 1 : 0) : w.due,
    pendingAt:active && w?.enabled ? w.pendingAt : 0,
    requiresHealth:!!(w?.requiresHealth && (w.since || active && w.enabled))
  }
}

function manage(w, action, value, at, since) {
  if (action==='stage') {
    const event=activeIncident(w)
    if (!event || event.at!==since || at<event.at || !Object.hasOwn(stageNames,value) || typeof value!=='string') throw stale()
    return {...w,revision:randomUUID(),events:w.events.map(e=>e===event?{...e,stage:value,stageAt:at}:e)}
  }
  if (action==='maintenance') {
    if (!w?.enabled || ![0,...quietMinutes].includes(value)) throw stale()
    return {...w,revision:randomUUID(),quietFrom:value?at:0,quietUntil:value?at+value*60:0}
  }
  if (action==='notify' || action==='mute') {
    if (!w?.enabled) throw stale()
    return configure(w,action==='notify'?'on':'silent',at)
  }
  if (action==='enable' || action==='record') {
    if (w?.enabled) throw stale()
    return configure(w,action==='enable'?'on':'silent',at)
  }
  if (action==='pause') return configure(w,'pause',at)
  throw stale()
}

class ServiceWatch {
  constructor(follows, collector, {
    clock = () => Math.floor(Date.now()/1000), online = () => true, blocked = () => false,
    automatic = true, supported = true, changed = () => {}, notify = () => {},
    probe = probeServices, timeout = 24000
  } = {}) {
    Object.assign(this,{follows, store:follows.store, collector, clock, online, blocked,
      automatic, supported, changed, notify, probe, timeout})
    this.groups = new Map()
    this.holds = new Set()
    this.running = new Map()
    this.serial = 0
    this.ready = false
  }
  async init() {
    this.ready = true
    this.committed(await this.store.read(), true)
  }
  snapshot() {
    let count = 0, open = 0, paused = 0
    for (const group of this.groups.values()) {
      count += group.count
      open += group.open
      paused += group.paused
    }
    return {serial:this.serial, count, open, paused, health:this.summary(), running:this.running.size,
      held:!!(this.paused || this.holds.size), offline:!!this.offline, supported:this.supported,
      error:this.invalid ? '部分关注记录无法解密，相关监控已停止' : this.error || ''}
  }
  summary() {
    return healthCounts([...this.groups.values()].flatMap(g=>g.watches || []),this.clock())
  }
  publish() {
    this.serial++
    const snap=this.snapshot()
    this.lastSummary=JSON.stringify(snap.health)
    this.changed(snap)
  }
  prepare(data) {
    const paused=!!data.scheduler?.paused
    if (!this.ready || this.paused===undefined || paused===this.paused) return
    const at=this.clock()
    for (const group of [...(data.serviceFollows || [])]) {
      if (!current(data,group.target)) continue
      let rows
      try { rows = this.follows.decode(group) } catch { continue }
      if (!rows.some(enabled)) continue
      for (const r of rows) if (enabled(r)) {
        r.watch.health=lifecycle(r.watch,!paused,at)
        if(!paused) r.watch.startedAt=at
        r.watch.pendingAt = 0
        if (!r.watch.since) r.watch.requiresHealth = false
      }
      this.follows.save(data,group.target,rows)
    }
  }
  committed(data, force = false) {
    const paused = !!data.scheduler?.paused
    const groups = new Map()
    let dirty = force || paused !== this.paused
    for (const g of data.serviceFollows || []) {
      if (!current(data, g.target)) continue
      const key = hostKey(g.target)
      const last = this.groups.get(key)
      if (!force && last && !last.invalid && last.sealed === g.sealed && last.restored === g.restored && last.total === g.count) {
        groups.set(key, last)
        continue
      }
      dirty = true
      try {
        const rows = this.follows.decode(g)
        const active = rows.filter(enabled)
        const watches = rows.filter(r=>r.watch).map(({watch:w})=>({
          enabled:w.enabled,due:w.due,startedAt:w.startedAt,checkedAt:w.checkedAt,pendingAt:w.pendingAt,
          since:w.since,verdict:w.verdict,quietFrom:w.quietFrom,quietUntil:w.quietUntil,
          health:w.health&&{state:w.health.state,validAt:w.health.validAt,gap:w.health.gap&&{end:w.health.gap.end}}
        }))
        const due = Math.min(...active.map(({watch:w}) => w.due))
        groups.set(key, {key, target:g.target, sealed:g.sealed, restored:g.restored, total:g.count, signature:signature(rows),
          due, watches, count:active.length, open:rows.filter(r => r.watch?.since).length,
          paused:rows.filter(r => r.watch && !enabled(r)).length})
      } catch {
        groups.set(key, {key, count:0, open:0, paused:0, invalid:true})
      }
    }
    if (!dirty && groups.size === this.groups.size) return
    this.groups = groups
    this.paused = paused
    this.invalid = [...groups.values()].some(g => g.invalid)
    if (![...groups.values()].some(g => g.count)) this.offline = false
    for (const [key, job] of this.running) {
      if (paused || groups.get(key)?.signature !== job.signature) job.abort.abort()
    }
    this.publish()
    this.arm()
  }
  async change(value) {
    const {id, connectionVersion:version, authorizationId, uid, revision, mode} = value || {}
    const target = {id, version, authorizationId}
    await this.store.update(data => {
      if (!this.ready || this.blocked() || this.holds.size || !current(data,target)) throw stale()
      const rows = this.follows.decode(lookup(data, target))
      const row = rows.find(r => r.uid === uid)
      if (!row || (row.watch?.revision || '') !== revision) throw stale()
      row.watch = configure(row.watch, mode, this.clock())
      this.follows.save(data,target,rows)
    })
    return this.follows.list()
  }
  async manage({items,action,value}={}) {
    if (!Array.isArray(items) || !items.length || items.length>256 ||
        new Set(items.map(r=>r?.uid)).size!==items.length ||
        (action==='stage' && items.length!==1)) throw stale()
    // Re-check every pinned selection inside a single store update. A changed
    // connection or stale confirmation rejects the entire operation.
    await this.store.update(data=>{
      if (!this.ready || this.blocked() || this.holds.size) throw stale()
      const groups=new Map(), at=this.clock()
      for(const item of items) {
        const {id,connectionVersion:version,authorizationId,uid,revision,since}=item || {}
        const target={id,version,authorizationId}
        if (!current(data,target)) throw stale()
        const key=hostKey(target)
        if (!groups.has(key)) groups.set(key,{target,rows:this.follows.decode(lookup(data,target))})
        const row=groups.get(key).rows.find(r=>r.uid===uid)
        if (!row || (row.watch?.revision || '')!==revision) throw stale()
        row.watch=manage(row.watch,action,value,at,since)
      }
      for (const {target,rows} of groups.values()) this.follows.save(data,target,rows)
    })
    return this.follows.list()
  }
  suspend(reason) {
    this.holds.add(reason)
    clearTimeout(this.timer)
    for (const job of this.running.values()) job.abort.abort()
    this.publish()
  }
  resume(reason) {
    this.holds.delete(reason)
    this.publish()
    this.arm()
  }
  shutdown() {
    this.ready = false
    this.suspend('quit')
  }
  arm(retry = 0) {
    clearTimeout(this.timer)
    if (!this.automatic || !this.ready || this.busy || this.holds.size || this.paused) return
    const list = [...this.groups.values()].filter(g => g.count)
    if (!list.length) return
    const now = this.clock()
    const delay = retry || Math.min(30, ...list.map(g => this.delay(g,now)))
    this.timer = setTimeout(() => void this.tick(), delay * 1000)
    this.timer.unref?.()
  }
  delay(group, now) {
    return group.due > now + interval + 5 ? 0 : Math.max(0, group.due - now)
  }
  async tick() {
    if (!this.ready || this.busy || this.holds.size || this.paused) return
    if (JSON.stringify(this.summary())!==this.lastSummary) this.publish()
    if (this.blocked()) return this.arm(10)
    const due = [...this.groups.values()].filter(g => g.count && !this.delay(g,this.clock()))
      .sort((a,b) => a.due - b.due)
    if (!due.length) return this.arm()
    if (!this.online()) {
      if (!this.offline) { this.offline = true; this.publish() }
      this.busy=true
      try {
        for(const g of due) if(g.watches.some(w=>offlineDue(w,this.clock()))) await this.recordOffline(g)
      } catch { this.error='监控结果未能保存，请核对本机存储'; this.publish() }
      finally { this.busy=false }
      return this.arm(30)
    }
    this.offline = false
    this.busy = true
    let failed = false
    try {
      const worker = async () => {
        while (due.length && this.ready && !this.paused && !this.holds.size && !this.blocked()) {
          if (!this.online()) { this.offline = true; break }
          if (this.collector.workbench.available === 0) break
          const group = due.shift()
          try { await this.inspect(group) } catch { failed = true }
        }
      }
      await Promise.all(Array.from({length:Math.min(2,due.length)},worker))
      this.error = failed ? '监控结果未能保存，请核对本机存储' : ''
    } finally {
      this.busy = false
      this.publish()
      this.arm(failed || this.offline ? 30 : due.length ? 10 : 0)
    }
  }
  async inspect(group) {
    const {key, target} = group
    const job = {signature:group.signature, abort:new AbortController()}
    const {signal} = job.abort
    const valid = () => this.ready && !this.paused && !this.holds.size && !this.blocked() &&
      !signal.aborted && this.groups.get(key)?.signature === job.signature
    if (!valid()) return
    this.running.set(key, job)
    this.publish()
    try {
      const data = await this.store.read()
      if (!valid() || !current(data,target) || data.scheduler?.paused) return
      const rows = this.follows.decode(lookup(data,target))
      if (signature(rows) !== job.signature) return
      // Enrolling another service must not advance a neighbour's next check
      // or turn the previous sample into a premature confirmation.
      const start = this.clock()
      const due = rows.filter(row => dueNow(row,start))
      if (!due.length) return
      const selected = new Set(due.map(row => row.uid))
      const kinds = [...new Set(due.map(row => row.kind))]
      const timeout = new AbortController()
      const scope = AbortSignal.any([signal,timeout.signal])
      const timer = setTimeout(() => timeout.abort(), this.timeout)
      let reading
      try {
        reading = await Promise.race([
          this.probe(this.collector,target,scope,kinds),
          new Promise((_,reject) => scope.addEventListener('abort', () => reject(scope.reason), {once:true}))
        ])
      } catch {
        if (timeout.signal.aborted) reading = Object.fromEntries(kinds.map(k => [k,{state:'timeout'}]))
      } finally { clearTimeout(timer) }
      if (!valid()) return
      if (!this.online()) { this.offline = true; return }
      const at = this.clock()
      if (at < start - 5 || at - start > this.timeout/1000 + 10) reading = null
      const batch = randomUUID()
      const events = await this.store.update(next => {
        if (!valid() || next.scheduler?.paused || !current(next,target)) return
        const latest = this.follows.decode(lookup(next,target))
        if (signature(latest) !== job.signature) return
        const notices = []
        for (const row of latest.filter(r => selected.has(r.uid))) {
          row.watch = advance(row, reading?.[row.kind], at, batch, this.supported)
          const event = row.watch.events[0]
          if (event?.batch === batch) notices.push(event.kind)
          if (row.watch.health?.gap?.batch===batch) notices.push('gap')
        }
        this.follows.save(next,target,latest)
        return notices
      })
      if (!events?.length || !valid()) return
      await this.send(target,events,batch)
    } finally {
      this.running.delete(key)
      job.abort.abort()
    }
  }
  async recordOffline(group) {
    const {target,key}=group, at=this.clock(), batch=randomUUID()
    const valid=()=>this.ready && !this.paused && !this.holds.size && !this.blocked() &&
      this.groups.get(key)?.signature===group.signature
    if (!valid()) return
    const events=await this.store.update(data=>{
      if (!valid() || !current(data,target) || data.scheduler?.paused) return
      const rows=this.follows.decode(lookup(data,target)), notices=[]
      let changed=false
      for(const row of rows) {
        const w=row.watch
        if (!offlineDue(w,at)) continue
        // Let the next successful connectivity retry inspect immediately.
        row.watch={...advance(row,{state:'offline'},at,batch,this.supported),due:at+1}
        if(row.watch.health.gap?.batch===batch) notices.push('gap')
        changed=true
      }
      if(changed)this.follows.save(data,target,rows)
      return notices
    })
    if(events?.length && valid()) await this.send(target,events,batch)
  }
  async send(target,events,batch) {
    // An ambiguous system handoff stays in history. It is never replayed.
    let failure
    const failed = () => { failure ||= this.delivered(target,batch,'failed') }
    try { this.notify(events,batch,failed) } catch { failed() }
    await (failure || this.delivered(target,batch,'posted'))
  }
  async delivered(target,batch,delivery) {
    try {
      await this.store.update(data => {
        if (!current(data,target)) return
        const rows = this.follows.decode(lookup(data,target))
        let changed = false
        for (const row of rows) for (const event of [...(row.watch?.events || []),row.watch?.health?.gap].filter(Boolean)) {
          if (event.batch === batch && event.delivery !== 'failed') {
            event.delivery = delivery
            changed = true
          }
        }
        if (changed) this.follows.save(data,target,rows)
      })
    } catch {
      this.error = '通知结果保存失败，请查看监控记录'
      this.publish()
    }
  }
}

module.exports = {ServiceWatch, configure, advance, evidence, manage}
