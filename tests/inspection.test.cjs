const { test } = require('node:test')
const assert = require('node:assert/strict')
const { Inspections } = require('../electron/inspection.cjs')
const { classifyStatus, visibleHealth } = require('../electron/health.mjs')
const { Collector } = require('../electron/collector.cjs')
const { forRenderer } = require('../electron/store.cjs')

const now = Math.floor(Date.now() / 1000)
function status(change = {}) {
  return { version: '0.1.0-alpha.3', protocol: 1, schema: 2, lastSample: now,
    config: { intervalSeconds: 5, modules: ['system', 'network'] },
    modules: { system: { available: true }, network: { available: true } }, ...change }
}
function setup({ count = 10, occupied = 0, timeout = 250, read, blocked } = {}) {
  const servers = Array.from({ length: count }, (_, index) =>
    ({ id: String(index), host: 'host' + index + '.invalid', groupId: 'pool', configStatus: 'configured' }))
  const options = { requestId: 'one', members: servers.map(forRenderer), groupId: 'pool', ids: servers.map(s => s.id) }
  const events = [], started = []
  let active = 0, peak = 0
  const store = { read: async () => ({ servers }) }
  const collector = {
    workbench: { get available() { return 12 - occupied - active } },
    async lightStatus(id, version, signal) {
      started.push(id)
      active++
      peak = Math.max(peak, active)
      try {
        if (read) return await read(id, signal)
        await new Promise(resolve => setImmediate(resolve))
        if (id === '6') return { installed: true, status: status({ modules: { system: { available: false } } }) }
        if (id === '7') return { installed: true, status: status({ lastSample: now - 120 }) }
        if (id === '8') return { installed: false }
        if (id === '9') throw new Error('SSH timeout')
        return { installed: true, status: status() }
      } finally { active-- }
    }
  }
  const jobs = new Inspections(store, collector, event => events.push(event.params), { timeout, blocked })
  return { jobs, options, servers, events, started, peak: () => peak, active: () => active }
}

test('freshness is separate from errors, incomplete samples, missing modules and clock skew', () => {
  const state = change => classifyStatus(status(change), now).state
  assert.equal(state({}), 'ok')
  assert.equal(state({ lastSample: 0 }), 'empty')
  assert.equal(state({ protocol: 2 }), 'incompatible')
  assert.equal(state({ schema: 3 }), 'incompatible')
  assert.equal(state({ lastSample: now + 1000 }), 'clock')
  assert.equal(state({ lastSample: now + 5 }), 'ok')
  const ahead = classifyStatus(status({ lastSample: now + 15 }), now)
  assert.equal(ahead.state, 'clock')
  assert.match(ahead.reason, /晚 15 秒/)
  assert.match(classifyStatus(status({ lastSample: -1 }), now).reason, /时间无效/)
  assert.equal(state({ lastSample: now - 31 }), 'stale')
  assert.equal(state({ lastSample: now - 100, config: { intervalSeconds: 60 } }), 'ok')
  assert.equal(state({ modules: {} }), 'unknown')
  assert.equal(state({ modules: { system: { available: false, error: 'private detail' } }, lastSample: now - 1000 }), 'fault')
  assert.equal(state({ error: 'low_disk_space' }), 'fault')
  assert.equal(visibleHealth(classifyStatus(status(), now), now + 31).state, 'expired')
})

test('ten-host group streams scoped rows, then retries only the selected failed host', async () => {
  const f = setup()
  const result = await f.jobs.run(f.options)
  assert.equal(result.cancelled, false)
  assert.equal(f.peak(), 3)
  assert.equal(f.active(), 0)
  assert.equal(f.events.length, 20)
  assert.ok(f.events.every(e => e.requestId === 'one' && e.connectionVersion === f.options.members[Number(e.id)].connectionVersion))
  assert.deepEqual(result.rows.map(r => r.state).sort(), [...Array(6).fill('ok'), 'fault', 'stale', 'absent', 'timeout'].sort())
  const retried = await f.jobs.run({ ...f.options, requestId: 'two', ids: ['9'] })
  assert.deepEqual(retried.rows.map(r => r.id), ['9'])
  assert.equal(f.started.length, 11)
  await assert.rejects(f.jobs.run({ ...f.options, ids: ['unrelated'] }), /不属于/)
})

test('inspection respects existing interactive slots and reports a full pool without probing', async () => {
  const f = setup({ occupied: 11 })
  await f.jobs.run(f.options)
  assert.equal(f.peak(), 1)
  const full = setup({ occupied: 12 })
  assert.ok((await full.jobs.run(full.options)).rows.every(r => r.state === 'capacity'))
  assert.equal(full.started.length, 0)
})

test('timeouts release a worker even with a silent peer; cancellation and an update stop new starts', async () => {
  const pending = () => new Promise(() => {})
  const timeout = setup({ count: 2, timeout: 20, read: pending })
  assert.ok((await timeout.jobs.run(timeout.options)).rows.every(row => row.state === 'timeout'))
  const f = setup({ read: pending })
  const run = f.jobs.run(f.options)
  await new Promise(resolve => setImmediate(resolve))
  f.jobs.cancel('one')
  assert.equal((await run).cancelled, true)
  assert.equal(f.started.length, 3)
  assert.ok(f.events.every(row => row.state === 'running'))
  let hold = false
  const up = setup({ blocked: () => hold, read: async () => { hold = true; return { installed: false } } })
  const blocked = await up.jobs.run(up.options)
  assert.equal(blocked.cancelled, true)
  assert.equal(up.started.length, 1)
  assert.equal(blocked.rows.length, 0)
})

test('editing then restoring a connection or changing groups discards late responses', async () => {
  let resolve
  const f = setup({ count: 1, read: () => new Promise(r => { resolve = r }) })
  const run = f.jobs.run(f.options)
  await new Promise(r => setImmediate(r))
  f.jobs.inventoryChanged([{ ...f.servers[0], host: 'other.invalid' }])
  f.jobs.inventoryChanged(f.servers)
  resolve({ installed: true, status: status() })
  const result = await run
  assert.ok(result.cancelled)
  assert.equal(result.rows.length, 0)
  f.servers[0].groupId = 'another'
  assert.equal((await f.jobs.run(f.options)).cancelled, true)
  assert.equal(f.started.length, 1)
})

test('inspection uses only the fixed installation probe and read-only status, even on errors', async () => {
  let closed = 0, failed = false
  const calls = []
  const workbench = {
    open: async (...args) => { assert.ok(args[6].execOnly); return { id: 's' } },
    close: () => { closed++ },
    command: async (_, cmd, input) => {
      calls.push(cmd)
      if (cmd.startsWith('if [ -x')) return { code: 0, stdout: 'installed' }
      assert.equal(cmd, '/usr/local/lib/serverloom-collector/collector query')
      assert.deepEqual(JSON.parse(input), { protocol: 1, op: 'status' })
      if (failed) throw new Error('no data')
      return { code: 0, stdout: JSON.stringify({ protocol: 1, ok: true, data: status() }) }
    }
  }
  const collector = new Collector(workbench)
  const run = () => collector.lightStatus('a', 'version-a', new AbortController().signal)
  assert.equal((await run()).status.protocol, 1)
  failed = true
  await assert.rejects(run(), /no data/)
  assert.equal(closed, 2)
  assert.equal(calls.length, 4)
  assert.doesNotMatch(calls.join(' '), /sudo|journalctl|install\.sh|systemctl/)
})

test('cancel keeps completed results available for review and drops unfinished checks', async () => {
  const f = setup({ count: 3, read: id => id === '0' ? { installed: true, status: status() } : new Promise(()=>{}) })
  const job = f.jobs.run(f.options)
  await new Promise(resolve => setImmediate(resolve))
  f.jobs.cancel(f.options.requestId)
  const done = await job
  assert.equal(done.cancelled, true)
  assert.deepEqual([...f.jobs.latest.keys()], ['0'])
  assert.equal(f.jobs.latest.get('0'), done.rows[0])
  f.servers[2].host = 'changed.invalid'
  f.jobs.inventoryChanged(f.servers)
  assert.equal(f.jobs.latest.size, 0)
})

test('change markers require comparable states on the same target, never infer recovery from unknowns', async () => {
  let kind = 'ok'
  const f = setup({ count: 1, read: async () => {
    if (kind === 'timeout') throw new Error('timeout')
    return { installed: true, status: status(kind === 'ok' ? {} : { error: 'fault' }) }
  } })
  const check = async value => {
    kind = value
    return (await f.jobs.run({ ...f.options, requestId: 'check-' + f.started.length })).rows[0]
  }
  assert.equal((await check('ok')).change, undefined)
  assert.equal((await check('error')).change, '新增异常')
  const twice = await check('error')
  assert.equal(twice.change, '连续两次需关注')
  assert.equal(visibleHealth(twice, twice.checkedAt + 301).state, 'expired')
  assert.equal((await check('timeout')).change, undefined)
  assert.equal((await check('ok')).change, undefined)
  await check('error')
  assert.equal((await check('ok')).change, '本次采集正常')
})
