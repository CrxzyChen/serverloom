// Data in this module lives for one open, foreground service view only.
export const sources = ['docker','systemd']
export const titles = {docker:'Docker',systemd:'systemd'}
export const failures = {
  absent:'未找到命令', denied:'权限不足', unavailable:'服务不可用',
  unsupported:'版本不支持', timeout:'查询超时', oversize:'结果过大',
  invalid:'结果无法识别', failed:'查询失败'
}
export function sourceHint(kind, source) {
  if (!source) return ''
  const label=titles[kind]
  if (source.state==='absent') return kind==='docker'?'未找到 Docker CLI，请核对是否已安装。':'未找到 systemctl，请核对主机是否使用 systemd。'
  if (source.state==='denied') return '当前 SSH 账户无权读取 '+label+'，请向管理员核对权限。'
  if (source.state==='unavailable') return kind==='docker'?'无法连接本机 Docker 套接字，请核对守护进程状态。':'无法连接本机 systemd，请核对系统管理器状态。'
  if (source.state!=='ok') return label+' '+(failures[source.state]||'查询失败')+'，请稍后重试。'
  return [source.partial && label+' 列表不完整，最多显示 512 项，本次不比较变化。',
    source.skew && label+' 的主机时间偏差超过 2 分钟，已停用告警时间对照。'].filter(Boolean).join(' ')
}

export function describe(kind,item) {
  if (kind==='docker') {
    const {state,health,exit}=item
    if (state==='dead') return ['bad','已失效']
    if (state==='restarting') return ['bad','重启中']
    if (state==='exited') return exit===0?['muted','已正常退出']:exit==null?['warn','已退出']:['bad','异常退出']
    if (state==='paused') return ['warn','已暂停']
    if (state==='removing') return ['warn','移除中']
    if (state==='created') return ['muted','尚未启动']
    if (state!=='running') return ['warn','状态未知']
    if (health==='unhealthy') return ['bad','健康检查失败']
    if (health==='starting') return ['warn','健康检查中']
    return ['ok',health==='healthy'?'运行正常':'运行中']
  }
  if (item.sub==='auto-restart'||item.sub==='auto-restart-queued') return ['bad','自动重启中']
  if (item.state==='failed') return ['bad','运行失败']
  if (item.load==='error'||item.load==='bad-setting') return ['bad','加载失败']
  if (item.load==='masked') return ['muted','已屏蔽']
  if (item.load!=='loaded') return ['warn',item.load==='not-found'?'未找到单元':'加载待核对']
  if (item.state==='inactive') return item.result && item.result!=='success'?['bad','上次运行失败']:['muted','未运行']
  if (item.state==='active') return ['ok',item.sub==='exited'?'已执行':'运行中']
  return ['warn',({activating:'启动中',deactivating:'停止中',reloading:'重载中',refreshing:'刷新中',maintenance:'维护中'})[item.state] || '状态待核对']
}

function details(kind,item) {
  const parts=[]
  if (kind==='docker') {
    if (item.exit!=null) parts.push('退出码 '+item.exit)
    if (item.age) parts.push(item.state==='running'?'已运行约 '+item.age:'约 '+item.age+'前')
    if (item.state==='running'&&!item.health) parts.push('无健康检查结果')
  } else {
    parts.push(item.state===item.sub?item.state:item.state+' / '+item.sub)
    if (item.result && item.result!=='success') parts.push(item.result)
    if (item.restarts>0) parts.push('自动重启 '+item.restarts+' 次')
  }
  return parts.join(' · ')
}

const changedFields=['state','sub','exit','health','load','result']
function difference(kind,item,prior,rebuilt) {
  if (rebuilt) return '同名容器已更换'
  if (!prior) return '新出现'
  if (changedFields.some(k=>prior[k]!==item[k])) {
    const before=describe(kind,prior)[1], after=describe(kind,item)[1]
    return before!==after ? before+' → '+after : '状态详情有变化'
  }
  if (prior.name!==item.name) return '原名 '+prior.name
  if (item.restarts!=null && prior.restarts!=null && prior.restarts!==item.restarts)
    return '重启计数 '+prior.restarts+' → '+item.restarts
  if (prior.changedAt && item.changedAt && item.changedAt!==prior.changedAt) return '状态变更时间已更新'
  return ''
}

// Never infer disappearance if a source failed or even one row was omitted.
// Pair replacement by name only when the previous identity is actually gone.
export function compareServices(snapshot,previous,incidentAt=0) {
  const rows=[], compared=[]
  for (const kind of sources) {
    const source=snapshot?.[kind], old=previous?.[kind]
    if (source?.state!=='ok') continue
    const compare=old?.state==='ok' && !source.partial && !old.partial &&
      snapshot.at>=previous.at && snapshot.at-previous.at<=300
    if (compare) compared.push(kind)
    const before=new Map(compare?old.items.map(r=>[r.id,r]):[])
    const ids=new Set(source.items.map(r=>r.id))
    const replaced=new Map()
    if (kind==='docker') {
      for (const r of before.values()) if (!ids.has(r.id))
        replaced.set(r.name,replaced.has(r.name)?null:r)
    }
    for (const item of source.items) {
      const prior=before.get(item.id), same=!prior && replaced.get(item.name)
      if (same) {before.delete(same.id);replaced.delete(item.name)}
      const [tone,status]=describe(kind,item)
      const change=compare?difference(kind,item,prior,!!same):''
      const near=!!(incidentAt && !source.skew && item.changedAt && Math.abs(item.changedAt-incidentAt)<=600)
      rows.push({kind,item,tone,status,change,near,detail:details(kind,item),skew:source.skew})
      before.delete(item.id)
    }
    for (const item of before.values())
      rows.push({kind,item,tone:'muted',status:'未再列出',change:'上次为'+describe(kind,item)[1],gone:true})
  }
  const rank={bad:0,warn:1,ok:2,muted:3}
  rows.sort((a,b)=>Number(b.tone==='bad')-Number(a.tone==='bad') || Number(!!b.near)-Number(!!a.near) ||
    Number(!!b.change)-Number(!!a.change) || rank[a.tone]-rank[b.tone] || a.item.name.localeCompare(b.item.name))
  return {rows,compared}
}

export const localDate=at=>new Date(at*1000).toLocaleString('zh-CN',{year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false})
export function serviceNote(row,at) {
  const detail=row.kind==='docker' ? row.item.exit!=null?' · 退出码 '+row.item.exit:'' :
    row.item.result && row.item.result!=='success'?' · '+row.item.result:''
  return localDate(at)+' 查询 '+titles[row.kind]+' · '+row.item.name+' · '+row.status+detail
}
