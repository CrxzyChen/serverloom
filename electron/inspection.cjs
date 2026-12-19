const { connectionVersion, targetsCurrent } = require('./store.cjs')
const { classifyStatus, changeSince } = require('./health.mjs')
const { readResources } = require('./resource-alerts.mjs')

function inspectStatus(status) {
  const health = classifyStatus(status)
  const { readings, upgrade } = readResources(status, health.checkedAt, health)
  if (upgrade) health.upgrade = true
  if (Object.keys(readings).length) health.readings = readings
  return health
}

function groupMembers(servers, groupId) {
  return servers.filter(server => groupId === null || (server.groupId || '') === groupId)
    .map(server => ({ id: server.id, version: connectionVersion(server), authorizationId: server.authorizationId || '', configured: server.configStatus === 'configured' }))
}
function sameMembers(frozen, members) {
  if (members.length !== frozen.size) return false
  return members.every(member => {
    const expected = frozen.get(member.id)
    if (typeof expected === 'string') return member.version === expected
    return !!expected && expected.version === member.version &&
      (expected.authorizationId === undefined || expected.authorizationId === member.authorizationId)
  })
}
function failure(error) {
  const message = error?.message || ''
  if (/timeout|timed out|超时/i.test(message)) return { state: 'timeout', reason: '连接或查询超时，稍后重试' }
  if (message.includes('12 个')) return { state: 'capacity', reason: '请先关闭闲置的 SSH 或文件标签' }
  if (/指纹|verification failed/i.test(message)) return { state: 'failed', hint: 'trust', reason: '主机指纹未通过核验，请检查 SSH 信任配置' }
  if (/authentication|agent|私钥/i.test(message)) return { state: 'failed', hint: 'auth', reason: '认证失败，请检查私钥或 SSH Agent' }
  return { state: 'failed', reason: '未取得状态，请重试或打开单机监控核对连接和采集服务' }
}

class Inspections {
  constructor(store, collector, emit, { timeout = 10000, blocked = () => false } = {}) {
    Object.assign(this, { store, collector, emit, timeout, blocked })
    this.current = null
    this.latest = new Map()
  }
  cancel(requestId, reason = '已取消') {
    const job = this.current
    if (!job || (requestId !== undefined && job.requestId !== requestId)) return
    job.reason = reason
    job.controller.abort(new Error(reason))
  }
  inventoryChanged(servers) {
    const job = this.current
    if (job && (job.review ? !targetsCurrent({ servers },[job.review]) : !sameMembers(job.frozen, groupMembers(servers, job.groupId))))
      this.cancel(job.requestId, '分组成员或连接已变化，请重新检查')
    if (this.scope && this.latest.size && !sameMembers(this.scope.frozen, groupMembers(servers, this.scope.groupId))) this.latest.clear()
  }
  async check(member, signal, evaluate = inspectStatus) {
    if (!member.configured) return { state: 'unconfigured', reason: '请先在服务器概览补全 SSH 信息' }
    const timed = new AbortController()
    const combined = AbortSignal.any([signal, timed.signal])
    const timer = setTimeout(() => timed.abort(new Error('查询超时')), this.timeout)
    let rejectAbort
    const interrupted = new Promise((_, reject) => { rejectAbort = () => reject(combined.reason) })
    combined.addEventListener('abort', rejectAbort, { once: true })
    try {
      combined.throwIfAborted()
      const result = await Promise.race([this.collector.lightStatus(member.id, member.version, combined), interrupted])
      if (!result.installed) return { state: 'absent', reason: '未检测到采集器，打开监控查看安装说明' }
      if (result.incompatible) return { state: 'incompatible', reason: '客户端与服务器查询协议不兼容' }
      return evaluate(result.status)
    } catch (error) { return failure(error) }
    finally {
      clearTimeout(timer)
      combined.removeEventListener('abort', rejectAbort)
    }
  }
  async run({ requestId, groupId, members, ids }) {
    if (typeof requestId !== 'string' || !/^[a-zA-Z0-9_-]{1,80}$/.test(requestId) ||
        !(groupId === null || typeof groupId === 'string') || !Array.isArray(members) || !members.length ||
        !Array.isArray(ids) || !ids.length || new Set(ids).size !== ids.length) throw new Error('巡检范围无效')
    const frozen = new Map(members.map(m => [m.id, { version:m.connectionVersion, authorizationId:m.authorizationId }]))
    if (members.length !== frozen.size || ids.some(id => !frozen.has(id))) throw new Error('巡检目标不属于此分组')
    this.cancel(undefined, '已开始新一轮巡检')
    const job = this.current = { requestId, groupId, frozen, controller: new AbortController() }
    const { signal } = job.controller
    let index = 0
    const rows = [], previous = new Map()
    const valid = () => {
      if (this.blocked() && !signal.aborted) this.cancel(requestId, '等待更新，巡检已停止')
      return this.current === job && !signal.aborted
    }
    const send = (member, result) => {
      const row = { requestId, id: member.id, connectionVersion: member.version, authorizationId: member.authorizationId, checkedAt: Math.floor(Date.now() / 1000), ...result }
      if (result.state !== 'running') {
        const last = previous.get(row.id)
        const change = changeSince(last, row)
        if (change) Object.assign(row, { change, previousAt: last.checkedAt })
        rows.push(row)
        this.latest.set(row.id, row)
      }
      this.emit({ method: 'inspection/row', params: row })
    }
    try {
      const data = await this.store.read()
      const snapshot = groupMembers(data.servers, groupId)
      if (!sameMembers(frozen, snapshot)) this.cancel(requestId, '分组成员或连接已变化，请重新检查')
      const selected = new Set(ids)
      const targets = snapshot.filter(member => selected.has(member.id))
      if (valid()) {
        if (this.scope?.groupId !== groupId || !sameMembers(this.scope.frozen, snapshot)) this.latest.clear()
        // Pin the inventory actually read, even for legacy callers that only
        // provided a connection hash. Reverting the connection creates a new pin.
        for (const member of snapshot) frozen.set(member.id, member)
        this.scope = { groupId, frozen }
        for (const id of selected) {
          previous.set(id, this.latest.get(id))
          this.latest.delete(id)
        }
      }
      const worker = async () => {
        while (valid() && index < targets.length) {
          const member = targets[index++]
          if (member.configured && !this.collector.workbench.available) {
            send(member, failure(new Error('12 个连接已满')))
            continue
          }
          send(member, { state: 'running' })
          const result = await this.check(member, signal)
          if (!valid()) return
          const current = await this.store.read()
          if (!valid()) return
          this.inventoryChanged(current.servers)
          if (valid()) send(member, result)
        }
      }
      const count = Math.min(3, Math.max(1, this.collector.workbench.available), targets.length)
      await Promise.all(Array.from({ length: count }, worker))
      return { requestId, rows, cancelled: signal.aborted, reason: job.reason }
    } finally {
      if (!signal.aborted) job.controller.abort()
      if (this.current === job) this.current = null
    }
  }
}
module.exports = { Inspections, groupMembers, sameMembers, failure }
