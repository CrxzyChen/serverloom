// Only these bounded counters cross the renderer boundary. No free-form
// labels, paths, message text or terminal escape sequences enter the ticket.
const patterns = [
  ['内存不足', /out of memory|oom[_ -]?kill|内存不足/i],
  ['空间不足', /no space left|disk full|空间不足/i],
  ['权限不足', /permission denied|access denied|权限不足|拒绝访问/i],
  ['连接中断', /connection (?:reset|refused)|broken pipe|连接中断|连接被拒绝/i],
  ['超时', /time(?:d[ -]?)?out|超时/i],
  ['服务重启', /restart(?:ed|ing)?|服务重启/i]
]
export function logCounts(text) {
  if (!text.trim()) return null
  const lines = text.slice(0, 4096).split(/\r\n|\r|\n/)
  return [lines.length, ...patterns.map(([, rule]) => lines.filter(line => rule.test(line)).length)]
}

export function countSummary(counts) {
  if (counts == null) return ''
  if (!Array.isArray(counts) || counts.length !== patterns.length + 1 ||
      !Number.isInteger(counts[0]) || counts[0] < 1 || counts[0] > 4097 ||
      Array.from(counts).some(n => !Number.isInteger(n) || n < 0 || n > counts[0])) {
    throw Error('日志计数无效，请重新预览')
  }
  const hits = patterns.flatMap(([label], i) => counts[i + 1] ? [label + ' ' + counts[i + 1] + ' 行'] : [])
  return '本机选取的日志共 ' + counts[0] + ' 行 · ' + (hits.join(' · ') || '未匹配内置关键词')
}
