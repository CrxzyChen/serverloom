const { randomUUID } = require('node:crypto')
const { join } = require('node:path')
const { checkConnectionVersion, connectionVersion } = require('./store.cjs')
const { classifyStatus, visibleHealth, healthLabels, reviewAge } = require('./health.mjs')
const { currentEvent, incidentEvidence } = require('./watch-incidents.cjs')
const { evidence } = require('./evidence.cjs')
const { groupMembers, sameMembers } = require('./inspection.cjs')
const { turnOptions } = require('./copilot.cjs')

const stale = '诊断依据已过期或目标发生变化，请重新检查后再预览'
const seconds = () => Math.floor(Date.now() / 1000)
const expired = (ticket, now) => !ticket || ticket.expires < now || ticket.created > now + 5
function matches(ticket, servers) {
  if (ticket.groupId !== undefined && !sameMembers(ticket.frozen, groupMembers(servers, ticket.groupId))) return false
  return ticket.targets.every(target => {
    const current = servers.find(s => s.id === target.id)
    return current && connectionVersion(current) === target.version &&
      (target.authorizationId===undefined || target.authorizationId===(current.authorizationId||''))
  })
}
function targetOf(server) {
  return { id: server.id, name: server.name, host: server.host, port: server.port, version: connectionVersion(server) }
}

class Diagnostics {
  constructor(store, collector, inspections, clock = seconds) {
    Object.assign(this, { store, collector, inspections, clock })
    this.pending = new Set()
    this.views = new Map()
    this.drafts = new Map()
    this.approved = new Map()
  }
  reset() {
    this.pending.clear()
    this.views.clear()
    this.drafts.clear()
    this.approved.clear()
  }
  prune(servers) {
    if (servers) for (const query of this.pending) if (!matches(query, servers)) this.pending.delete(query)
    for (const map of [this.views, this.drafts, this.approved]) {
      for (const [key, ticket] of map) {
        if (expired(ticket, this.clock()) || (servers && !matches(ticket, servers))) map.delete(key)
      }
    }
  }
  async verify(ticket) {
    if (expired(ticket, this.clock())) throw new Error(stale)
    const data = await this.store.read(),{servers}=data
    if (ticket.eventSeq) {
      const event=currentEvent(data,ticket.eventSeq)
      if(event.at!==ticket.eventAt || event.recoveredAt!==ticket.recoveredAt)throw new Error(stale)
      if (ticket.related && ticket.text !== incidentEvidence(event, data.inspectionWatch.events, ticket.counts)) {
        throw new Error(stale)
      }
    }
    if (!matches(ticket, servers) || expired(ticket, this.clock()) ||
        ticket.checks?.some(row => this.inspections.latest.get(row.id) !== row)) throw new Error(stale)
    return servers
  }
  // The renderer receives a handle, never the ability to choose extra metrics, hosts or dates.
  async snapshot(serverId, query, version) {
    const pending = { targets: [{ id: serverId, version }] }
    this.pending.add(pending)
    try { return await this.loadSnapshot(serverId, query, version, pending) }
    finally { this.pending.delete(pending) }
  }
  async loadSnapshot(serverId, query, version, pending) {
    const server = (await this.store.read()).servers.find(s => s.id === serverId)
    if (!this.pending.has(pending)) throw new Error(stale)
    checkConnectionVersion(server, version)
    const result = await this.collector.snapshot(serverId, query, version)
    if (!this.pending.has(pending)) throw new Error(stale)
    const now = this.clock()
    this.prune()
    if (!result.installed || result.unavailable || !result.entity || (!result.rx && !result.tx)) return result
    const health = classifyStatus(result.status, now)
    if (health.state !== 'ok') return result
    const { from, to } = query
    if (![from, to].every(Number.isSafeInteger) || from >= to || from < 0 || to > now + 5 || now - to > health.maxAge) return result
    for (const [key, metric] of [['rx', 'network.rx_bytes'], ['tx', 'network.tx_bytes']]) {
      const series = result[key]
      if (series && (series.from !== from || series.to !== to || series.entity !== result.entity ||
          (series.metric != null && series.metric !== metric))) throw new Error('监控数据与所选时间或网卡不一致')
    }
    const ticket = {
      targets: [targetOf(server)], created: now, expires: Math.min(health.lastSample, to) + health.maxAge,
      from, to, entity: result.entity, rx: result.rx, tx: result.tx, interval: health.interval,
      system: result.status.modules?.system?.available === true
    }
    await this.verify(ticket)
    if (!this.pending.has(pending)) throw new Error(stale)
    const view = randomUUID()
    if (this.views.size >= 48) this.views.delete(this.views.keys().next().value)
    this.views.set(view, ticket)
    return { ...result, view, expires: ticket.expires }
  }
  issue(ticket, details = {}) {
    this.prune()
    if (expired(ticket, this.clock())) throw new Error(stale)
    const token = randomUUID()
    if (this.drafts.size >= 32) this.drafts.delete(this.drafts.keys().next().value)
    this.drafts.set(token, ticket)
    const { targets, text, expires, from, to, entity } = ticket
    return { token, targets, text, expires, from, to, entity, ...details }
  }
  async single(view) {
    const ticket = this.views.get(view)
    await this.verify(ticket)
    const target = ticket.targets[0]
    const systems = ticket.system ? await this.collector.systemHistory(target.id, { from: ticket.from, to: ticket.to }, target.version, AbortSignal.timeout(20000)) : {}
    await this.verify(ticket)
    if (ticket !== this.views.get(view)) throw new Error(stale)
    const { text, ...details } = evidence(ticket, systems)
    const { targets, created, expires, from, to, entity } = ticket
    return this.issue({ targets, created, expires, from, to, entity, text }, { ...details, systems })
  }
  async incident(seq, options = {}) {
    const data=await this.store.read()
    const event=currentEvent(data,seq)
    const server=data.servers.find(s=>s.id===event.serverId)
    const target={...targetOf(server),authorizationId:server.authorizationId||''}
    const now=this.clock()
    const related = options?.related === true
    const counts = options?.counts ?? null
    const text = incidentEvidence(event, related ? data.inspectionWatch.events : null, counts)
    const ticket={targets:[target],eventSeq:seq,eventAt:event.at,recoveredAt:event.recoveredAt,
      related, counts:counts?.slice(), created:now,expires:now+reviewAge,text}
    await this.verify(ticket)
    return this.issue(ticket)
  }
  async group(requests) {
    const { scope, latest, current } = this.inspections
    if (current || !scope || !Array.isArray(requests) || !requests.length || requests.length > 100 ||
        new Set(requests.map(row => row.id)).size !== requests.length) throw new Error('请先完成巡检，一次可选择 1–100 台')
    const { servers } = await this.store.read()
    if (this.inspections.current || this.inspections.scope !== scope) throw new Error(stale)
    const now = this.clock(), targets = [], checks = []
    let expires = now + reviewAge
    const lines = ['请仅根据以下分组巡检结果，按服务器编号列出处理优先级、共同现象、可能原因与只读核查建议。',
      '结果是采集状态快照。超时、未安装、无采样或时钟偏差不能证明主机离线。不得执行操作或调用工具。']
    for (const { id, requestId } of requests) {
      const row = latest.get(id)
      if (!row || row.requestId !== requestId || visibleHealth(row, now).state !== row.state || row.checkedAt > now + 5) throw new Error(stale)
      const server = servers.find(s => s.id === id)
      checkConnectionVersion(server, row.connectionVersion)
      targets.push(targetOf(server))
      checks.push(row)
      expires = Math.min(expires, row.checkedAt + reviewAge, row.state === 'ok' ? row.lastSample + row.maxAge : Infinity)
      lines.push('#' + targets.length + ' · ' + healthLabels[row.state] + ' · ' + row.reason +
        ' · 检查 ' + new Date(row.checkedAt * 1000).toISOString() +
        (row.lastSample ? ' · 末次采样 ' + new Date(row.lastSample * 1000).toISOString() : '') +
        (row.interval ? ' · 间隔 ' + row.interval + ' 秒' : '') +
        (row.change ? ' · 与 ' + new Date(row.previousAt * 1000).toISOString() + ' 相比，' + row.change : ''))
    }
    const ticket = { targets, checks, ...scope, text: lines.join('\n'), created: now, expires }
    if (!matches(ticket, servers)) throw new Error(stale)
    return this.issue(ticket)
  }
  async enqueue(token, scheduler) {
    const ticket = this.drafts.get(token)
    await this.verify(ticket)
    if (!this.drafts.delete(token)) throw new Error(stale)
    const conversationId = randomUUID()
    this.approved.set(conversationId, ticket)
    try {
      const diagnosticContext = {
        targets: ticket.targets.map(({ id, version }) => ({ id, version })),
        entity: ticket.entity, created: ticket.created, expires: ticket.expires
      }
      return await scheduler.manual({ conversationId, text: ticket.text }, { diagnostic: true, diagnosticContext })
    } catch (error) {
      this.approved.delete(conversationId)
      if (!expired(ticket, this.clock())) this.drafts.set(token, ticket)
      throw error
    }
  }
  async submit(value, runtime, copilot, signal) {
    // This grant is in memory, one-use and bound to the exact reviewed summary.
    const ticket = this.approved.get(value.conversationId)
    if (!ticket || value.text !== ticket.text || value.attachments?.length || value.serverId) throw new Error(stale)
    await this.verify(ticket)
    const settings = await copilot.resolveSettings(value.conversationId, { mode: 'default', permissionMode: 'readonly' }, 'readonly')
    if (settings.permissionMode !== 'readonly') throw new Error('无法确认只读权限')
    signal.throwIfAborted()
    const isolated = { environments: [], runtimeWorkspaceRoots: [] }
    const { thread, sandbox, approvalPolicy } = await runtime.request('thread/start', {
      ...isolated, ephemeral: true, dynamicTools: [], selectedCapabilityRoots: [],
      cwd: join(runtime.home, 'workspace'), approvalPolicy: 'never', sandbox: 'read-only',
      // Config overrides use dotted keys. Disabling environment access also
      // keeps the local workspace path out of the model's input.
      config: {
        web_search: 'disabled', 'features.shell_tool': false, 'features.unified_exec': false,
        'features.apps': false, 'features.plugins': false, 'features.hooks': false, 'features.memories': false,
        'features.multi_agent': false, 'features.browser_use': false, 'features.computer_use': false,
        'features.skip_host_skill_discovery': true, 'features.image_generation': false, 'features.view_image': false,
        'features.goals': false, 'features.sleep_tool': false
      },
      developerInstructions: '仅分析用户已审阅的固定监控摘要。不得访问其他文件、主机、网络或工具。用中文给出带依据的判断、局限和待核实项，不得声称已执行任何操作。'
    })
    await this.verify(ticket)
    if (!thread?.id || sandbox?.type !== 'readOnly' || sandbox.networkAccess !== false || approvalPolicy !== 'never') {
      throw new Error('运行时未确认只读和网络限制，未发送诊断摘要')
    }
    if (!this.approved.delete(value.conversationId)) throw new Error(stale)
    signal.throwIfAborted()
    const result = await runtime.request('turn/start', {
      threadId: thread.id, ...isolated, ...turnOptions(settings), input: [{ type: 'text', text: ticket.text, text_elements: [] }]
    })
    return { threadId: thread.id, turnId: result.turn.id, settings }
  }
}
module.exports = { Diagnostics }
