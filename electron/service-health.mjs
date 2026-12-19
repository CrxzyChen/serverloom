// Background observations only. The compact time series never includes host or command text.
export const period = 900
export const delayAfter = 1200
export const interruptionAfter = 1810
export const quietMinutes = [30, 60, 120, 480, 1440]
export const stageNames = {new:'待处理', acknowledged:'已知晓', working:'处理中', review:'等待复查'}
export const categoryNames = {
  healthy:'正常', alert:'已告警', pending:'待确认', late:'检查延迟', lost:'失联', uncertain:'读数待核对', paused:'已暂停'
}
export const pointNames = {
  g:'正常', b:'异常读数', w:'状态待核对', e:'失联', u:'无有效读数', p:'暂停监控', s:'开始监控',
  gap:'检查中断', empty:'无记录'
}
export const maintenance = (w,now) => !!w && now >= w.quietFrom && now < w.quietUntil
export const activeIncident = w => w?.since ? w.events.find(e=>e.kind==='alert' && e.at===w.since) : undefined
export function readingTime(w) {
  // A previous release may have an unclassified check. Only known observations count.
  return w?.health?.validAt ?? (w?.verdict === 'good' || w?.verdict === 'bad' ? w.checkedAt : 0)
}
export function baseline(w) {
  return Math.max(w.startedAt,readingTime(w))
}
export function interrupted(w, now) {
  return !!w?.enabled && w.health?.state!=='p' && now - baseline(w) > interruptionAfter
}
export function category(w, now) {
  if (!w?.enabled || w.health?.state==='p') return 'paused'
  const last = Math.max(w.checkedAt, w.startedAt)
  if (now < last - 5 || now - last > delayAfter) return 'late'
  if (!w.checkedAt || w.checkedAt < w.startedAt) return 'pending'
  const state = w.health?.state ?? (w.verdict === 'good' ? 'g' : w.verdict === 'bad' ? 'b' : 'u')
  if (state === 'e') return 'lost'
  if (state === 'u' || state === 'w') return 'uncertain'
  if (w.since) return 'alert'
  return state === 'g' && !w.pendingAt ? 'healthy' : 'pending'
}

export function healthCounts(watches, now) {
  const counts = Object.fromEntries(Object.keys(categoryNames).map(k=>[k,0]))
  counts.interrupted = counts.quiet = 0
  for (const w of watches) {
    if (!w) continue
    counts[category(w,now)]++
    if (interrupted(w, now)) counts.interrupted++
    if (w.enabled && maintenance(w,now)) counts.quiet++
  }
  return counts
}

// Keep only a timestamp and a one-character result for each sample. Cap bursts
// as well as age, including starts and pauses in the same bounded stream.
function append(w, at, state) {
  const times = w?.health?.trace?.split(',') || []
  const cutoff = at - 7*86400
  const keep = []
  // Carry a single observation boundary across eviction. An older, already
  // closed interruption is not evidence for a gap at the retention boundary.
  let before = w?.health?.before ?? (w?.enabled ? baseline(w) : 0)
  for (const t of times) {
    const stamp = Number(t.slice(0,-1))
    if (stamp<=at) keep.push(t)
  }
  let first=0
  while(first<keep.length && (keep.length-first>=896 || Number(keep[first].slice(0,-1))<cutoff)) {
    const t=keep[first++], code=t.at(-1)
    if (!'ue'.includes(code)) before=code==='p'?0:Number(t.slice(0,-1))
  }
  keep.push(String(at)+state)
  return {trace:keep.slice(first).join(','),before:before<=at?before:0}
}
export function lifecycle(w, active, at) {
  const old = w?.health || {}
  const gap = old.gap?.end === 0 ? {...old.gap,end:at} : old.gap
  return {validAt:readingTime(w), state:active?'s':'p', ...append(w,at,active?'s':'p'),gap}
}
export function disposition(w, at, supported=true) {
  return !w.notify ? 'muted' : maintenance(w,at) ? 'maintenance' : !supported ? 'unsupported' : 'pending'
}
export function recordHealth(w, state, at, batch, supported=true) {
  const valid = ['g','b','w'].includes(state)
  let gap = w.health?.gap
  const anchor = baseline(w)
  if (valid && gap && !gap.end) gap = {...gap,end:at}
  else if (at-anchor>interruptionAfter && (!gap || gap.end)) {
    // Report a historical gap when the first check after sleep already
    // succeeded. Never post a stale "still interrupted" notification.
    const delivery = valid ? 'history' : disposition(w,at,supported)
    gap = {from:anchor, at, end:valid?at:0, delivery, batch:delivery==='pending'?batch:''}
  }
  return {validAt:valid?at:readingTime(w), state, ...append(w,at,state),gap}
}
export function matchesBatch(w, batch) {
  return !!batch && !!w && (w.health?.gap?.batch===batch || w.events.some(e=>e.batch===batch))
}
export function validHealth(w) {
  const h=w.health
  const time=n=>Number.isSafeInteger(n) && n>=0
  if ((w.quietFrom!==undefined || w.quietUntil!==undefined) &&
      !(time(w.quietFrom) && time(w.quietUntil) && w.quietUntil>=w.quietFrom && w.quietUntil-w.quietFrom<=86400)) return false
  if (!h) return h===undefined
  const a=h.gap
  return time(h.validAt) && (h.before===undefined || time(h.before)) && ['s','p','g','b','w','u','e'].includes(h.state) &&
    typeof h.trace==='string' && h.trace.length<=16128 && h.trace.split(',').length<=896 &&
    h.trace.split(',').every(t=>/^\d{1,16}[spgbwue]$/.test(t)) &&
    (!a || (time(a.at) && time(a.from) && time(a.end) && a.at>a.from &&
       typeof a.batch==='string' && ['pending','posted','history','failed','maintenance','muted','unsupported'].includes(a.delivery)))
}

// Rolling 1 h or 6 h bins. Empty time before enrollment and deliberate
// pauses are distinct from an overdue observation during active monitoring.
export function serviceTimeline(w, now, days=1) {
  const count=days===7?28:24, width=days===7?21600:3600
  const start=now-count*width
  const bins=Array.from({length:count},(_,i)=>({from:start+i*width,to:start+(i+1)*width,points:[],gaps:[],code:'empty'}))
  const points=(w?.health?.trace || '').split(',').filter(Boolean).map(t=>({at:Number(t.slice(0,-1)),code:t.at(-1)}))
  const index=t=>Math.min(count-1, Math.floor((t-start)/width))
  const priority=['empty','s','p','g','w','u','e','gap','b']
  const mark=(bin,c)=>{if(priority.indexOf(c)>priority.indexOf(bin.code)) bin.code=c}
  // A gap can outlive every sample in the retention window. Use only a
  // known anchor before the retained trace, never infer a healthy interval.
  const anchor=w?.health?.before ?? (w?.enabled ? baseline(w) : 0)
  let since=anchor && (!points.length || anchor<points[0].at) ? anchor : 0
  function gap(to) {
    if (!since || to-since<=interruptionAfter) return
    const from=since+interruptionAfter
    for(const bin of bins) if(bin.from<to && bin.to>from){
      bin.gaps.push({from:Math.max(from,bin.from),to:Math.min(to,bin.to)})
      mark(bin,'gap')
    }
  }
  for(const p of points) {
    if(p.at>now) continue
    if(!'ue'.includes(p.code)){
      if (p.code!=='s') gap(p.at)
      since=p.code==='p'?0:p.at
    }
    if(p.at<start) continue
    const bin=bins[index(p.at)]
    bin.points.push(p)
    mark(bin,p.code)
  }
  if(w?.enabled && w.health?.state!=='p') {
    if(!since && baseline(w)<=now) since=baseline(w)
    gap(now)
  }
  return bins
}
