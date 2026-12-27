const { test } = require('node:test')
const assert = require('node:assert/strict')
const { once } = require('node:events')
const { Server } = require('node:net')
const { Client } = require('ssh2')
const { LanMigration, lanInterfaces, isNeighbor } = require('../electron/lan-migration.cjs')
const { Migration, unseal } = require('../electron/migration.cjs')
const { pinTarget } = require('../electron/store.cjs')

const address = '192.168.51.4'
const local = { name: 'Wi-Fi', address, netmask: '255.255.255.0' }

// Redirect only this test process's listener to loopback. Production never binds a wildcard.
async function fixture(t, { names = ['app', 'db'], includeNotes = false, ...options } = {}) {
  const listen = Server.prototype.listen
  t.mock.method(Server.prototype, 'listen', function (config, done) {
    assert.equal(config.host, address)
    this.prependListener('connection', socket =>
      Object.defineProperty(socket, 'remoteAddress', { value: '192.168.51.7' }))
    return listen.call(this, { ...config, host: '127.0.0.1' }, done)
  })
  const servers = names.map(name => ({
    id: name, name, host: name + '.invalid', port: 22, user: 'demo', group: '测试',
    authType: 'sshAgent', notes: includeNotes ? name + ' ' + 'a'.repeat(1000) : 'private note', authorizationId: 'auth-' + name
  }))
  const records = []
  const store = { read: async () => ({ servers }), record: async row => { records.push(row) } }
  let reads = 0
  const migration = new Migration(store, '', async () => { reads++; return [] })
  const lan = new LanMigration(migration, { interfaces: () => [local], render: text => text, ...options })
  t.after(() => lan.stop())
  const request = { address, targets: servers.map(pinTarget), includeKeys: false, includeNotes }
  const offer = await lan.start(request)
  const [name, host, port, pin, ticket] = offer.qr.split(':')
  assert.equal(name, 'nodetern-migration-v1')
  assert.equal(host, address)
  assert.equal(Buffer.from(pin, 'base64url').length, 51)
  assert.equal(Buffer.from(ticket, 'base64url').length, 32)
  const connect = async (overrides = {}) => {
    const c = new Client()
    t.after(() => c.destroy())
    c.on('error', () => {})
    const ready = once(c, 'ready')
    c.connect({ host: '127.0.0.1', port: Number(port), username: 'nodetern', password: ticket,
      hostVerifier: key => key.toString('base64url') === pin, readyTimeout: 2200, ...overrides })
    await ready
    return c
  }
  const attach = async () => {
    const c = await connect()
    const channel = await new Promise((resolve, reject) => c.subsys(name, (err, ch) => err ? reject(err) : resolve(ch)))
    channel.on('error', () => {})
    const [data] = await once(channel, 'data')
    const code = data.toString('ascii')
    assert.match(code, /^\d{6}$/)
    assert.equal(lan.status(offer.id).code, code)
    return { channel, code }
  }
  return { lan, request, offer, id: offer.id, connect, attach, records, servers, migration, reads: () => reads }
}

test('LAN address selection omits public, link-local, loopback and unrelated networks', () => {
  const candidates = ['0.0.0.0', '192.168.51.4', '10.0.3.1', '172.16.255.1', '172.32.0.1', '127.0.0.1',
    '169.254.30.3', '::1', 'sample.invalid', '203.0.113.7'].map(address => ({ address, netmask: local.netmask }))
  assert.deepEqual(lanInterfaces({ wifi: candidates }).map(row => row.address), [address, '10.0.3.1', '172.16.255.1'])
  assert.ok(isNeighbor(local, '192.168.51.7'))
  for (const remote of ['192.168.52.7', '::ffff:192.168.51.7', '192.168.51.256', 'example.invalid', '127.0.0.1']) {
    assert.equal(isNeighbor(local, remote), false)
  }
})

test('QR only carries a one-time ticket and a pinned key; approval is bound to this device', async t => {
  const { lan, id, offer, attach, records, request, reads, connect } = await fixture(t)
  assert.doesNotMatch(offer.qr, /invalid|private note|PRIVATE KEY/)
  assert.equal(lan.status(id).phase, 'waiting')
  await assert.rejects(lan.start(request))
  await assert.rejects(lan.approve(id, undefined))
  assert.equal(reads(), 0)
  await assert.rejects(connect({ password: 'x'.repeat(43) }))
  assert.equal(lan.status(id).phase, 'waiting')
  const { channel, code } = await attach()
  await assert.rejects(connect())
  await assert.rejects(lan.approve(id, 'wrong'))
  await assert.rejects(lan.approve('stale', code))
  assert.equal(reads(), 0)
  const packet = once(channel, 'data')
  await lan.approve(id, code)
  await assert.rejects(lan.approve(id, code))
  const [frame] = await packet
  assert.equal(frame.readUInt32BE(), frame.length - 47)
  assert.equal(frame.includes('app.invalid'), false)
  const body = await unseal(frame.subarray(47), frame.subarray(4, 47).toString('ascii'))
  assert.deepEqual(body.servers.map(s => s.config.name), ['app', 'db'])
  assert.ok(body.servers.every(s => !s.privateKey && !s.config.notes))
  assert.equal(records.length, 0)
  const done = once(channel, 'close')
  channel.write(Buffer.from([1]))
  await done
  assert.equal(lan.status(id).phase, 'received')
  assert.equal(lan.active, false)
  assert.equal(records.length, 1)
  assert.doesNotMatch(JSON.stringify(records), /invalid|private note|192\.168|ticket/)
  await assert.rejects(connect())
})

test('one scan transfers 100 selected hosts in order across multiple SSH packets', { timeout: 12000 }, async t => {
  const names = Array.from({ length: 100 }, (_, i) => 'node-' + (i + 1))
  const { lan, id, offer, attach, records, servers } = await fixture(t, { names, includeNotes: true })
  assert.doesNotMatch(offer.qr, /node-\d+|invalid/)
  const { channel, code } = await attach()
  channel.pause()
  await lan.approve(id, code)
  const chunks = []
  let received = 0, length = 0
  // Keep the channel open to acknowledge the fully authenticated packet.
  for await (const part of channel.iterator({ destroyOnReturn: false })) {
    chunks.push(part)
    received += part.length
    if (!length && received >= 4) length = Buffer.concat(chunks).readUInt32BE() + 47
    if (length && received >= length) break
  }
  assert.equal(received, length)
  assert.ok(length > 65536)
  const frame = Buffer.concat(chunks)
  const body = await unseal(frame.subarray(47), frame.subarray(4, 47).toString('ascii'))
  assert.deepEqual(body.servers.map(s => s.config.name), names)
  assert.deepEqual(body.servers.map(s => s.config.notes), servers.map(s => s.notes))
  channel.resume()
  const done = once(channel, 'close')
  channel.write(Buffer.from([1]))
  await done
  assert.equal(records.length, 1)
  assert.equal(records[0].detail, '100 台服务器')
})

test('expired, cancelled or superseded requests cannot send and leave no persistent port', async t => {
  let now = 0
  const { lan, id, request, connect, reads } = await fixture(t, { now: () => now })
  now = 120000
  assert.equal(lan.status(id).phase, 'expired')
  await assert.rejects(connect())
  const next = await lan.start(request)
  lan.cancel(id)
  assert.equal(lan.status(next.id).phase, 'waiting')
  lan.cancel(next.id)
  assert.equal(lan.status(next.id).phase, 'cancelled')
  for (const value of [
    { targets: [] }, { targets: Array(101).fill(request.targets[0]) }, { includeKeys: 'true' },
    { targets: [request.targets[0], request.targets[0]] }, { targets: [{ id: 'bad', version: 'stale' }] },
    { address: '0.0.0.0' }, { address: '127.0.0.1' }, { address: '192.168.51.8' }
  ]) await assert.rejects(lan.start({ ...request, ...value }))
  assert.equal(reads(), 0)
  assert.equal(lan.active, false)
})

test('replacing the SSH identity between scanning and approval fails closed', async t => {
  const { lan, id, attach, servers, reads } = await fixture(t)
  const { code } = await attach()
  servers[0].privateKeyPath = 'changed'
  await lan.approve(id, code)
  assert.equal(lan.status(id).phase, 'failed')
  assert.equal(reads(), 0)
})

test('cancellation while encrypting never releases the completed bundle', async t => {
  const { lan, id, attach, migration } = await fixture(t)
  const { channel, code } = await attach()
  const sent = []
  channel.on('data', bytes => sent.push(bytes))
  const closed = once(channel, 'close')
  let release
  migration.export = () => new Promise(resolve => { release = resolve })
  const approving = lan.approve(id, code)
  lan.cancel(id)
  const bytes = Buffer.alloc(96, 1)
  release(bytes)
  await approving
  await closed
  assert.deepEqual(sent, [])
  assert.ok(bytes.every(b => !b))
  assert.equal(lan.status(id).phase, 'cancelled')
})

test('an authenticated peer cannot open a terminal or request a different subsystem', async t => {
  const { connect, id, lan, reads } = await fixture(t)
  const client = await connect()
  const rejected = new Promise(resolve => client.exec('unused', error => resolve(!!error)))
  assert.equal(await rejected, true)
  assert.equal(lan.status(id).phase, 'waiting')
  assert.equal(reads(), 0)
})

test('timeout while waiting for the user closes the only channel without reading a key', async t => {
  let time = 0
  const { lan, id, attach, reads } = await fixture(t, { now: () => time })
  const { channel, code } = await attach()
  const closed = once(channel, 'close')
  time += 120000
  await assert.rejects(lan.approve(id, code))
  await closed
  assert.equal(lan.status(id).phase, 'expired')
  assert.equal(reads(), 0)
})

test('a target edit during bundle creation suppresses transmission', async t => {
  const { lan, id, attach, servers, migration } = await fixture(t)
  const { channel, code } = await attach()
  const data = []
  channel.on('data', bytes => data.push(bytes))
  const closed = once(channel, 'close')
  migration.export = async () => {
    servers[0].user = 'different'
    return Buffer.alloc(512)
  }
  await lan.approve(id, code)
  await closed
  assert.equal(lan.status(id).phase, 'failed')
  assert.deepEqual(data, [])
})

test('production symbol is a local image, and no endpoint data appears in the status', async t => {
  const { lan, request } = await fixture(t)
  lan.stop()
  const real = new LanMigration(lan.migration, { interfaces: () => [local] })
  t.after(() => real.stop())
  const result = await real.start(request)
  assert.match(result.qr, /^data:image\/svg\+xml;base64,/)
  assert.doesNotMatch(Buffer.from(result.qr.split(',')[1], 'base64').toString(), /invalid|ticket|<script|nodetern-migration/)
  assert.deepEqual(Object.keys(real.status(result.id)).sort(), ['phase', 'remainingMs'])
})
