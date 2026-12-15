const network = ['rx', 'tx']
const system = ['load1', 'load5', 'load15', 'MemAvailable', 'MemTotal']
const names = { rx: '接收速率', tx: '发送速率', load1: '1 分钟负载', load5: '5 分钟负载', load15: '15 分钟负载', MemAvailable: '可用内存', MemTotal: '总内存' }
const round = n => Math.round(n * 100) / 100
const utc = seconds => new Date(seconds * 1000).toISOString().replace('.000Z', 'Z')

function samples(series, from, to) {
  if (series?.from !== from || series.to !== to || !Array.isArray(series.points) || series.points.length > 300 ||
      !Number.isSafeInteger(series.stepSeconds) || series.stepSeconds <= 0) throw new Error('监控序列或时间范围无效')
  let last = -1
  const valid = []
  for (const point of series.points) {
    if (!point || !Number.isSafeInteger(point.time) || point.time < from || point.time >= to || point.time <= last) throw new Error('监控数据时间无效')
    last = point.time
    if (point.value == null || point.samples === 0 || (point.invalid > 0 && !(point.coverageSeconds > 0))) continue
    if (!Number.isFinite(point.value) || point.value < 0 || point.value > 1e24) throw new Error('监控指标值无效')
    valid.push(point)
  }
  return valid
}

function summarize(series, points, interval, counter) {
  if (!points.length) return null
  const values = points.map(p => p.value)
  const step = series.stepSeconds
  const gap = Math.max(Math.max(step, interval) * 1.5, Math.ceil(interval / step) * step)
  const gaps = points.filter((p, i) => i > 0 && p.time - points[i - 1].time > gap).length
  const peak = Math.max(...values)
  const summary = {
    first: points[0].time, last: points.at(-1).time, buckets: points.length, step, gaps,
    invalid: series.points.filter(p => p.invalid > 0 || p.value == null || p.samples === 0).length,
    min: round(Math.min(...values)), max: round(peak), peakAt: points[values.indexOf(peak)].time,
    latest: round(values.at(-1))
  }
  if (counter) summary.seconds = round(points.reduce((n, p) => n + (Number.isFinite(p.coverageSeconds) && p.coverageSeconds > 0 ? p.coverageSeconds : 0), 0))
  else summary.samples = points.reduce((n, p) => n + (Number.isSafeInteger(p.samples) && p.samples > 0 ? p.samples : 0), 0)
  return summary
}

// These are transparent screening rules, never conclusions about root cause or CPU utilization.
function evidence({ from, to, interval, rx, tx }, systems) {
  const series = { rx, tx, ...systems }
  const data = {}, summary = {}, findings = []
  for (const field of [...network, ...system]) {
    if (!series[field]) continue
    data[field] = samples(series[field], from, to)
    summary[field] = summarize(series[field], data[field], interval, network.includes(field))
  }
  if (!summary.rx && !summary.tx) throw new Error('所选区间没有有效网络样本，请调整时间范围')
  const aligned = (numerator, denominator) => {
    if (!data[numerator]?.length || !data[denominator]?.length || series[numerator].stepSeconds !== series[denominator].stepSeconds) return []
    const byTime = new Map(data[denominator].map(p => [p.time, p.value]))
    return data[numerator].filter(p => byTime.get(p.time) > 0).map(p => ({ time: p.time, value: p.value / byTime.get(p.time) }))
  }
  const ratios = aligned('MemAvailable', 'MemTotal').filter(p => p.value <= 1)
  const memory = ratios.length ? {
    latest: round(ratios.at(-1).value * 100), min: round(Math.min(...ratios.map(p => p.value)) * 100), time: ratios.at(-1).time
  } : null
  function sustained(list, predicate, key) {
    let streak = 0, last
    const step = series[key]?.stepSeconds
    const maxGap = Math.max(Math.max(step, interval) * 1.5, Math.ceil(interval / step) * step)
    for (const p of list) {
      if (p.time - last > maxGap) streak = 0
      streak = predicate(p.value) ? streak + 1 : 0
      if (streak >= 3) return p
      last = p.time
    }
  }
  const low = sustained(ratios, n => n < 0.1, 'MemAvailable')
  if (low) findings.push({ time: low.time, text: '连续 3 个有效时间桶的可用内存低于 10%，第 3 桶为 ' + round(low.value * 100) + '%' })
  const load = aligned('load1', 'load15')
  const rising = sustained(load, n => n > 2, 'load1')
  if (rising) findings.push({ time: rising.time, text: '连续 3 个有效时间桶的 1 分钟负载超过 15 分钟负载的 2 倍，第 3 桶为 ' + round(rising.value) + ' 倍' })
  for (const key of network) {
    const points = data[key]?.filter(p => !p.invalid) || []
    if (points.length < 10) continue
    const values = points.map(p => p.value).sort((a, b) => a - b)
    const median = (values[Math.floor((values.length - 1) / 2)] + values[Math.floor(values.length / 2)]) / 2
    const spike = points.find(p => p.value >= 1048576 && p.value > 5 * median)
    if (spike) findings.push({ time: spike.time, text: names[key] + '超过区间中位数的 5 倍且不低于 1 MiB/s' +
      '（' + round(spike.value / 1048576) + ' MiB/s，中位数 ' + round(median) + ' B/s）' })
  }
  const gaps = new Map()
  for (const [key, stat] of Object.entries(summary)) {
    if (!stat || !(stat.gaps || stat.invalid)) continue
    const description = [stat.gaps && stat.gaps + ' 处时间断档', stat.invalid && stat.invalid + ' 个含无效采样的时间桶'].filter(Boolean).join('、')
    if (!gaps.has(description)) gaps.set(description, [])
    gaps.get(description).push(names[key])
  }
  for (const [description, fields] of gaps) findings.push({ text: fields.join('、') + (fields.length === 1 ? '有 ' : '各有 ') + description })
  const lines = ['请只根据以下单机采集摘要提供诊断。区分证据、可能原因和待核实项，按优先级给出只读排查建议。',
    'UTC ' + utc(from) + ' 至 ' + utc(to) + '。采样间隔 ' + interval + ' 秒。仅包含选定的一张网卡和同机系统指标。',
    '数值为时间桶均值，时间为桶起点。网络单位 B/s，内存单位 B，负载为原始值。边界可能近似，缺失不代表零。']
  for (const key of [...network, ...system]) {
    const s = summary[key]
    lines.push(names[key] + ' · ' + (s
      ? '末次 ' + s.latest + '，最低 ' + s.min + '，最高 ' + s.max + '（' + utc(s.peakAt) + '）' +
        '\n  ' + utc(s.first) + ' 至 ' + utc(s.last) + '，' + s.buckets + ' 个有效桶，每桶 ' + s.step + ' 秒，' +
        (network.includes(key) ? '有效覆盖 ' + s.seconds + ' 秒' : s.samples + ' 个样本')
      : '无有效数据'))
  }
  if (memory) lines.push('可用内存占比 · 末次 ' + memory.latest + '%（' + utc(memory.time) + '），最低 ' + memory.min + '%')
  for (const item of findings) lines.push((item.time != null ? utc(item.time) + ' · ' : '') + item.text)
  lines.push('不能据此断定主机离线、CPU 饱和或某个进程导致流量。无需调用工具或执行任何操作。')
  return { summary, findings, memory, text: lines.join('\n') }
}

module.exports = { evidence, samples }
