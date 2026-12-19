const { test } = require('node:test')
const assert = require('node:assert/strict')
const { mkdir, mkdtemp } = require('node:fs/promises')
const { resolve } = require('node:path')
const { Store, forRenderer } = require('../electron/store.cjs')
const { Inspections } = require('../electron/inspection.cjs')
const { InspectionWatch } = require('../electron/inspection-watch.cjs')
const { recordObservation, watchStatus, breakStreaks, backgroundHealth } = require('../electron/inspection-alerts.mjs')

const base = 1797249600
const network = { available: true }
const failed = { available: false, error: 'sensitive collector failure' }
const ok = (at, changes = {}) => ({
  protocol: 1, schema: 2, version: 'sensitive-version', lastSample: at,
  config: { intervalSeconds: 5, modules: ['network', 'system'] },
  modules: { network, system: { available: true } }, ...changes
})
const fault = (at, changes = {}) => ok(at, { modules: { network, system: failed }, ...changes })
const observe = (target, at, status) => recordObservation(target, watchStatus(status, at), 1)
const unknown = (target, at, state = 'timeout') => recordObservation(target, { state, checkedAt: at }, 1)

test('each new module attempt counts once, partial failures stay independent, unknown does not recover', () => {
  const t = {}
  assert.deepEqual(observe(t, base, fault(base)), [])
  assert.deepEqual(observe(t, base + 1, fault(base)), [])
  assert.deepEqual(observe(t, base + 5, ok(base + 5, { modules: { network: failed, system: network } })), [])
  assert.deepEqual(observe(t, base + 10, fault(base + 10)), [])
  const since = base + 15
  assert.deepEqual(observe(t, since, fault(since)), [{ rule: 'system', kind: 'alert', at: since, since }])
  assert.deepEqual(observe(t, base + 20, fault(base + 20)), [])
  observe(t, base + 25, ok(base + 25))
  assert.deepEqual(unknown(t, base + 26), [])
  assert.deepEqual(observe(t, base + 27, ok(base + 25)), [])
  assert.deepEqual(observe(t, base + 30, ok(base + 30)), [])
  assert.deepEqual(observe(t, base + 31, ok(base + 30)), [])
  assert.deepEqual(observe(t, base + 35, ok(base + 35)), [{ rule: 'system', kind: 'recovery', at: base + 35, since }])
  assert.deepEqual(observe(t, base + 40, ok(base + 40)), [])
  assert.deepEqual(observe(t, base + 45, fault(base + 45)), [])
  assert.equal(observe(t, base + 50, fault(base + 50))[0].kind, 'alert')
  assert.doesNotMatch(JSON.stringify(t), /sensitive/)
})

test('uses collectedAt even when storage failed, rejects invalid timestamps and missing modules as recovery', () => {
  const t = {}
  const sample = (stamp, change) => fault(base - 100, {
    error: 'low_disk_space: private content',
    modules: { network: { available: true, collectedAt: stamp }, system: { ...failed, collectedAt: stamp } },
    ...change
  })
  assert.deepEqual(observe(t, base, sample(base)), [])
  assert.deepEqual(observe(t, base + 1, sample(base)), [])
  assert.deepEqual(observe(t, base + 5, sample(base + 5)).map(e => e.rule), ['system', 'storage'])
  assert.equal(t.last.lowDisk, true)
  const onlyNetwork = at => ok(at, { config: { intervalSeconds: 5, modules: ['network'] }, modules: { network } })
  assert.deepEqual(observe(t, base + 10, onlyNetwork(base + 10)), [])
  assert.deepEqual(observe(t, base + 15, onlyNetwork(base + 15)).map(e => e.rule), ['storage'])
  assert.ok(t.rules.system.since)
  assert.deepEqual(observe(t, base + 20, ok(base + 20, { modules: { network } })), [])
  assert.deepEqual(observe(t, base + 25, ok(base + 25, { modules: { network, system: { available: true, collectedAt: base - 40 } } })), [])
  assert.deepEqual(observe(t, base + 30, ok(base + 999)), [])
  assert.deepEqual(observe(t, base + 35, ok(base + 35)), [])
  assert.deepEqual(observe(t, base + 40, ok(base + 40)).map(e => e.rule), ['system'])
  assert.doesNotMatch(JSON.stringify(t), /private/)
  const other = {}
  observe(other, base, sample(base + 40))
  assert.deepEqual(observe(other, base + 5, sample(base + 50)), [])
  assert.deepEqual(observe(other, base + 10, sample(base - 100)), [])
  assert.deepEqual(observe(other, base + 15, sample(base - 40)), [])
})

test('stale and failed checks require spaced observations, a query failure is distinct from a host outage', () => {
  const t = {}
  const stale = ok(base - 180)
  for (const delta of [0, 15, 59]) assert.deepEqual(observe(t, base + delta, stale), [])
  assert.equal(observe(t, base + 60, stale)[0].rule, 'stale')
  assert.deepEqual(observe(t, base + 120, stale), [])
  for (const delta of [121, 124, 180, 181, 182, 240]) assert.deepEqual(unknown(t, base + delta), [])
  assert.equal(unknown(t, base + 241, 'failed')[0].rule, 'query')
  for (const state of ['absent','incompatible','unconfigured','capacity','clock','empty','unknown','timeout']) {
    assert.deepEqual(unknown(t, base + 300, state), [])
  }
  assert.deepEqual(observe(t, base + 360, ok(base + 360)), [])
  assert.deepEqual(observe(t, base + 361, ok(base + 360)), [])
  assert.deepEqual(observe(t, base + 420, ok(base + 420)).map(e => e.rule), ['stale','query'])
})

test('a long gap, clock reversal or breaking streaks requires new evidence after an interruption', () => {
  const t = {}
  observe(t, base, fault(base))
  assert.deepEqual(observe(t, base + 200, fault(base + 200)), [])
  assert.deepEqual(observe(t, base + 195, fault(base + 195)), [])
  assert.deepEqual(observe(t, base + 210, fault(base + 210)), [])
  breakStreaks(t)
  assert.deepEqual(observe(t, base + 215, fault(base + 215)), [])
  assert.equal(observe(t, base + 220, fault(base + 220)).length, 1)
  breakStreaks(t)
  assert.deepEqual(observe(t, base + 225, fault(base + 225)), [])
})

function memoryStore(servers) {
  let saved = { servers, history: [], groups: [] }
  return {
    queue: Promise.resolve(),
    read: async () => structuredClone(saved),
    update(fn) {
      const job = this.queue.then(async () => {
        const data = await this.read()
        const value = await fn(data)
        this.beforeCommit(data)
        if (this.fail) throw new Error('private storage fault')
        saved = structuredClone(data)
        this.onInventoryCommitted(data.servers, data)
        return value
      })
      this.queue = job.catch(() => {})
      return job
    }
  }
}

async function fixture(count = 5, options = {}) {
  const servers = Array.from({ length: count }, (_, i) => ({
    id: 'node-' + i, name: 'private ' + i, host: 'node-' + i + '.invalid', port: 22, user: 'test',
    authType: 'sshAgent', groupId: '', configStatus: 'configured', notes: 'sensitive inventory data'
  }))
  const store = options.store || memoryStore(servers)
  if (options.store) for (const server of servers) await store.saveServer(server)
  const f = {
    now: base, online: true, available: 12, calls: [], notifications: [], snapshots: [], peak: 0,
    active: 0, read: () => ({ installed: true, status: fault(f.now) }), store, servers
  }
  const collector = {
    workbench: { get available() { return Math.max(0, f.available - f.active) } },
    async lightStatus(id, version, signal) {
      f.calls.push(id)
      f.peak = Math.max(++f.active, f.peak)
      try {
        await new Promise(resolve => setImmediate(resolve))
        signal.throwIfAborted()
        return await f.read(id, signal, version)
      } finally { f.active-- }
    }
  }
  const inspections = f.inspections = new Inspections(store, collector, () => {}, { timeout: 250 })
  f.start = async () => {
    f.watch?.shutdown()
    const w = f.watch = new InspectionWatch(store, inspections, {
      automatic: false, clock: () => f.now, online: () => f.online, changed: snap => f.snapshots.push(snap),
      notify: (events, failed) => { f.notifications.push(events); f.delivery?.(events, failed) },
      ...options.watch
    })
    store.beforeCommit = data => w.prepare(data)
    store.onInventoryCommitted = (_, data) => w.committed(data)
    await w.init()
  }
  f.snap = () => f.watch.snapshot()
  f.plan = (i = 0) => f.snap().plans[i]
  f.input = (targets = servers, changes = {}) => ({
    name: '默认计划', intervalMinutes: 1, desktop: true, targets: targets.map(forRenderer), ...changes
  })
  f.tick = async (seconds = 60, plan) => { f.now += seconds; return f.watch.tick(plan) }
  await f.start()
  return f
}
test('scheduled health is independent of manual attempts, recent failures and old snapshots', async () => {
  const f = await fixture(1)
  await f.watch.save(f.input())
  assert.equal(backgroundHealth(f.plan(), base), 'waiting')
  f.read = () => ({ installed: true, status: ok(f.now) })
  await f.tick(0)
  assert.equal(f.plan().lastScheduledAt, base)
  assert.equal(f.plan().targets[0].lastGoodSample, base)
  assert.equal(backgroundHealth(f.plan(), base - 90), 'clock')
  f.read = () => { throw new Error('timeout') }
  await f.tick(135, f.plan())
  assert.equal(f.plan().lastManualAt, base + 135)
  assert.equal(f.plan().lastScheduledAt, base)
  assert.equal(f.plan().targets[0].lastGoodSample, base)
  assert.equal(backgroundHealth(f.plan(), f.now), 'late')
  await f.start()
  assert.equal(backgroundHealth(f.plan(), f.now), 'late')
  await f.tick()
  assert.equal(f.plan().scheduledFailures, 1)
  assert.equal(backgroundHealth(f.plan(), f.now), 'recent')
  assert.equal(backgroundHealth({enabled: true, lastAt: f.now}, f.now), 'waiting')
  await f.watch.enable({...f.plan(), enabled: false})
  assert.equal(backgroundHealth(f.plan(), f.now), 'paused')
  await f.watch.enable({...f.plan(), enabled: true})
  assert.equal(backgroundHealth(f.plan(), f.now), 'waiting')
})

test('delivery receipts bind to a single batch, omit private data, never replay or mark later notices failed', async () => {
  const f = await fixture(2)
  await f.watch.save(f.input())
  let fail
  f.delivery = (_, failed) => { fail = failed }
  await f.tick(0)
  await f.tick()
  const first = f.snap().events[0].batch
  assert.ok(first && f.snap().events.every(e => e.batch === first && e.delivery === 'posted' && e.origin === 'scheduled'))
  f.delivery = null
  f.read = () => ({ installed: true, status: ok(f.now) })
  await f.tick()
  await f.tick(30, f.plan())
  fail()
  await f.store.queue
  assert.equal(f.snap().notificationFailed, false)
  assert.equal(f.snap().events.length, 4)
  assert.ok(f.snap().events.every(e => e.batch === first ? e.delivery === 'failed' : e.delivery === 'posted' && e.origin === 'manual'))
  await f.start()
  assert.equal(f.notifications.length, 2)
  assert.equal(f.snap().events.filter(e => e.delivery === 'failed').length, 2)
})

test('opt-in plans run independently, respect shared capacity and do not replace manual diagnostics', async () => {
  const f = await fixture(8)
  await f.watch.tick()
  assert.deepEqual(f.calls, [])
  await f.watch.save(f.input(f.servers.slice(0, 6)))
  await f.watch.save(f.input(f.servers.slice(6), { name: '低频巡检', intervalMinutes: 5, desktop: false }))
  await assert.rejects(f.watch.save(f.input([f.servers[1]], { name: '重复计划' })), /只能加入一个/)
  f.inspections.latest.set('manual', { state: 'fault' })
  await Promise.all([f.tick(0), f.tick(0)])
  assert.equal(f.peak, 3)
  assert.equal(f.calls.length, 8)
  assert.equal(f.plan().nextAt, base + 60)
  assert.equal(f.plan(1).nextAt, base + 300)
  assert.equal(f.inspections.latest.size, 1)
  assert.equal(f.inspections.latest.get('manual').state, 'fault')
  assert.equal(f.notifications.length, 0)
  await f.tick(59)
  assert.equal(f.calls.length, 8)
  f.available = 1
  f.peak = 0
  await f.tick(1)
  assert.equal(f.peak, 1)
  assert.equal(f.notifications.length, 1)
  assert.equal(f.notifications[0].length, 6)
  assert.equal(f.plan().lastAt, base + 60)
  await f.tick(15, f.plan(1))
  assert.equal(f.plan(1).nextAt, base + 300, 'early recheck preserves cadence')
  assert.equal(f.snap().stats.open, 8)
  assert.equal(f.notifications.length, 1, 'muted plan still records local events')
  await f.tick(45)
  assert.equal(f.snap().stats.unread, 8)
  await f.watch.markRead(6)
  assert.equal(f.snap().stats.unread, 2)
  await f.watch.markRead(2)
  assert.equal(f.snap().stats.unread, 2)
  await assert.rejects(f.watch.markRead(10), /编号/)
  assert.doesNotMatch(JSON.stringify(f.snap()), /sensitive|private|sshAgent|\.invalid|"host"|"user"/)
  assert.doesNotMatch(JSON.stringify(f.notifications), /node-|connectionVersion|private|sensitive/)
})

test('saving and editing validate targets, reject stale forms and never enroll future group members', async () => {
  const f = await fixture(3)
  for (const bad of [{ name: '  ' }, { targets: [] }, { intervalMinutes: -1 }, { desktop: 1 }, { targets: [{ id: 'node-0' }] }]) {
    await assert.rejects(f.watch.save(f.input(f.servers, bad)))
  }
  const value = f.input([f.servers[0]])
  const id = await f.watch.save(value)
  const first = f.plan()
  assert.equal(first.id, id)
  await f.store.update(data => { data.servers[2].groupId = data.servers[0].groupId })
  await f.tick(0)
  assert.deepEqual(f.calls, ['node-0'])
  const edit = { ...value, id, revision: first.revision, name: '新名称' }
  await f.watch.save(edit)
  await assert.rejects(f.watch.save(edit), /已变更/)
  await assert.rejects(f.watch.enable({ ...first, enabled: false }), /已变更/)
  await assert.rejects(f.watch.remove(first), /已变更/)
  await assert.rejects(f.tick(0, first), /已变更/)
  assert.equal(f.plan().name, '新名称')
  await f.tick(60)
  assert.equal(f.snap().events.length, 1)
  await f.watch.remove(f.plan())
  assert.equal(f.snap().events.length, 1)
  await f.tick(120)
  assert.equal(f.calls.length, 2)
})

test('real Store restores incidents after restart, sends one recovery and never replays a missed run', async () => {
  await mkdir('artifacts', { recursive: true })
  const folder = await mkdtemp(resolve('artifacts/watch-store-'))
  const store = new Store(resolve(folder, 'servers.json'))
  const f = await fixture(2, { store })
  await f.watch.save(f.input())
  await f.tick(0)
  await f.tick()
  assert.equal(f.notifications.length, 1)
  assert.equal(f.snap().stats.open, 2)
  await f.start()
  await f.tick(3600)
  assert.equal(f.calls.length, 6)
  assert.equal(f.notifications.length, 1)
  f.read = () => ({ installed: true, status: ok(f.now) })
  await f.tick()
  assert.equal(f.snap().stats.open, 2)
  await f.tick()
  await f.tick()
  await f.start()
  assert.equal(f.snap().stats.open, 0)
  assert.equal(f.snap().stats.unread, 4)
  assert.deepEqual(f.notifications.map(events => events.map(e => e.kind)), [['alert', 'alert'], ['recovery', 'recovery']])
  assert.doesNotMatch(JSON.stringify((await store.read()).inspectionWatch), /sensitive|private|\.invalid|sshAgent|error/)
})

test('capacity, local offline, global pause, resume and an interrupted wake never clear an open incident', async () => {
  const f = await fixture(1)
  await f.watch.save(f.input())
  await f.tick(0)
  await f.tick()
  f.read = () => ({ installed: true, status: ok(f.now) })
  await f.tick()
  f.available = 0
  await f.tick()
  assert.equal(f.plan().targets[0].last.state, 'capacity')
  assert.equal(f.calls.length, 3)
  f.available = 12
  await f.tick()
  f.online = false
  await f.tick()
  assert.equal(f.snap().offline, true)
  assert.equal(f.calls.length, 4)
  f.online = true
  await f.tick(5)
  assert.equal(f.snap().stats.open, 1)
  await f.store.update(data => { data.scheduler = { paused: true } })
  await f.tick(500)
  assert.equal(f.calls.length, 5)
  await assert.rejects(f.tick(1, f.plan()), /已暂停/)
  await f.store.update(data => { data.scheduler.paused = false })
  await f.tick(0)
  f.watch.suspend('sleep')
  f.watch.suspend('update')
  await f.tick(3000)
  f.watch.resume('sleep')
  await f.tick(0)
  assert.equal(f.calls.length, 6)
  f.watch.resume('update')
  await f.tick(1)
  assert.equal(f.calls.length, 7)
  assert.equal(f.snap().stats.open, 1)
  await f.tick()
  assert.equal(f.snap().stats.open, 0)
  assert.equal(f.notifications.length, 2)
})
test('editing a pinned connection then reverting cancels late results and requires explicit reselection', async () => {
  const f = await fixture(5)
  const value = f.input()
  await f.watch.save(value)
  const first = f.plan()
  const original = f.read
  const gate = Promise.withResolvers(), start = Promise.withResolvers()
  f.read = () => { start.resolve(); return gate.promise }
  const task = f.tick(0)
  await start.promise
  await f.store.update(d => { d.servers[0].host = 'edited.invalid' })
  await f.store.update(d => { d.servers[0].host = f.servers[0].host })
  gate.resolve(original())
  await task
  assert.equal(f.calls.length, 3)
  assert.equal(f.plan().lastAt, undefined)
  assert.equal(f.snap().stats.invalid, 1)
  await assert.rejects(f.watch.save({ ...value, id: first.id, revision: first.revision }), /已变更/)
  f.read = original
  await f.tick(0)
  assert.equal(f.calls.length, 7)
  assert.equal(f.plan().targets[0].last, undefined)
  const { id, revision } = f.plan()
  await f.watch.save({ ...value, id, revision })
  assert.equal(f.snap().stats.invalid, 0)
  await f.tick(60)
  assert.equal(f.calls.length, 12)
  assert.equal(f.snap().stats.open, 4, 'only untouched targets confirmed a previous failure')
  assert.equal(f.plan().targets[0].rules.system.count, 1)
})

test('pause, app shutdown, manual work and suspend discard unfinished batches without sending notifications', async () => {
  for (const action of ['pause', 'manual', 'sleep', 'shutdown']) {
    const f = await fixture(6)
    await f.watch.save(f.input())
    await f.tick(0)
    const gate = Promise.withResolvers(), start = Promise.withResolvers()
    f.read = (id, signal) => {
      start.resolve()
      signal.addEventListener('abort', () => gate.resolve({ installed: true, status: fault(f.now) }), { once: true })
      return gate.promise
    }
    const task = f.tick()
    await start.promise
    if (action === 'pause') await f.watch.enable({ ...f.plan(), enabled: false })
    if (action === 'manual') { f.watch.interrupt(); f.inspections.current = { requestId: 'manual' } }
    if (action === 'sleep') f.watch.suspend('sleep')
    if (action === 'shutdown') f.watch.shutdown()
    await task
    await f.tick()
    assert.equal(f.calls.length, 9)
    assert.equal(f.snap().events.length, 0, action)
    assert.equal(f.notifications.length, 0)
    assert.equal(f.plan().lastAt, base)
    assert.deepEqual(f.snap().running, [])
  }
})

test('failures to persist suppress delivery, a desktop failure keeps history without notification retries', async () => {
  const f = await fixture(1)
  await f.watch.save(f.input())
  await f.tick(0)
  f.store.fail = true
  await assert.rejects(f.tick(), /未能保存/)
  assert.equal(f.notifications.length, 0)
  assert.equal(f.snap().stats.open, 0)
  assert.doesNotMatch(f.snap().error, /private/)
  f.store.fail = false
  f.delivery = () => { throw new Error('notification failed') }
  await f.tick(1)
  assert.equal(f.snap().notificationFailed, true)
  assert.equal(f.snap().stats.unread, 1)
  await f.tick()
  assert.equal(f.notifications.length, 1)
  assert.equal(f.snap().error, '')
  f.read = () => ({ installed: true, status: ok(f.now) })
  f.delivery = (_, failed) => failed()
  await f.tick()
  await f.tick()
  assert.equal(f.snap().notificationFailed, true)
  assert.equal(f.notifications.length, 2)
  assert.equal(f.snap().stats.unread, 2)
})

test('a bounded local feed is independent of desktop support or the number of outstanding alerts', async () => {
  const f = await fixture(102, { watch: { supported: false } })
  await f.watch.save(f.input())
  f.read = () => ({ installed: true, status: fault(f.now, { modules: { network: failed, system: failed } }) })
  await f.tick(0)
  await f.tick()
  const snapshot = f.snap()
  assert.equal(snapshot.stats.open, 204)
  assert.equal(snapshot.stats.unread, 200)
  assert.equal(snapshot.events.length, 200)
  assert.equal(snapshot.events[0].seq, 204)
  const target=f.plan().targets.find(t=>Object.values(t.rules).some(rule=>rule.openSeq===1))
  const [key,active]=Object.entries(target.rules).find(([,r])=>r.openSeq===1)
  const ref={...f.plan(),serverId:target.id,rule:key,openSeq:1,since:active.since}
  await f.watch.acknowledge(ref)
  assert.ok(f.plan().targets.find(t=>t.id===target.id).rules[key].acknowledgedAt)
  assert.equal(f.snap().stats.open,204)
  assert.equal(f.snap().stats.unread,200)
  await assert.rejects(f.watch.acknowledge({...ref,openSeq:2}),/状态已变化/)
  assert.equal(f.notifications.length, 0)
  await f.watch.markRead(204)
  f.read = () => ({ installed: true, status: ok(f.now) })
  await f.tick()
  await f.tick()
  assert.equal(f.snap().stats.open, 0)
  assert.equal(f.snap().stats.unread, 200)
  assert.ok(f.snap().events.every(e => e.kind === 'recovery'))
})
test('slow plans share workers fairly and long rounds still confirm consecutive timeouts', async () => {
  const f = await fixture(10)
  f.available = 1
  f.read = () => { f.now += 10; throw new Error('SSH timeout with private remote details') }
  await f.watch.save(f.input(f.servers.slice(0, 9)))
  await f.watch.save(f.input(f.servers.slice(9), { name: '小组' }))
  const id = f.plan().id
  await f.tick(0)
  assert.deepEqual(f.calls.slice(0, 3), ['node-0', 'node-9', 'node-1'])
  assert.equal(f.plan().nextAt, base + 160)
  assert.ok(f.snapshots.some(s => s.progress[id] === 4))
  await f.tick()
  await f.tick()
  assert.equal(f.snap().stats.open, 10)
  assert.equal(f.notifications.length, 1)
  assert.equal(f.notifications[0].length, 10)
  assert.ok(f.snap().events.every(event => event.rule === 'query'))
  assert.doesNotMatch(JSON.stringify(f.snap()), /private/)
})

test('network loss or a time jump inside an SSH check interrupts the batch and breaks the streak', async () => {
  for (const reason of ['network', 'clock', 'wake']) {
    const f = await fixture(6)
    const read = f.read
    await f.watch.save(f.input())
    await f.tick(0)
    let first = true
    f.read = () => {
      if (first) {
        first = false
        if (reason === 'network') f.online = false
        if (reason === 'clock') f.now += 1200
        if (reason === 'wake') f.watch.resume('sleep')
      }
      return read()
    }
    await f.tick()
    assert.equal(f.plan().lastAt, base)
    assert.equal(f.calls.length, 9)
    f.online = true
    await f.tick(5)
    assert.equal(f.notifications.length, 0)
    await f.tick()
    assert.equal(f.snap().stats.open, 6)
    assert.equal(f.notifications.length, 1)
  }
})
test('a short restart forgets pending failures and recovery counts but remembers the active incident', async () => {
  const f = await fixture(1)
  await f.watch.save(f.input())
  await f.tick(0)
  await f.start()
  await f.tick()
  assert.equal(f.snap().stats.open, 0)
  await f.tick()
  assert.equal(f.snap().stats.open, 1)
  f.read = () => ({ installed: true, status: ok(f.now) })
  await f.tick()
  await f.start()
  await f.tick()
  assert.equal(f.snap().stats.open, 1)
  await f.tick()
  assert.equal(f.snap().stats.open, 0)
  assert.deepEqual(f.notifications.map(events => events[0].kind), ['alert', 'recovery'])
})

test('a frozen faulty sample cannot confirm a module fault but can confirm stale collection', () => {
  const t = {}
  const stale = fault(base - 300)
  assert.deepEqual(observe(t, base, stale), [])
  assert.deepEqual(observe(t, base + 60, stale).map(event => event.rule), ['stale'])
  assert.equal(t.rules.system, undefined)
  const empty = watchStatus(fault(null), base)
  assert.equal(empty.hint, 'timestamp')
  assert.deepEqual(empty.checks, {})
})

test('only a predefined hint survives authentication and trust errors', async () => {
  const f = await fixture(2)
  await f.watch.save(f.input())
  f.read = id => { throw new Error((id === 'node-0' ? 'Authentication failed' : 'host verification failed') + ' private-key / private log') }
  await f.tick(0)
  assert.deepEqual(f.plan().targets.map(t => t.last.hint), ['auth', 'trust'])
  await f.tick()
  await f.tick()
  assert.equal(f.snap().stats.open, 2)
  assert.ok(f.snap().events.every(event => event.rule === 'query'))
  assert.doesNotMatch(JSON.stringify(f.snap()), /private|sensitive|Authentication|verification failed/)
})
test('the latest event is determined by the check time when concurrent servers respond out of order', async () => {
  const f = await fixture(3)
  await f.watch.save(f.input())
  await f.tick(0)
  f.read = async id => {
    if (id === 'node-0') {
      await new Promise(resolve => setImmediate(resolve))
      f.now += 4
    }
    return { installed: true, status: fault(f.now) }
  }
  await f.tick()
  const events = f.snap().events
  assert.deepEqual(events.map(e => e.seq), [3, 2, 1])
  assert.deepEqual(events.map(e => e.at), [base + 64, base + 60, base + 60])
  assert.equal(events[0].serverId, 'node-0')
})

test('future module timestamps and malformed configuration cannot trigger recovery', () => {
  const t = {}
  observe(t, base, fault(base))
  observe(t, base + 5, fault(base + 5))
  const future = watchStatus(ok(base + 10, { modules: { system: { available: true, collectedAt: base + 600 }, network } }), base + 10)
  assert.equal(future.state, 'clock')
  assert.deepEqual(recordObservation(t, future, 1), [])
  for (const names of [['unknown-module'], ['system','system']]) {
    const row = watchStatus(ok(base + 15, { config: { intervalSeconds: 5, modules: names }, modules: { [names[0]]: network } }), base + 15)
    assert.equal(row.state, 'unknown')
    assert.deepEqual(recordObservation(t, row, 1), [])
  }
  assert.equal(t.rules.system.since, base + 5)
  assert.equal(t.rules.system.count, 0)
})

const { validateThresholds, formatReading } = require('../electron/resource-alerts.mjs')
const limits = {
  cpu: { high: 90, clear: 80 }, memory: { high: 92, clear: 85 }, disk: { high: 90, clear: 85 },
  rx: { high: 10, clear: 8 }, tx: { high: 5.5, clear: 4 }
}
function resourceStatus(at, changes = {}, extra = {}) {
  return ok(at, { resources: {
    sampledAt: at, cpuPercent: 90, memoryPercent: 94, disks: [{ mount: '/', usedPercent: 55 }, { mount: '/data', usedPercent: 93 }],
    network: [
      { name: 'lo', rxBytesPerSecond: 5e9, txBytesPerSecond: 5e9 },
      { name: 'eth0', rxBytesPerSecond: 1250000, txBytesPerSecond: 1000 },
      { name: 'eth1', rxBytesPerSecond: 1000, txBytesPerSecond: 687500 }
    ], ...changes
  }, ...extra })
}
const normalReadings = {
  cpuPercent: 80, memoryPercent: 30,
  disks: [{ mount: '/', usedPercent: 0 }, { mount: '/data', usedPercent: 85 }],
  network: [{ name: 'eth0', rxBytesPerSecond: 1000000, txBytesPerSecond: 0 }, { name: 'eth1', rxBytesPerSecond: 0, txBytesPerSecond: 500000 }]
}
function resourcesAt(target, at, changes, extra, rules = limits) {
  return recordObservation(target, watchStatus(resourceStatus(at, changes, extra), at, rules), 1)
}

test('plan limits accept fractional Mbps and enforce strict valid trigger and recovery bounds', () => {
  assert.deepEqual(validateThresholds(limits), limits)
  assert.deepEqual(validateThresholds({ cpu:{ high:100, clear:0 }, rx:{ high:0.01, clear:0 } }), { cpu:{ high:100, clear:0 }, rx:{ high:0.01, clear:0 } })
  for (const [high, clear] of [[0,0],[80,80],[80,85],[101,90],[-1,0],[88.999,40],[90,-0.1],[90,'80'],[null,0],[NaN,5],[Infinity,0],[95,NaN]]) {
    assert.throws(() => validateThresholds({ cpu: { high, clear } }), /值/)
  }
  for (const value of [null, false, [], { unknown:{} }, { memory:null }, { rx:{ high:10000001, clear:0 } }]) {
    assert.throws(() => validateThresholds(value))
  }
  assert.equal(formatReading('tx', 10.5), '10.5 Mbps')
  assert.equal(formatReading('memory', 0), '0%')
  assert.equal(formatReading('disk', null), '—')
  assert.equal(formatReading('cpu', 89.999, limits.cpu), '<90%')
  assert.equal(formatReading('rx', 8.003, limits.rx), '>8 Mbps')
  assert.equal(formatReading('rx', 0.001, limits.rx), '<0.01 Mbps')
  assert.equal(formatReading('cpu', 90, limits.cpu), '90%')
})

test('CPU, memory, fullest local disk and fastest incoming/outgoing interfaces alert and recover independently', () => {
  const t = {}
  assert.deepEqual(resourcesAt(t, base), [])
  assert.deepEqual(resourcesAt(t, base+1, {sampledAt:base}, {lastSample:base}), [])
  assert.equal(t.rules.cpu.count, 1)
  const events = resourcesAt(t, base+5)
  assert.deepEqual(events.map(e => [e.rule, e.value, e.source]), [
    ['cpu',90,undefined], ['memory',94,undefined], ['disk',93,'/data'], ['rx',10,'eth0'], ['tx',5.5,'eth1']
  ])
  assert.ok(events.every(e => e.kind === 'alert' && e.high === limits[e.rule].high && e.clear === limits[e.rule].clear))
  assert.deepEqual(resourcesAt(t, base+10), [])
  assert.deepEqual(resourcesAt(t, base+15, { ...normalReadings, cpuPercent: 81 }), [])
  assert.deepEqual(resourcesAt(t, base+20, { ...normalReadings, cpuPercent: 82 }).map(e => e.rule), ['memory','disk','rx','tx'])
  assert.ok(t.rules.cpu.since, 'a value between bounds cannot clear an incident')
  assert.deepEqual(resourcesAt(t, base+25, normalReadings), [])
  assert.deepEqual(resourcesAt(t, base+30, { ...normalReadings, cpuPercent: 88 }), [])
  assert.deepEqual(resourcesAt(t, base+35, normalReadings), [])
  const [event] = resourcesAt(t, base+40, normalReadings)
  assert.equal(event.kind,'recovery')
  assert.equal(event.value,80)
  assert.equal(event.since,base+5)
  assert.deepEqual(resourcesAt(t, base+45, normalReadings), [])
})

test('missing, invalid or stale measurements, partial coverage and removed sources never imply recovery', () => {
  const t = {}
  resourcesAt(t,base)
  resourcesAt(t,base+5)
  for (const delta of [10,15]) {
    assert.deepEqual(resourcesAt(t, base+delta, {
      cpuPercent:null, memoryPercent:'1', disks:[{ mount:'/',usedPercent:10 }],
      network:[{ name:'replacement',rxBytesPerSecond:0,txBytesPerSecond:0 }]
    }), [])
  }
  assert.equal(t.rules.disk.missingSource,true)
  assert.equal(t.rules.rx.missingSource,true)
  for (const delta of [20,25]) {
    assert.deepEqual(resourcesAt(t, base+delta, {
      ...normalReadings, cpuPercent:-1, memoryPercent:101, diskPartial:true, networkPartial:true
    }), [])
  }
  for (const delta of [30,35]) assert.deepEqual(resourcesAt(t,base+delta,{...normalReadings, sampledAt:base}), [])
  for (const delta of [40,45]) assert.deepEqual(resourcesAt(t,base+delta,normalReadings,{error:'low_disk_space'}).filter(e => e.kind === 'recovery'), [])
  for (const delta of [50,55]) assert.deepEqual(resourcesAt(t,base+delta,normalReadings,{ lastSample:base, resources:{sampledAt:base, ...normalReadings} }), [])
  for (const key of Object.keys(limits)) assert.ok(t.rules[key].since)
  const old = watchStatus(ok(base + 60), base+60, limits)
  assert.equal(old.upgrade, true)
  assert.deepEqual(recordObservation(t,old,1), [])
  assert.deepEqual(resourcesAt(t,base+65,normalReadings).map(e => e.rule), ['storage'])
  assert.equal(resourcesAt(t,base+70,normalReadings).filter(e => Object.hasOwn(limits,e.rule)).length,5)
})

test('network rate uses Mbps without summing bridges, rejects resets, and respects the enabled module', () => {
  const t = {}
  const links = [
    { name: 'bridge', rxBytesPerSecond: 1000000, txBytesPerSecond: null },
    { name: 'eth0', rxBytesPerSecond: 1000000, txBytesPerSecond: -1 }
  ]
  for (const dt of [0,5]) {
    const change = { network: links, cpuPercent: 0, memoryPercent: 0, disks: [] }
    assert.deepEqual(resourcesAt(t, base+dt, change), [])
  }
  assert.equal(t.last.readings.rx.value, 8)
  assert.equal(t.last.readings.tx, undefined)
  const onlyNetwork = { config:{ modules:['network'], intervalSeconds:5 }, modules:{ network } }
  const row = watchStatus(resourceStatus(base+10, {}, onlyNetwork), base+10, limits)
  assert.deepEqual(Object.keys(row.readings), ['rx', 'tx'])
  const malicious = watchStatus(resourceStatus(base+15, {
    network:[{ name:'eth0\nprivate', rxBytesPerSecond:1 }], disks:[{ mount:'private', usedPercent:99 }]
  }), base+15, limits)
  assert.equal(malicious.readings.disk, undefined)
  assert.equal(malicious.readings.rx, undefined)
  assert.doesNotMatch(JSON.stringify(malicious), /private/)
})

test('threshold edits break pending streaks, preserve active incidents and historical boundaries, disabling retires silently', async () => {
  const f = await fixture(2)
  f.read = () => ({ installed:true, status:resourceStatus(f.now) })
  const edit = thresholds => f.watch.save(f.input(f.servers, { id:f.plan()?.id, revision:f.plan()?.revision, thresholds }))
  await edit({ cpu: { high: 85, clear: 75 }, disk: limits.disk })
  await f.tick(0)
  await edit({ cpu: { high: 89, clear: 75 }, disk: limits.disk })
  await f.tick(5)
  assert.equal(f.snap().stats.open,2)
  assert.equal(f.notifications[0][0].rule,'disk')
  assert.doesNotMatch(JSON.stringify(f.notifications), /data|source|value|eth0/)
  await f.tick(60)
  assert.equal(f.snap().stats.open,4)
  await edit({ cpu: { high: 99, clear: 95 } })
  assert.equal(f.snap().stats.open,2)
  await f.tick(5)
  assert.equal(f.notifications.length,2)
  await f.start()
  assert.deepEqual(f.plan().thresholds,{ cpu: { high: 99, clear: 95 } })
  await f.tick(60)
  await f.tick(60)
  assert.equal(f.snap().stats.open,0)
  const events = f.snap().events
  assert.equal(events.length,6)
  assert.equal(events[0].kind,'recovery')
  assert.equal(events[0].clear,95)
  assert.equal(events.find(e => e.rule === 'cpu' && e.kind === 'alert').high,89)
  assert.equal(events.filter(e => e.rule === 'disk' && e.kind === 'recovery').length,0)
  await assert.rejects(edit({ memory:{ high:80, clear:120 } }), /恢复值/)
})

test('old plans remain status-only and per-plan limits do not cross server boundaries or change manual checks', async () => {
  const f = await fixture(3)
  f.read = () => ({ installed:true, status:resourceStatus(f.now) })
  await f.watch.save(f.input([f.servers[0]]))
  await f.watch.save(f.input([f.servers[1]],{ name:'A', thresholds:{ cpu:limits.cpu } }))
  await f.watch.save(f.input([f.servers[2]],{ name:'B', thresholds:{ cpu:{high:96, clear:90} } }))
  await f.tick(0)
  await f.tick()
  assert.equal(f.snap().stats.open,1)
  assert.equal(f.snap().events[0].serverId,'node-1')
  assert.equal(f.plan().targets[0].last.readings, undefined)
  assert.equal(f.plan(2).targets[0].last.readings.cpu.value,90)
  assert.equal(f.plan(2).targets[0].last.readings.memory,undefined)
})

test('recovery requires all devices to clear and reports the original disk and interface measurements', () => {
  const t = {}
  resourcesAt(t, base)
  resourcesAt(t, base+5)
  const latest = {
    ...normalReadings,
    disks:[{ mount:'/', usedPercent:87 }, { mount:'/data', usedPercent:21 }],
    network:[{ name:'eth0', rxBytesPerSecond:125000, txBytesPerSecond:550000 },
      { name:'eth1', rxBytesPerSecond:1050000, txBytesPerSecond:0 }]
  }
  resourcesAt(t, base+10, latest)
  assert.deepEqual(resourcesAt(t, base+15, latest).map(e=>e.rule), ['cpu','memory'])
  latest.disks[0].usedPercent = 84
  latest.network[0].txBytesPerSecond = 375000
  latest.network[1].rxBytesPerSecond = 875000
  assert.deepEqual(resourcesAt(t, base+20, latest), [])
  assert.deepEqual(resourcesAt(t, base+25, latest).map(e => [e.rule,e.source,e.value]), [
    ['disk','/data',21], ['rx','eth0',1], ['tx','eth1',0]
  ])
  assert.equal(t.last.readings.disk.source,'/')
  assert.equal(t.last.readings.tx.value,3)
  assert.equal(t.last.readings.rx.value,7)
  assert.equal(Object.hasOwn(t.last.readings.rx,'values'),false)
})

test('duplicate devices and malformed samples cannot masquerade as complete resource coverage', () => {
  const status = resourceStatus(base, {
    network:[{name:'eth0'}, {name:'eth0',rxBytesPerSecond:1,txBytesPerSecond:0}],
    disks:[{mount:'/',usedPercent:90},{mount:'/',usedPercent:12}]
  })
  const { readings } = watchStatus(status, base, limits)
  assert.deepEqual(Object.keys(readings),['cpu','memory'])
  const { summarizeResources } = require('../electron/resource-alerts.mjs')
  assert.equal(summarizeResources({readings},limits).incomplete,true)
  assert.equal(summarizeResources({readings},limits).exceeded,true)
  assert.equal(summarizeResources({},{}).incomplete,false)
  assert.equal(summarizeResources({upgrade:true},limits).label,'需升级采集器')
  assert.equal(summarizeResources({readings:{rx:{value:1,partial:true}}},{rx:limits.rx}).incomplete,true)
})

test('maintenance windows mute delivery only, acknowledgement survives restart without marking read or recovering',async()=>{
  const f=await fixture(2)
  await f.watch.save(f.input(undefined,{thresholds:{cpu:limits.cpu}}))
  const first=f.plan().targets[0]
  const id=await f.watch.silence({...f.plan(),serverId:first.id,connectionVersion:first.connectionVersion,end:f.now+600,maintenance:true})
  await f.watch.silence({...f.plan(),rule:'cpu',start:f.now+60,end:f.now+120})
  f.read=()=>({installed:true,status:resourceStatus(f.now)})
  await f.tick(0)
  await f.tick()
  assert.equal(f.notifications.length,0)
  assert.deepEqual(f.snap().events.map(e=>e.silenced).sort(),['maintenance','quiet'])
  const event=f.snap().events.find(e=>e.serverId===first.id)
  await f.watch.acknowledge(event.seq)
  const at=f.now
  assert.equal(f.snap().stats.unread,2)
  assert.equal(f.snap().stats.open,2)
  await f.start()
  assert.equal(f.plan().targets[0].rules.cpu.acknowledgedAt,at)
  await f.tick()
  assert.equal(f.notifications.length,0)
  assert.equal(f.plan().silences.length,1)
  await f.watch.silence({...f.plan(),cancel:id})
  await f.watch.markRead(f.snap().sequence)
  f.read=()=>({installed:true,status:resourceStatus(f.now,normalReadings)})
  await f.tick()
  await f.tick()
  assert.equal(f.snap().stats.open,0)
  assert.equal(f.snap().stats.unread,2)
  const recovery=f.snap().events.find(e=>e.openSeq===event.seq)
  assert.equal(recovery.acknowledgedAt,at)
  assert.equal(recovery.trigger.value,90)
  assert.equal(f.snap().events.find(e=>e.seq===event.seq).recovery.value,80)
  assert.deepEqual(f.notifications,[[{kind:'recovery',rule:'cpu'},{kind:'recovery',rule:'cpu'}]])
  await assert.rejects(f.watch.acknowledge(recovery.seq),/告警/)
})

test('maintenance validation rejects stale revisions, disabled rules, unknown targets and inverted times',async()=>{
  const f=await fixture(1)
  await f.watch.save(f.input())
  const ref={...f.plan(),end:f.now+60}
  for(const invalid of [{start:ref.end},{end:f.now},{end:Infinity},{rule:'cpu'},{rule:'__proto__'},{serverId:'ghost'},{revision:'old'}])
    await assert.rejects(f.watch.silence({...ref,...invalid}))
  await f.watch.silence({...ref,rule:'system',start:f.now+5})
  await f.tick(0)
  await f.tick()
  assert.equal(f.notifications.length,1,'end is exclusive')
  assert.equal(f.plan().silences.length,0)
})

test('read-only event diagnosis keeps historical thresholds and bounded same-device samples without exposing labels',async()=>{
  const {Diagnostics}=require('../electron/diagnostics.cjs')
  const f=await fixture(1)
  await f.watch.save(f.input(undefined,{thresholds:{disk:limits.disk}}))
  f.read=()=>({installed:true,status:resourceStatus(f.now)})
  await f.tick(0)
  await f.tick()
  const seq=f.snap().sequence
  await f.tick()
  const event=f.snap().events[0]
  assert.deepEqual(event.samples.map(p=>p.value),[93,93,93])
  const d=new Diagnostics(f.store,{},f.inspections,()=>f.now)
  const draft=await d.incident(seq)
  assert.match(draft.text,/历史告警/)
  assert.match(draft.text,/93%/)
  assert.doesNotMatch(draft.text,/private|node-|invalid|\/data|eth0|sshAgent/)
  await assert.rejects(d.incident(0),/失效/)
  f.read=()=>({installed:true,status:resourceStatus(f.now,normalReadings)})
  await f.tick()
  await f.tick()
  await assert.rejects(d.enqueue(draft.token,{}),/过期/)
  const recovered=await d.incident(f.snap().sequence)
  assert.match(recovered.text,/恢复读数 85%/)
  assert.match(recovered.text,/触发读数 93%/)
  const linked=await d.incident(f.snap().sequence,{related:true,counts:[2,0,1,0,0,1,0]})
  assert.match(linked.text,/前后 30 分钟内/)
  assert.match(linked.text,/空间不足 1 行/)
  assert.doesNotMatch(linked.text,/private|node-|invalid|\/data|eth0|sshAgent/)
  await assert.rejects(d.incident(seq,{counts:[1,'private',0,0,0,0,0]}),/日志计数无效/)
  for(let n=0;n<7;n++) await f.tick()
  await assert.rejects(d.enqueue(linked.token,{}),/过期/)
  assert.equal(f.snap().events[1].samples.length,5)
  assert.equal(f.snap().events[0].samples.length,7)
  const server=(await f.store.read()).servers[0]
  await f.store.update(data=>{data.servers[0].authorizationId='new'})
  assert.ok(server.id)
  await assert.rejects(d.incident(seq),/已变更/)
})

test('incident context is optional, bounded and bound to one authorized connection', async () => {
  const {incidentEvidence}=require('../electron/watch-incidents.cjs')
  const {logCounts,countSummary}=await import('../electron/incident-context.mjs')
  const row={seq:1,serverId:'private-name',authorizationId:'private-auth',connectionVersion:'private-version',
    planId:'private-plan',rule:'disk',kind:'alert',at:10000,since:10000,value:95,high:90,clear:80}
  const nearby={...row,seq:2,rule:'cpu',at:8200,value:76,source:'private-device'}
  const excluded=[{at:8199},{serverId:'other'},{authorizationId:'other'},{connectionVersion:'old'},{planId:'other'}]
  const counts=logCounts('private-session timeout timeout\r\nNo space left on /private')
  assert.equal(logCounts('  '),null)
  assert.equal(countSummary(counts),'本机选取的日志共 2 行 · 空间不足 1 行 · 超时 1 行')
  assert.throws(()=>countSummary([1,0,0,0,2,0,0]),/无效/)
  const text=incidentEvidence(row,[row,nearby,...excluded.map(patch=>({...nearby,...patch,value:23}))],counts)
  assert.match(text,/76%/)
  assert.doesNotMatch(text,/private|23%|timeout/)
  assert.doesNotMatch(incidentEvidence(row),/76%|日志/)
  const events=Array.from({length:9},(_,i)=>({...nearby,seq:i+2,at:10000+i}))
  assert.equal(incidentEvidence(row,events).split('76%').length-1,6)
})
