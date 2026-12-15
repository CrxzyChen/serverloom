import { classifyStatus } from './health.mjs'

// Rates on the collector wire are bytes/s. Plan thresholds, saved readings and
// the UI use decimal megabits/s. Never compare a byte counter to a rate.
export const resources = {
  cpu:    { label: 'CPU', title: 'CPU 使用率过高', unit: '%', high: 90, clear: 80 },
  memory: { label: '内存', title: '内存使用率过高', unit: '%', high: 90, clear: 80 },
  disk:   { label: '磁盘', title: '磁盘使用率过高', unit: '%', high: 90, clear: 85 },
  rx:     { label: '入站', title: '入站流量过高', unit: 'Mbps', high: 100, clear: 80 },
  tx:     { label: '出站', title: '出站流量过高', unit: 'Mbps', high: 100, clear: 80 }
}
export const resourceKeys = Object.keys(resources)
export const isRate = key => key === 'rx' || key === 'tx'
export const limitFor = key => isRate(key) ? 10000000 : 100
export function formatReading(key, value, rule) {
  if (!Number.isFinite(value)) return '—'
  // Never let display rounding turn a near miss into an apparent crossing.
  const rounded = Number(value.toFixed(2))
  let text = String(rounded)
  if (value > 0 && value < 0.01) text = '<0.01'
  else if (rounded === rule?.high && value < rounded) text = '<' + text
  else if (rounded === rule?.clear && value > rounded) text = '>' + text
  return text + (isRate(key) ? ' Mbps' : '%')
}

function validThreshold(key, n) {
  return Number.isFinite(n) && n >= 0 && n <= limitFor(key) && Math.round(n * 100) / 100 === n
}
export function validateThresholds(value = {}) {
  if (!value || typeof value !== 'object' || Array.isArray(value) || Object.keys(value).some(k => !resourceKeys.includes(k))) {
    throw new Error('资源告警设置无效')
  }
  const thresholds = {}
  for (const key of resourceKeys) {
    if (!Object.hasOwn(value, key)) continue
    const { high, clear } = value[key] || {}
    const { label, unit } = resources[key]
    if (!validThreshold(key, high) || high === 0) throw new Error(label + '告警值须大于 0 且不超过 ' + limitFor(key) + unit + '，最多两位小数')
    if (!validThreshold(key, clear) || clear >= high) throw new Error(label + '恢复值须大于等于 0 且低于告警值，最多两位小数')
    thresholds[key] = { high, clear }
  }
  return thresholds
}

const validPercent = value => Number.isFinite(value) && value >= 0 && value <= 100
const validLabel = (name, disk) => typeof name === 'string' && name.length > 0 && name.length <= (disk ? 256 : 64) &&
  !/[\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028-\u202e\u2066-\u2069]/u.test(name) &&
  (disk ? name.startsWith('/') : !name.includes('/'))

// Select the busiest individual link or fullest local volume. Keep the other
// sources only in memory so we can verify and report the original at recovery.
function highest(items, key, partial) {
  if (!Array.isArray(items) || !items.length || items.length > 64) return null
  const disk = key === 'disk', values = new Map(), seen = new Set()
  let value = -1, source
  for (const item of items) {
    const name = disk ? item?.mount : item?.name
    if (!disk && name === 'lo') continue
    if (!validLabel(name, disk) || seen.has(name)) return null
    seen.add(name)
    const raw = disk ? item.usedPercent : item[key + 'BytesPerSecond']
    if (disk ? !validPercent(raw) : !Number.isFinite(raw) || raw < 0 || raw > Number.MAX_SAFE_INTEGER) {
      partial = true
      continue
    }
    const n = disk ? raw : raw / 125000
    values.set(name, n)
    if (n > value) { value = n; source = name }
  }
  return value < 0 ? null : { value, source, partial: !!partial, values }
}

// Project untrusted status into a small, typed set of local readings. A stale
// module, failed save or sample mismatch never supplies a threshold decision.
export function readResources(status, now = Math.floor(Date.now() / 1000), health = classifyStatus(status, now), thresholds) {
  const readings = {}, checks = {}
  const keys = thresholds ? resourceKeys.filter(key => thresholds[key]) : resourceKeys
  const result = { readings, checks }
  if (!keys.length) return result
  const { state, interval, lastSample, maxAge } = health
  if (!['ok','fault'].includes(state) || !interval || !lastSample || lastSample > now + 5 ||
      now - lastSample > maxAge || status.error) return result
  const data = status.resources
  if (!data) {
    if (!Object.hasOwn(status, 'resources') && !(Array.isArray(status.capabilities) && status.capabilities.includes('resources.v1'))) result.upgrade = true
    return result
  }
  if (data.sampledAt !== lastSample) return result
  const enabled = status.config?.modules ?? Object.keys(status.modules || {})
  if (!Array.isArray(enabled) || enabled.some(name => !['system','network'].includes(name)) || new Set(enabled).size !== enabled.length) return result
  for (const key of keys) {
    const name = isRate(key) ? 'network' : 'system', mod = status.modules?.[name]
    const at = mod?.collectedAt ?? lastSample
    if (!enabled.includes(name) || mod?.available !== true || mod.error || !Number.isSafeInteger(at) ||
        at <= 0 || at > now + 5 || now - at > maxAge || Math.abs(at - lastSample) > maxAge) continue
    let reading
    if (key === 'disk') reading = highest(data.disks, key, data.diskPartial)
    else if (isRate(key)) reading = highest(data.network, key, data.networkPartial)
    else if (validPercent(data[key + 'Percent'])) reading = { value: data[key + 'Percent'] }
    if (!reading) continue
    const { values, ...display } = reading
    readings[key] = display
    if (!thresholds) continue
    const { high, clear } = thresholds[key]
    const failed = reading.value >= high ? true : reading.value <= clear && !reading.partial ? false : null
    checks[key] = { ...display, failed, stamp: lastSample, values, high, clear }
  }
  return result
}

// A healthy collector can still be missing a measurement required by a plan.
export function summarizeResources(row, thresholds) {
  const configured = Object.keys(thresholds || {})
  const missing = configured.filter(key => !row?.readings?.[key])
  const incomplete = !!missing.length || configured.some(key => row?.readings?.[key]?.partial)
  const exceeded = configured.some(key => row?.readings?.[key]?.value >= thresholds[key].high)
  const label = exceeded ? '资源达到阈值' : incomplete ? (row?.upgrade ? '需升级采集器' : '资源采样不完整') : ''
  return { missing, incomplete, exceeded, label }
}

// Threshold changes do not announce recovery or replay an already-open alert.
// Disabling a rule retires it. Historical events retain their original limits.
export function updateThresholds(target, changed, next) {
  for (const key of changed) {
    const previous = target.rules?.[key]
    if (previous) {
      if (!next[key]) delete target.rules[key]
      else {previous.count = 0; delete previous.trail}
    }
    if (target.last?.readings) delete target.last.readings[key]
  }
  if (target.last && !Object.keys(next).length) {
    delete target.last.readings
    delete target.last.upgrade
  }
}
