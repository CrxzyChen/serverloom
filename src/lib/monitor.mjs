function measured(point) {
  return Number.isFinite(point.value) && (!(point.invalid > 0) || point.coverageSeconds > 0)
}

// A cursor should never pair two readings from different times or use a
// previous value for a missing point. Keep explicit gaps keyboard-accessible.
export function trafficSamples(rx, tx) {
  const byTime = new Map()
  for (const [name, data] of [['rx',rx], ['tx',tx]]) {
    for (const p of data?.points || []) {
      if (!Number.isFinite(p.time)) continue
      if (!byTime.has(p.time)) byTime.set(p.time, { time: p.time })
      if (measured(p)) byTime.get(p.time)[name] = p.value
    }
  }
  return [...byTime.values()].sort((a,b) => a.time - b.time)
}

export function recordedTotal(data) {
  let sum = null
  for (const point of data?.points || []) {
    if (measured(point) && Number.isFinite(point.total)) sum = (sum ?? 0) + point.total
  }
  return sum
}

function segments(points, from, to, max, step, interval = 0) {
  const paths = []
  // A sample every 16 seconds can occupy buckets 30 seconds apart when
  // the chart step is 15 seconds. Allow for this rounding at both edges.
  const gap = Math.max(Math.max(step, interval) * 1.5, Math.ceil(interval / step) * step)
  let current = [], previous
  function finish() {
    if (current.length) paths.push(current)
    current = []
    previous = undefined
  }
  for (const p of points || []) {
    if (!measured(p)) { finish(); continue }
    if (p.invalid > 0 || (previous !== undefined && p.time - previous > gap)) finish()
    const x = Math.max(0, Math.min(600, (p.time - from) / (to - from) * 600))
    current.push([x, 170 - Math.max(0, p.value) / max * 150])
    previous = p.time
    // A rollup can contain a reset as well as valid readings. Plot the
    // measured part in isolation, without a line through the reset.
    if (p.invalid > 0) finish()
  }
  finish()
  return paths
}

export function seriesPaths(points, from, to, max, step, interval) {
  return segments(points, from, to, max, step, interval).map(path => path.join(' '))
}

export function chartGeometry(data, maximum, interval) {
  const lines = [], dots = [], areas = []
  if (data) {
    for (const path of segments(data.points, data.from, data.to, maximum, data.stepSeconds, interval)) {
      if (path.length === 1) dots.push(path[0])
      else {
        const line = path.join(' ')
        lines.push(line)
        // Close each run at the zero baseline. Resets and missing buckets
        // must stay visibly empty under the area fill, too.
        areas.push(`${path[0][0]},170 ${line} ${path.at(-1)[0]},170`)
      }
    }
  }
  return {lines, dots, areas}
}
export function bytes(value,rate=false){if(!Number.isFinite(value))return '—';const units=['B','KiB','MiB','GiB','TiB'];let i=0;while(value>=1024&&i<4){value/=1024;i++}return `${value.toFixed(i?2:0)} ${units[i]}${rate?'/s':''}`}
