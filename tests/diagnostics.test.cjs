const { test } = require('node:test')
const assert = require('node:assert/strict')
const { Diagnostics } = require('../electron/diagnostics.cjs')
const { Inspections } = require('../electron/inspection.cjs')
const { forRenderer, connectionVersion } = require('../electron/store.cjs')
const { evidence } = require('../electron/evidence.cjs')
const { Collector } = require('../electron/collector.cjs')

const to = 1800000000, from = to - 100
const query = { from, to, entity: 'eth0' }
function history(metric, values) {
  return { from, to, entity: metric.startsWith('system.') ? 'host' : 'eth0', metric, stepSeconds: 5,
    points: values.map((value, i) => ({ time: from + i * 5, value, samples: 1, coverageSeconds: metric.startsWith('system.') ? 0 : 5 })) }
}
const systems = {
  load1: history('system.load1', [3, 4, 5]), load5: history('system.load5', [2, 3, 2]),
  load15: history('system.load15', [1, 1, 1]), MemAvailable: history('system.MemAvailable', [9, 8, 7]),
  MemTotal: history('system.MemTotal', [100, 100, 100])
}
const status = { protocol: 1, schema: 2, modules: { network: { available: true }, system: { available: true } }, config: { intervalSeconds: 5 }, lastSample: to }
function snapshot() {
  return { installed: true, rx: history('network.rx_bytes', [...Array(10).fill(10000), 4000000]),
    tx: history('network.tx_bytes', [500, 600]), entity: 'eth0', status }
}
function fixture() {
  const servers = [{ id: 'a', name: 'private label', port: 22, host: 'private.invalid', notes: 'secret-notes', user: 'private-user', configStatus: 'configured' }]
  const version = connectionVersion(servers[0])
  const store = { read: async () => ({ servers }) }
  const collector = {
    snapshot: async () => snapshot(),
    systemHistory: async (id, range, actual) => {
      assert.equal(id, 'a')
      assert.deepEqual(range, { from, to })
      assert.equal(actual, version)
      return structuredClone(systems)
    },
    workbench: { available: 12 },
    lightStatus: async () => ({ installed: true, status: { ...status, modules: { system: { available: false, error: 'sensitive log' } } } })
  }
  let now = to, queued
  const inspection = new Inspections(store, collector, () => {})
  const diagnostics = new Diagnostics(store, collector, inspection, () => now)
  const scheduler = { manual: async (value, options) => {
    assert.equal(options.diagnostic, true)
    assert.deepEqual(options.diagnosticContext.targets, [{ id:'a', version }])
    assert.equal(value.diagnosticContext, undefined)
    queued = value
    return { runId: 'test' }
  } }
  const prepare = async () => diagnostics.single((await diagnostics.snapshot('a', query, version)).view)
  return { servers, version, collector, diagnostics, prepare, scheduler, queued: () => queued, inspection, setTime: t => { now = t } }
}

test('screening uses comparable samples, separates gaps, reports raw load and never divides by missing totals', () => {
  const base = { ...snapshot(), from, to, interval: 5 }
  const result = evidence(base, systems)
  assert.equal(result.summary.load1.latest, 5)
  assert.equal(result.memory.latest, 7)
  assert.equal(result.summary.rx.seconds, 55)
  assert.equal(result.summary.load1.samples, 3)
  assert.match(result.text, /可用内存低于 10%/)
  assert.match(result.text, /1 分钟负载/)
  assert.match(result.text, /接收速率超过区间中位数/)
  const missing = structuredClone(systems)
  missing.load1.points[2].time += 30
  missing.MemAvailable.points[1].value = null
  missing.MemTotal.points[2].value = 0
  const partial = evidence(base, missing)
  assert.equal(partial.summary.load1.gaps, 1)
  assert.doesNotMatch(partial.text, /连续 3 个/)
  assert.throws(() => evidence({ ...base, rx: { ...base.rx, from: 1 } }, {}), /时间范围/)
  assert.throws(() => evidence({ ...base, rx: null, tx: null }, {}), /没有有效/)
})

test('monitoring tickets authorize only fresh observations, exact host, interface, period and immutable text', async () => {
  const f = fixture()
  const d = f.diagnostics
  const draft = await f.prepare()
  assert.equal(draft.entity, query.entity)
  assert.doesNotMatch(draft.text, /private|secret|eth0/)
  const approved = draft.text
  draft.text = 'edited request'
  await d.enqueue(draft.token, f.scheduler)
  assert.equal(f.queued().text, approved)
  await assert.rejects(d.enqueue(draft.token, f.scheduler), /已过期/)
  await assert.rejects(d.submit({ ...f.queued(), text: 'not reviewed' }, {}, {}, new AbortController().signal), /已过期/)
  f.setTime(to + 31)
  await assert.rejects(d.submit(f.queued(), {}, {}, new AbortController().signal), /已过期/)
  f.setTime(to)
  f.collector.snapshot = async () => ({ ...snapshot(), status: { ...status, lastSample: to - 61 } })
  assert.equal((await d.snapshot('a', query, f.version)).view, undefined)
  f.collector.snapshot = async () => ({ ...snapshot(), entity: 'wrong' })
  await assert.rejects(d.snapshot('a', query, f.version), /网卡/)
})

test('a changed and restored target invalidates a preview; data is checked again just before model submission', async () => {
  const f = fixture(), d = f.diagnostics
  const draft = await f.prepare()
  d.prune([{ ...f.servers[0], host: 'other.invalid' }])
  d.prune(f.servers)
  await assert.rejects(d.enqueue(draft.token, f.scheduler), /已过期/)
  await d.enqueue((await f.prepare()).token, f.scheduler)
  const calls = []
  const runtime = { home: '.', request: async method => { calls.push(method); f.servers[0].port = 2200; return { thread: { id: 'thread' } } } }
  await assert.rejects(d.submit(f.queued(), runtime, { resolveSettings: async (_, settings) => settings }, new AbortController().signal), /目标发生变化/)
  assert.deepEqual(calls, ['thread/start'])
})

test('the diagnostic turn is ephemeral, read-only, isolated from server tools and cannot be replayed', async () => {
  const f = fixture(), calls = []
  await f.diagnostics.enqueue((await f.prepare()).token, f.scheduler)
  const runtime = { home: '.', request: async (method, params) => { calls.push([method, params]); return { thread: { id: 'thread' }, sandbox: { type: 'readOnly', networkAccess: false }, approvalPolicy: 'never', turn: { id: 'turn' } } } }
  const submit = () => f.diagnostics.submit(f.queued(), runtime, { resolveSettings: async (_, value) => value }, new AbortController().signal)
  await submit()
  assert.equal(calls[0][1].ephemeral, true)
  assert.equal(calls[0][1].config['features.shell_tool'], false)
  for (const [,options] of calls) {
    assert.deepEqual(options.environments, [])
    assert.deepEqual(options.runtimeWorkspaceRoots, [])
  }
  assert.deepEqual(calls[0][1].dynamicTools, [])
  assert.equal(calls[1][1].approvalPolicy, 'never')
  assert.deepEqual(calls[1][1].sandboxPolicy, { type: 'readOnly', networkAccess: false })
  assert.equal(calls[1][1].input[0].text, f.queued().text)
  await assert.rejects(submit(), /已过期/)
})

test('group drafts refer to actual completed checks, excluding names, credentials, arbitrary errors and stale results', async () => {
  const f = fixture()
  const options = { requestId: 'request-a', groupId: '', members: f.servers.map(forRenderer), ids: ['a'] }
  const { rows } = await f.inspection.run(options)
  f.setTime(rows[0].checkedAt)
  const result = await f.diagnostics.group([{ ...rows[0], reason: 'untrusted' }])
  assert.match(result.text, /#1 · 采集异常/)
  assert.doesNotMatch(result.text, /private|untrusted|sensitive|secret/)
  await assert.rejects(f.diagnostics.group([{ id: 'a', requestId: 'wrong' }]), /过期/)
  f.setTime(rows[0].checkedAt + 301)
  await assert.rejects(f.diagnostics.enqueue(result.token, f.scheduler), /过期/)
})

test('system evidence collects exactly five fixed metrics for host on one pinned exec-only connection', async () => {
  let closed = 0
  const calls = []
  const wb = {
    open: async (...args) => { assert.equal(args[5], 'rev'); assert.ok(args[6].execOnly); return { id: 'test' } },
    close: () => { closed++ },
    command: async (_, cmd, raw) => {
      const q = JSON.parse(raw)
      assert.equal(cmd, '/usr/local/lib/serverloom-collector/collector query')
      assert.deepEqual([q.from, q.to, q.entity, q.op], [from, to, 'host', 'history'])
      calls.push(q.metric)
      return { code: 0, stdout: JSON.stringify({ protocol: 1, ok: true, data: systems[q.metric.slice(7)] }) }
    }
  }
  await new Collector(wb).systemHistory('a', { from, to, metric: 'arbitrary' }, 'rev')
  assert.deepEqual(calls, Object.keys(systems).map(key => 'system.' + key))
  assert.equal(closed, 1)
})

test('a replaced inspection invalidates review before enqueue and before dispatching a queued turn', async () => {
  const f = fixture()
  async function check(requestId) {
    const result = await f.inspection.run({ requestId, groupId: '', members: f.servers.map(forRenderer), ids: ['a'] })
    f.setTime(result.rows[0].checkedAt)
    return f.diagnostics.group(result.rows)
  }
  const first = await check('first')
  const next = await check('next')
  await assert.rejects(f.diagnostics.enqueue(first.token, f.scheduler), /过期/)
  assert.match(next.text, /连续两次需关注/)
  await f.diagnostics.enqueue(next.token, f.scheduler)
  await check('most-recent')
  await assert.rejects(f.diagnostics.submit(f.queued(), {}, {}, new AbortController().signal), /过期/)
})

test('suspend or edit and restore while a monitoring request is pending invalidates its data', async () => {
  const f = fixture(), d = f.diagnostics
  for (const reset of [() => d.reset(), () => { d.prune([{ ...f.servers[0], port: 2222 }]); d.prune(f.servers) }]) {
    f.collector.snapshot = async () => { reset(); return snapshot() }
    await assert.rejects(d.snapshot('a', query, f.version), /过期/)
    assert.equal(d.views.size, 0)
    assert.equal(d.pending.size, 0)
  }
})

test('the diagnostic summary is withheld if the runtime does not acknowledge read-only isolation', async () => {
  for (const sandbox of [undefined, { type:'workspaceWrite' }, { type:'readOnly', networkAccess:true }]) {
    const f = fixture(), calls = []
    await f.diagnostics.enqueue((await f.prepare()).token, f.scheduler)
    const runtime = { home: '.', request: async method => {
      calls.push(method)
      return { thread: { id:'thread' }, sandbox, approvalPolicy:'never' }
    } }
    await assert.rejects(f.diagnostics.submit(f.queued(), runtime, { resolveSettings:async (_,value)=>value }, new AbortController().signal), /未确认只读/)
    assert.deepEqual(calls,['thread/start'])
  }
})
