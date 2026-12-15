function measured(point) {
  return Number.isFinite(point.value) && (!(point.invalid > 0) || point.coverageSeconds > 0)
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
  const lines = [], dots = []
  if (data) {
    for (const path of segments(data.points, data.from, data.to, maximum, data.stepSeconds, interval)) {
      if (path.length === 1) dots.push(path[0])
      else lines.push(path.join(' '))
    }
  }
  return {lines, dots}
}
export function bytes(value,rate=false){if(!Number.isFinite(value))return '—';const units=['B','KiB','MiB','GiB','TiB'];let i=0;while(value>=1024&&i<4){value/=1024;i++}return `${value.toFixed(i?2:0)} ${units[i]}${rate?'/s':''}`}
