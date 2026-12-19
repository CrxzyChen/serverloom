import { healthLabels, visibleHealth } from './health.mjs'
import { backgroundHealth, watchRules } from './inspection-alerts.mjs'
import { formatReading, resourceKeys, summarizeResources } from './resource-alerts.mjs'

export const stages = { open: '待处理', working: '处理中', review: '待复查' }
export const verdicts = {
  clear: '本次达到恢复条件', high: '仍有异常', between: '尚未达到恢复条件',
  missing: '缺少原指标或来源', unknown: '无法核实', repeated: '没有更新的采样'
}

export const pin = s => JSON.stringify([s.id, s.connectionVersion, s.authorizationId || ''])
export const matchesEvent = (e, s) => !!s && e.serverId === s.id && e.connectionVersion === s.connectionVersion &&
  (e.authorizationId || '') === (s.authorizationId || '')

// A sequence can be reused after restoring a snapshot. Pin the exact incident,
// including its authorization, opening time and original device (disk or NIC).
export function incidentKey(e) {
  const seq = e.kind === 'recovery' ? e.openSeq : e.seq
  if (!Number.isSafeInteger(seq) || seq < 1 || !Number.isSafeInteger(e.since) || !Object.hasOwn(watchRules, e.rule)) return ''
  return JSON.stringify([e.planId, e.serverId, e.connectionVersion, e.authorizationId || '', e.rule, e.source || '', e.since, seq])
}

export function activeEvents(plan, target, server, bySeq) {
  if (!target || target.invalid || !server || target.id !== server.id || target.connectionVersion !== server.connectionVersion) return []
  const result = []
  for (const [rule, state] of Object.entries(target.rules)) {
    if (!state.since || !Object.hasOwn(watchRules, rule)) continue
    const ref = {
      planId: plan.id, serverId: target.id, connectionVersion: target.connectionVersion,
      authorizationId: server.authorizationId || '', rule, source: state.source, since: state.since,
      at: state.since, seq: state.openSeq, kind: 'alert', intervalMinutes: plan.intervalMinutes,
      acknowledgedAt: state.acknowledgedAt
    }
    const found = bySeq.get(state.openSeq)
    // An open incident can outlive the 200-item feed.
    if (found && (found.recoveredAt || found.kind !== 'alert' || incidentKey(found) !== incidentKey(ref))) continue
    result.push(found || { ...ref, ...state.trigger, synthetic: true })
  }
  return result.sort((a,b) => a.since - b.since)
}

export function workflow(state, key) {
  const rows = (state.actions || []).filter(a => a.key === key)
  return {
    head: rows.at(-1)?.id || '',
    stage: rows.findLast(a => a.stage)?.stage || 'open',
    result: rows.findLast(a => a.verdict)
  }
}

export function describeReview(record, rule) {
  if (!record) return ''
  let label = verdicts[record.verdict] || verdicts.unknown
  if (Number.isFinite(record.value)) label += ' · ' + formatReading(rule, record.value, record)
  if (Number.isFinite(record.peak) && record.peak > record.value) label += ' · 最高 ' + formatReading(rule, record.peak, record)
  if (record.verdict === 'unknown' && record.state !== 'ok' && healthLabels[record.state]) label += ' · ' + healthLabels[record.state]
  return label
}

// This is an observation only. It never mutates the schedule's watermarks,
// threshold counters, acknowledgements, or notification delivery state.
export function assessReview(row, key, rule, lastReview = 0) {
  const check = row.checks?.[key]
  const verdict = { verdict: 'unknown', state: row.state }
  if (!check) return { ...verdict, verdict: row.state === 'ok' ? 'missing' : 'unknown' }
  if (!check.stamp || !Number.isSafeInteger(check.stamp)) return verdict
  const stamp = check.stamp
  if (stamp <= Math.max(rule.sample || 0, lastReview)) return { ...verdict, verdict: 'repeated' }
  if (resourceKeys.includes(key)) {
    const value = rule.source ? check.values?.get(rule.source) : check.value
    if (!Number.isFinite(value) || check.partial || row.state !== 'ok') return { ...verdict, verdict: 'missing' }
    Object.assign(verdict, { value, high: check.high, clear: check.clear, peak: check.value })
  }
  const result = check.failed === true ? 'high' :
    check.failed === false && row.state === 'ok' ? 'clear' : 'between'
  return { ...verdict, stamp, verdict: result }
}

// Home's restart cache contains only numbers and closed state names. It must
// not include raw device names, diagnostics, connection fields or AI tickets.
export function cachedInspection(row) {
  if (!row || !Number.isSafeInteger(row.checkedAt) || row.checkedAt <= 0 ||
      !Object.hasOwn(healthLabels, row.state) || ['running','pending','cancelled'].includes(row.state)) return null
  const kept = { state:row.state, checkedAt:row.checkedAt, cached:true }
  if (Number.isSafeInteger(row.lastSample) && row.lastSample > 0) kept.lastSample=row.lastSample
  if (row.state === 'ok') {
    const readings = {}
    for (const key of resourceKeys) {
      const r = row.readings?.[key]
      if (Number.isFinite(r?.value) && r.value >= 0) readings[key]={value:r.value, partial:!!r.partial}
    }
    if (Object.keys(readings).length) kept.readings=readings
  }
  return kept
}

export function fleetRows(servers, snapshot, manual, favorites, now) {
  const bindings = new Map()
  for (const plan of snapshot.plans) for (const target of plan.targets) bindings.set(target.id,{ plan,target })
  const bySeq = new Map(snapshot.events.map(e => [e.seq, e]))
  const latest = new Map(), checks = new Map()
  for (const row of snapshot.actions || []) {
    if (row.stage) latest.set(row.key,row.stage)
    if (row.verdict) checks.set(row.key,row)
  }
  return servers.map(server => {
    const { plan, target } = bindings.get(server.id) || {}
    const invalid = target && (target.invalid || target.connectionVersion !== server.connectionVersion)
    const key = pin(server)
    const cached = manual.get(key)
    const last = invalid ? null : target?.last
    const useManual = !!cached && (!last || cached.checkedAt >= last.checkedAt)
    const raw = useManual ? cached : last
    const checked = visibleHealth(raw?.state === 'ok' && !raw.maxAge ? { ...raw, maxAge:30 } : raw, now)
    const health = raw?.cached && checked.state !== 'clock' ? { ...checked, state:'expired' } : checked
    const state = server.configStatus !== 'configured' ? 'unconfigured' : health?.state || 'pending'
    const limits = invalid ? null : plan?.thresholds
    const { exceeded, incomplete, label } = summarizeResources(health, limits)
    const issues = activeEvents(plan,target,server,bySeq).map(e => ({
      ...e, stage: latest.get(incidentKey(e)) || 'open', result: checks.get(incidentKey(e)), progress: target.rules[e.rule].count
    }))
    const planProblem = invalid ? '连接已变更' : !plan ? '' : !plan.enabled ? '计划已暂停' :
      snapshot.paused || snapshot.held ? '调度已暂停' : snapshot.offline ? '本机离线' :
      ({ clock:'时钟待核对', late:'自动检查延迟', waiting:'待首次自动检查' }[backgroundHealth(plan,now)] || '')
    const alert = issues.length > 0 || state === 'fault' || (state === 'ok' && exceeded)
    const review = state !== 'ok' || incomplete || !!planProblem && !useManual
    const bucket = alert ? 'alert' : review ? 'review' : 'ok'
    const status = raw?.cached && state === 'expired' ? '上次检查 · 待刷新' :
      state === 'ok' && label ? label : healthLabels[state] || '待核对'
    const lastGood = Math.max(target && !invalid ? target.lastGoodSample || 0 : 0,
      raw?.state === 'ok' ? raw.lastSample || 0 : 0)
    return { key, server, plan, favorite: favorites.has(key), useManual, health, issues, status, bucket, lastGood, planProblem, limits }
  }).sort((a,b) => ({alert:0,review:1,ok:2}[a.bucket] - {alert:0,review:1,ok:2}[b.bucket]) ||
    b.issues.length - a.issues.length || Number(b.favorite)-Number(a.favorite) ||
    a.server.name.localeCompare(b.server.name,'zh-CN'))
}
