const { randomBytes, randomInt, randomUUID, timingSafeEqual } = require('node:crypto')
const { createServer, isIPv4 } = require('node:net')
const { networkInterfaces } = require('node:os')
const { performance } = require('node:perf_hooks')
const { Server, utils } = require('ssh2')
const qrcode = require('qrcode-generator')
const { targetsCurrent } = require('./store.cjs')

const LIFETIME_MS = 120_000
const SUBSYSTEM = 'nodetern-migration-v1'

function privateV4(ip) {
  return isIPv4(ip) && /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(ip)
}

function lanInterfaces(interfaces = networkInterfaces()) {
  return Object.entries(interfaces).flatMap(([name, addresses]) =>
    (addresses || []).filter(i => !i.internal && privateV4(i.address) && isIPv4(i.netmask) && i.netmask !== '0.0.0.0')
      .map(({ address, netmask }) => ({ name, address, netmask }))
  ).sort((a, b) => interfaceRank(a) - interfaceRank(b))
}

function interfaceRank({ name, netmask }) {
  if (/virtual|vmware|vethernet|vpn|tun|wsl/i.test(name) || ['255.255.255.252', '255.255.255.254', '255.255.255.255'].includes(netmask)) return 2
  return /wi-?fi|ethernet|wlan|无线|以太网/i.test(name) ? 0 : 1
}

function isNeighbor(local, remote) {
  if (!privateV4(remote) || !privateV4(local.address) || !isIPv4(local.netmask) || local.netmask === '0.0.0.0') return false
  const peer = remote.split('.'), mask = local.netmask.split('.')
  return local.address.split('.').every((part, i) => (part & mask[i]) === (peer[i] & mask[i]))
}

function drawQr(value) {
  const code = qrcode(0, 'M')
  code.addData(value, 'Byte')
  code.make()
  // Only the rendered, locally generated symbol reaches the renderer.
  return 'data:image/svg+xml;base64,' + Buffer.from(code.createSvgTag(5, 20)).toString('base64')
}

// Exactly one authenticated SSH subsystem. No shell, file server, forwarding, or permanent listener.
// The QR pins a per-offer public key and a random admission ticket, never the .servers passphrase.
class LanMigration {
  constructor(migration, { interfaces = lanInterfaces, now = () => performance.now(), render = drawQr } = {}) {
    this.migration = migration
    this.interfaces = interfaces
    this.now = now
    this.render = render
  }

  get active() { return !!this.current && !this.current.closed }

  valid(s) {
    if (s !== this.current || s.closed) return false
    if (this.now() >= s.deadline || Date.now() >= s.wallDeadline) {
      this.finish(s, 'expired')
      return false
    }
    return true
  }

  status(id) {
    const s = this.current
    if (!s || id !== s.id) return { phase: 'cancelled' }
    this.valid(s)
    const remainingMs = s.closed ? 0 : Math.max(0, Math.min(s.deadline - this.now(), s.wallDeadline - Date.now()))
    const state = { phase: s.phase, remainingMs }
    if (s.phase === 'confirm') Object.assign(state, { code: s.code, peer: s.socket.remoteAddress })
    if (s.message) state.message = s.message
    return state
  }

  finish(s, phase, message) {
    if (s.closed) return
    s.closed = true
    s.phase = phase
    s.message = message
    clearTimeout(s.timer)
    s.abort.abort()
    s.listener?.close()
    for (const socket of s.sockets) socket.destroy()
    s.sockets.clear()
    s.frame?.fill(0)
    s.ticket.fill(0)
    s.code = s.frame = s.channel = s.socket = s.listener = s.targets = null
  }

  cancel(id) {
    const s = this.current
    if (s && s.id === id) this.finish(s, 'cancelled')
  }

  stop() { if (this.current) this.cancel(this.current.id) }

  async start({ address, targets, includeKeys, includeNotes }) {
    if (this.active) throw new Error('请先结束当前扫码迁移')
    const local = this.interfaces().find(n => n.address === address)
    if (!local || !privateV4(address)) throw new Error('请选择本机可用的局域网地址')
    if (!Array.isArray(targets) || !targets.length || targets.length > 100 ||
        !targets.every(t => typeof t?.id === 'string' && typeof t.version === 'string') ||
        new Set(targets.map(t => t.id)).size !== targets.length ||
        typeof includeKeys !== 'boolean' || typeof includeNotes !== 'boolean') {
      throw new Error('请选择 1–100 台不同的服务器')
    }
    const key = utils.generateKeyPairSync('ed25519')
    const pin = Buffer.from(key.public.split(' ')[1], 'base64').toString('base64url')
    const s = this.current = {
      id: randomUUID(), phase: 'starting', local, targets, includeKeys, includeNotes,
      ticket: Buffer.from(randomBytes(32).toString('base64url')), sockets: new Set(),
      abort: new AbortController(), deadline: this.now() + LIFETIME_MS, wallDeadline: Date.now() + LIFETIME_MS
    }
    s.timer = setTimeout(() => this.finish(s, 'expired'), LIFETIME_MS).unref()
    try {
      const data = await this.migration.store.read()
      if (!this.valid(s) || !targetsCurrent(data, targets)) throw new Error('stale')
      const listener = s.listener = createServer(socket => this.accept(s, socket, key.private))
      listener.maxConnections = 4
      await new Promise((resolve, reject) => {
        listener.once('error', reject)
        listener.once('close', () => reject(new Error('cancelled')))
        listener.listen({ host: address, port: 0, exclusive: true }, resolve)
      })
      listener.on('error', () => this.finish(s, 'failed', '监听已中断，请检查局域网连接'))
      if (!this.valid(s)) throw new Error('cancelled')
      const value = [SUBSYSTEM, address, listener.address().port, pin, s.ticket.toString()].join(':')
      s.phase = 'waiting'
      return { id: s.id, qr: this.render(value), ...this.status(s.id) }
    } catch (error) {
      this.finish(s, 'failed')
      if (error.message === 'stale') throw new Error('所选连接已变化，请重新选择')
      throw new Error('无法启动扫码迁移，请检查网络和防火墙，或改用加密连接包')
    }
  }

  accept(s, socket, privateKey) {
    if (!this.valid(s) || s.socket || !isNeighbor(s.local, socket.remoteAddress)) return socket.destroy()
    s.sockets.add(socket)
    socket.on('error', () => socket.destroy())
    const handshake = setTimeout(() => socket.destroy(), 10_000).unref()
    socket.once('close', () => {
      clearTimeout(handshake)
      s.sockets.delete(socket)
      if (s.socket === socket) this.finish(s, 'failed', '手机已断开，请重新生成二维码')
    })
    const server = new Server({ hostKeys: [privateKey] }, client => {
      client.on('error', () => socket.destroy())
      client.on('authentication', ctx => {
        if (ctx.method === 'none') return ctx.reject(['password'])
        const password = ctx.method === 'password' ? Buffer.from(ctx.password) : null
        if (!this.valid(s) || s.socket || ctx.username !== 'nodetern' ||
            password?.length !== s.ticket.length || !timingSafeEqual(password, s.ticket)) {
          ctx.reject()
          socket.destroy()
          return
        }
        s.socket = socket
        s.ticket.fill(0)
        s.listener.close()
        for (const other of s.sockets) if (other !== socket) other.destroy()
        ctx.accept()
      })
      client.once('ready', () => {
        client.once('session', accept => {
          const session = accept()
          session.on('error', () => socket.destroy())
          session.once('subsystem', (open, reject, info) => {
            if (!this.valid(s) || info.name !== SUBSYSTEM || s.socket !== socket || s.channel) {
              reject()
              socket.destroy()
              return
            }
            const channel = s.channel = open()
            clearTimeout(handshake)
            channel.on('error', () => socket.destroy())
            channel.on('close', () => socket.destroy())
            // A single byte acknowledges successful authenticated bundle decoding, not a vault write.
            channel.on('data', bytes => {
              if (!this.valid(s)) return
              if (s.phase !== 'sending' || bytes.length !== 1 || bytes[0] !== 1) {
                return this.finish(s, 'failed', '手机未能验证连接包')
              }
              this.finish(s, 'received')
              this.migration.store.record({ kind: 'server', title: '手机已接收加密连接包',
                detail: s.count + ' 台服务器' }).catch(() => {})
            })
            s.phase = 'confirm'
            s.code = String(randomInt(1_000_000)).padStart(6, '0')
            channel.write(s.code, 'ascii')
          })
        })
      })
    })
    server.on('error', () => socket.destroy())
    server.injectSocket(socket)
  }

  async approve(id, code) {
    const s = this.current
    if (!s || s.id !== id || !this.valid(s) || s.phase !== 'confirm' || code !== s.code) {
      throw new Error('配对已失效，请重新扫码')
    }
    s.phase = 'preparing'
    s.count = s.targets.length
    const phrase = randomBytes(32).toString('base64url')
    let bundle
    try {
      bundle = await this.migration.export(s.targets.map(t => t.id), phrase, s.includeKeys, s.includeNotes,
        { targets: s.targets, signal: s.abort.signal })
      if (!this.valid(s)) return
      const fresh = await this.migration.store.read()
      if (!this.valid(s)) return
      if (!targetsCurrent(fresh, s.targets)) return this.finish(s, 'failed', '连接配置已变化，请重新选择服务器')
      // uint32be size, 43 bytes of random base64url passphrase, then the existing v1 encrypted bundle.
      const frame = s.frame = Buffer.alloc(47 + bundle.length)
      frame.writeUInt32BE(bundle.length)
      frame.write(phrase, 4, 'ascii')
      bundle.copy(frame, 47)
      s.phase = 'sending'
      s.channel.write(frame)
    } catch (error) {
      this.finish(s, 'failed', error.code === 'INVALID_MIGRATION_KEY'
        ? '私钥文件为空、无效或超过 64 KiB，请检查后重试'
        : '无法发送，请核对主机配置、指纹及私钥文件后重试')
    } finally {
      bundle?.fill(0)
    }
  }
}

module.exports = { LanMigration, lanInterfaces, isNeighbor }
