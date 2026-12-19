import { classifyStatus } from './health.mjs'
import { resources, resourceKeys, readResources } from './resource-alerts.mjs'

// Keep only fixed rules, typed readings, local device labels and timestamps.
// Never copy a collector's free-form error or complete status into the ledger.
export const watchIntervals = [1, 3, 5, 10, 15, 30, 60, 120, 360, 720, 1440]
export const watchRules = {
  system: '系统模块异常',
  network: '网络模块异常',
  storage: '采样或存储异常',
  stale: '采样过期',
  query: '连续查询失败',
  ...Object.fromEntries(resourceKeys.map(key => [key, resources[key].title]))
}
export const threshold = rule => rule === 'query' ? 3 : 2
export const notificationLabels = {
  local: '仅应用内记录',
  muted: '已静默',
  unsupported: '系统通知不可用',
  pending: '尚未确认提交',
  posted: '已提交系统',
  failed: '提交系统失败'
}

// Never promote a legacy or manual check into evidence of an automatic run.
export function backgroundHealth(plan, now) {
  if (!plan.enabled) return 'paused'
  const at = plan.lastScheduledAt || plan.scheduledSince
  if (!at) return 'waiting'
  if (at > now + 5) return 'clock'
  if (now - at > plan.intervalMinutes * 120 + 10) return 'late'
  return plan.lastScheduledAt ? 'recent' : 'waiting'
}
export const watchHints = {
  trust: '请核对 SSH 主机指纹',
  auth: '请检查私钥或 SSH Agent',
  timestamp: '缺少有效的采样时间，请核对监控'
}
const modules = ['system', 'network']

// Seconds throughout. A new module attempt can exist even if persisting the
// sample failed and the collector's lastSample has therefore not advanced.
export function watchStatus(status, now, thresholds = {}) {
  const health = classifyStatus(status, now)
  const { state, lastSample, maxAge, interval } = health
  const checks = {}
  const row = { state, checkedAt: now, lastSample, maxAge, checks }
  if (!['ok', 'fault', 'stale'].includes(state)) return row
  const enabled = status.config?.modules ?? Object.keys(status.modules || {})
  if (!interval || !Array.isArray(enabled) || !enabled.length || new Set(enabled).size !== enabled.length ||
      enabled.some(name => !modules.includes(name))) return { ...row, state: 'unknown' }
  const fresh = at => Number.isSafeInteger(at) && at > 0 && at <= now + 5 && now - at <= maxAge
  if (lastSample > now + 5 || enabled.some(name => status.modules?.[name]?.collectedAt > now + 5)) {
    return { state: 'clock', checkedAt: now, checks }
  }
  let attempt = 0
  for (const name of enabled) {
    const mod = status.modules?.[name]
    if (typeof mod?.available !== 'boolean') continue
    const stamp = mod.collectedAt ?? lastSample
    if (!fresh(stamp)) continue
    attempt = Math.max(attempt, stamp)
    if (!mod.available || mod.error) checks[name] = { failed: true, stamp }
    else if (state === 'ok') checks[name] = { failed: false, stamp }
  }
  if (status.error && attempt) {
    checks.storage = { failed: true, stamp: attempt }
    if (String(status.error).includes('low_disk_space')) row.lowDisk = true
  }
  if (state === 'stale' || (state === 'fault' && !attempt && lastSample && now - lastSample > maxAge)) checks.stale = { failed: true }
  if (state === 'fault' && !Object.keys(checks).length) row.hint = 'timestamp'
  if (state === 'ok') {
    // Also require all configured modules to be current before clearing an
    // incident. A missing module after a configuration change is not a success.
    if (enabled.some(name => !checks[name])) return { state: 'unknown', lastSample, checkedAt: now, checks: {} }
    for (const key of ['storage', 'stale', 'query']) checks[key] = { failed: false, stamp: lastSample }
  }
  if (Object.keys(thresholds).length) {
    const metrics = readResources(status, now, health, thresholds)
    row.readings = metrics.readings
    if (metrics.upgrade) row.upgrade = true
    Object.assign(checks, metrics.checks)
  }
  return row
}

export function breakStreaks(target) {
  for (const rule of Object.values(target.rules || {})) rule.count = 0
}

// Each rule has a stable state (since = incident open), a streak in the
// opposite direction and a sample watermark kept even across unknown results.
export function recordObservation(target, row, intervalMinutes, schedule = {}) {
  const { state, checkedAt, lastSample, lowDisk } = row
  // A large fleet can take longer to drain than the configured interval. Only
  // lateness at dispatch, not time spent waiting for a worker, implies a gap.
  const dueAt = schedule.dueAt ?? target.last?.checkedAt + intervalMinutes * 60
  const late = (schedule.startedAt ?? checkedAt) - dueAt
  if (schedule.fresh || checkedAt < target.last?.checkedAt || late > intervalMinutes * 60 + 10) breakStreaks(target)
  target.last = { state, checkedAt, lastSample, lowDisk }
  if (row.maxAge) target.last.maxAge = row.maxAge
  if (state === 'ok' && Number.isSafeInteger(lastSample) && lastSample > 0 && lastSample <= checkedAt + 5)
    target.lastGoodSample = lastSample
  if (row.readings) target.last.readings = row.readings
  if (row.upgrade) target.last.upgrade = true
  if (Object.hasOwn(watchHints, row.hint)) target.last.hint = row.hint
  target.rules ||= {}
  const events = []
  for (const key of Object.keys(watchRules)) {
    const check = key === 'query' && ['failed', 'timeout'].includes(state)
      ? { failed: true } : row.checks?.[key]
    if (!check && !target.rules[key]) continue
    const rule = target.rules[key] ||= { count: 0 }
    const open = !!rule.since
    const metric = resourceKeys.includes(key)
    if (metric && open && rule.source) rule.missingSource = !check?.values?.has(rule.source)
    if (!check) { rule.count = 0; continue }
    if (check.failed === open) rule.count = 0
    if (check.stamp) {
      if (check.stamp < rule.sample) { rule.count = 0; continue }
      if (check.stamp === rule.sample) continue
      rule.sample = check.stamp
    } else {
      // A stale sample cannot advance. Repeated clicks on "check now" must
      // not manufacture successive failures or a burst of notifications.
      if (rule.count && checkedAt - rule.countedAt < 60) continue
      rule.countedAt = checkedAt
    }
    if (metric && (check.failed === null || rule.missingSource)) { rule.count = 0; continue }
    if (check.failed === open) continue
    if (++rule.count < (open ? 2 : threshold(key))) continue
    const since = rule.since || checkedAt
    const event = { kind: open ? 'recovery' : 'alert', rule: key, at: checkedAt, since }
    if (metric) {
      // All devices must be below the clear limit. Attribute recovery to the
      // device that opened the alert even if another is now the busiest.
      const source = rule.source || check.source
      const value = open && source ? check.values.get(source) : check.value
      Object.assign(event, { value, high: check.high, clear: check.clear, source })
      if (!open && check.source) rule.source = check.source
      if (open) { delete rule.source; delete rule.missingSource }
    }
    events.push(event)
    if (open) delete rule.since
    else rule.since = since
    rule.count = 0
  }
  return events
}
