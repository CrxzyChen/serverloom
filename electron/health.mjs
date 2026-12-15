// Shared by the desktop coordinator and the individual monitoring view.
// Times come from the collector in epoch seconds. No status implies host reachability.
export const healthLabels = {
  fault: '采集异常', stale: '采样已过期', empty: '暂无采样', clock: '时钟待核对',
  incompatible: '协议不兼容', unknown: '状态不完整', failed: '查询失败', timeout: '查询超时',
  capacity: '连接已满', unconfigured: '配置未完成', absent: '未安装', ok: '采集正常',
  cancelled: '已取消', pending: '待检查', running: '检查中', expired: '结果已过时'
}
export const retryable = ['timeout', 'failed', 'capacity', 'cancelled', 'unknown']
export const attention = ['fault', 'stale']
export const reviewAge = 300

// Compare only completed, directly comparable checks. A timeout is never a recovery.
export function changeSince(previous, row) {
  if (!previous || row.checkedAt < previous.checkedAt || row.checkedAt - previous.checkedAt > reviewAge ||
      previous.connectionVersion !== row.connectionVersion) return ''
  if (previous.state === 'ok' && attention.includes(row.state)) return '新增异常'
  if (attention.includes(previous.state) && row.state === 'ok') return '本次采集正常'
  if (attention.includes(previous.state) && attention.includes(row.state)) return '连续两次需关注'
  return ''
}
export function classifyStatus(status, now = Math.floor(Date.now() / 1000)) {
  const sample = status?.lastSample
  const lastSample = Number.isSafeInteger(sample) && sample > 0 && sample <= 8640000000000 ? sample : null
  const step = status?.config?.intervalSeconds
  const interval = Number.isInteger(step) && step >= 5 && step <= 300 ? step : null
  const maxAge = Math.max(30, 3 * (interval || 5))
  const version = typeof status?.version === 'string' ? status.version.slice(0, 60) : ''
  const result = (state, reason) => ({ state, reason, version, lastSample, interval, checkedAt: now, maxAge })
  if (!status || typeof status !== 'object') return result('unknown', '没有返回有效状态')
  if (status.protocol !== 1 || status.schema !== 2) return result('incompatible', '请核对采集器协议与数据结构版本')
  const modules = status.modules || {}
  const expected = status.config?.modules ?? Object.keys(modules)
  const failed = Object.entries(modules).filter(([, m]) => m?.available === false || m?.error)
    .map(([name]) => ({ network: '网络', system: '系统' })[name] || '其他')
  if (status.error || failed.length) {
    const reasons = []
    if (failed.length) reasons.push(failed.join('、') + '模块报告错误')
    if (status.error) reasons.push(String(status.error).includes('low_disk_space') ? '采集器报告磁盘空间不足' : '采样或存储失败')
    return result('fault', reasons.join('，'))
  }
  if (!sample && (sample === 0 || sample == null)) return result('empty', '尚无成功采样，稍后重新检查')
  if (!lastSample) return result('clock', '采样时间无效，请核对两端时钟')
  if (lastSample > now + 5) return result('clock', `最新采样时间比本机时间晚 ${Math.round(lastSample - now)} 秒，请核对本机和服务器的时间同步`)
  if (!interval || !Array.isArray(expected) || !expected.length || expected.some(key => modules[key]?.available !== true)) {
    return result('unknown', '缺少采集间隔或已启用模块的状态')
  }
  if (now - lastSample > maxAge) return result('stale', '最后采样距检查超过 ' + maxAge + ' 秒，请核对服务和两端时钟')
  return result('ok', '已启用模块正常，采样在有效期内')
}

export function visibleHealth(row, now) {
  if (!row?.checkedAt || ['running','pending','cancelled'].includes(row.state)) return row
  if (now < row.checkedAt - 5) return { ...row, change: '', state: 'clock', reason: '本机时钟发生变化，请重新检查' }
  if (now - row.checkedAt > reviewAge) return { ...row, change: '', state: 'expired', reason: '检查已超过 5 分钟，请重新检查' }
  if (row.state !== 'ok') return row
  if (now - row.lastSample > row.maxAge) return { ...row, change: '', state: 'expired', reason: '上次检查正常，结果已过时，请重新检查' }
  return row
}
