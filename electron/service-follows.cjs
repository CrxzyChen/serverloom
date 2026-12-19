const { randomUUID } = require('node:crypto')
const { targetsCurrent } = require('./store.cjs')
const { describe, failures, sources } = require('./service-view.mjs')
const { validHealth, stageNames } = require('./service-health.mjs')

// Only explicitly selected services get a local record. Never persist a complete
// query, its output, or a container's changing display age.
const hostKey = t => JSON.stringify([t.id,t.version,t.authorizationId])
const unavailable = () => new Error('无法读写本机加密关注记录，原记录已保留')
const changed = () => new Error('连接或服务列表已变化，请重新查询')
const current = (data,target) => targetsCurrent(data,[target]) &&
  data.servers.some(s => s.id===target.id && s.configStatus==='configured')
const lookup = (data,target) => data.serviceFollows?.find(group=>hostKey(group.target)===hostKey(target))
const brief = item => {
  const {id,name,state,health,exit,load,sub,result,restarts,changedAt}=item
  return {id,name,state,health,exit,load,sub,result,restarts,changedAt}
}
const label = (row,text,at) => [{at,text},...row.history].slice(0,12)
// Old follows have no watch. Only a complete, deliberately saved consent
// record can be used to make an unattended connection.
function validWatch(w) {
  return w === undefined || (w && typeof w.enabled === 'boolean' && typeof w.notify === 'boolean' &&
    typeof w.revision === 'string' && /^[a-f0-9-]{36}$/.test(w.revision) &&
    [w.startedAt,w.due,w.since,w.checkedAt,w.pendingAt].every(x=>Number.isSafeInteger(x) && x>=0) &&
    w.startedAt>0 && w.due>0 && w.pendingAt<=w.checkedAt && typeof w.requiresHealth === 'boolean' &&
    validHealth(w) && Array.isArray(w.events) && w.events.length<=12 && w.events.every(e=>
      e && ['alert','recovery'].includes(e.kind) && typeof e.batch === 'string' &&
      (e.stage===undefined || Object.hasOwn(stageNames,e.stage) && Number.isSafeInteger(e.stageAt) && e.stageAt>=e.at) &&
      typeof e.status === 'string' && ['posted','pending','failed','muted','maintenance','unsupported'].includes(e.delivery) &&
      [e.at,e.firstAt,e.since].every(t=>Number.isSafeInteger(t) && t>0)))
}

function observe(row,source,at,continuous) {
  const {kind,id,name,last}=row
  if (!source || source.state!=='ok' || source.partial) {
    const status = source?.partial ? '列表不完整' : failures[source?.state] || '查询失败'
    return {...row,at,status,tone:'unknown',last:null}
  }
  const match=source.items.find(item=>item.id===id)
  if (!match) {
    const replaced=kind==='docker' && source.items.filter(item=>item.name===name).length===1
    const status=replaced?'同名容器已更换':'未再列出'
    return {...row,at,status,tone:'unknown',last:null,
      history:row.status===status ? row.history : label(row,status,at)}
  }
  const item=brief(match)
  const [tone,status]=describe(kind,item)
  const recent=last && continuous && at>=row.at && at-row.at<=300
  const changes=[]
  if (!row.at) changes.push('开始关注 · '+status)
  else if (!recent) {
    if (!last || row.status!==status || last.restarts!==item.restarts || name!==item.name)
      changes.push('重新观察 · '+status)
  } else {
    if (row.status!==status) {
      const recovery=row.tone==='bad' && tone==='ok' && (kind!=='docker' || item.health==='healthy')
      changes.push((recovery?'观察到恢复 · ':'')+row.status+' → '+status)
    }
    if (item.restarts!=null && last.restarts!=null && item.restarts!==last.restarts)
      changes.push('重启计数 '+last.restarts+' → '+item.restarts)
    if (name!==item.name) changes.push('原名 '+name)
    if (!changes.length && (last.exit!==item.exit || last.result!==item.result ||
        last.sub!==item.sub || (item.changedAt && last.changedAt && item.changedAt!==last.changedAt)))
      changes.push('状态详情有变化 · '+status)
  }
  return {...row,at,name:item.name,status,tone,last:item,
    history:changes.length ? label(row,changes.join(' · '),at) : row.history}
}

function pruneFollows(data) {
  if (Array.isArray(data.serviceFollows))
    data.serviceFollows=data.serviceFollows.filter(g=>g?.target && targetsCurrent(data,[g.target]))
}

class ServiceFollows {
  constructor(store,storage,clock=()=>Math.floor(Date.now()/1000)) {
    Object.assign(this,{store,storage,clock})
    this.live=new Map()
    this.latest=null
  }
  decode(group) {
    if (!group) return []
    try {
      const {key,rows}=JSON.parse(this.storage.decryptString(Buffer.from(group.sealed,'base64')))
      if (key!==hostKey(group.target) || !Array.isArray(rows) || rows.length!==group.count ||
          rows.length>32 || rows.some(r=>!sources.includes(r.kind) || !r.id || !r.uid ||
            !Array.isArray(r.history) || r.history.length>12 || !validWatch(r.watch))) throw unavailable()
      if (group.restored) for (const row of rows) {
        if (row.watch) row.watch = {...row.watch,enabled:false,pendingAt:0}
      }
      return rows
    } catch { throw unavailable() }
  }
  save(data,target,rows) {
    const key=hostKey(target)
    const other=(data.serviceFollows||[]).filter(g=>g.target.id!==target.id)
    if (rows.length>32 || rows.length+other.reduce((n,g)=>n+g.count,0)>256)
      throw new Error('每台主机最多关注 32 项，本机共 256 项')
    if (rows.length) {
      try {
        if (!this.storage.isEncryptionAvailable()) throw unavailable()
        const sealed=this.storage.encryptString(JSON.stringify({key,rows})).toString('base64')
        other.push({target,count:rows.length,sealed})
      } catch { throw unavailable() }
    }
    data.serviceFollows=other
  }
  async list(scope) {
    const data=await this.store.read()
    const result={rows:[],error:''}
    for (const group of data.serviceFollows||[]) {
      const {target}=group
      if (scope && hostKey(target)!==hostKey(scope)) continue
      if (!targetsCurrent(data,[target])) continue
      try {
        const key=hostKey(target)
        for (const {last,...row} of this.decode(group)) {
          const now=this.live.get(key)
          result.rows.push({...row,key,live:now===row.at,failed:now===false,
            restarts:last?.restarts,exit:last?.exit})
        }
      } catch { result.error=unavailable().message }
    }
    return result
  }
  invalidate(servers) {
    if (this.latest && !targetsCurrent({servers},[this.latest.target])) this.latest=null
    for (const key of this.live.keys()) {
      const [id,version,authorizationId]=JSON.parse(key)
      if (!targetsCurrent({servers},[{id,version,authorizationId}])) this.live.delete(key)
    }
  }
  has(data,target) { return !!lookup(data,target) }
  started(data,target) {
    const key=hostKey(target)
    if (!this.live.has(key) && this.has(data,target)) this.live.set(key,null)
  }
  pause() {
    this.latest=null
    this.live.clear()
  }
  fail(target) {
    const key=hostKey(target)
    if (this.latest && hostKey(this.latest.target)===key) this.latest=null
    if (this.live.has(key)) this.live.set(key,false)
  }
  async record(data,job,reading,onlyFollowed) {
    const {target,abort}=job
    const key=hostKey(target)
    if (this.has(data,target)) {
      await this.store.update(next=>{
        abort.signal.throwIfAborted()
        if (!current(next,target)) throw changed()
        const rows=this.decode(lookup(next,target))
        if (!rows.length) return
        const previous=this.live.get(key)
        this.save(next,target,rows.map(row=>observe(row,reading[row.kind],reading.at,previous===row.at)))
      })
    }
    abort.signal.throwIfAborted()
    this.live.set(key,reading.at)
    this.latest=onlyFollowed ? null : {target,reading,requestId:job.id}
  }
  // The renderer selects an ID from the last foreground result. It cannot
  // supply a label, timestamp or finding to be saved as an observation.
  async change(input) {
    const {id,connectionVersion:version,authorizationId,kind,serviceId,remove,requestId}=input||{}
    const target={id,version,authorizationId}
    if (!sources.includes(kind) || typeof serviceId!=='string' || !serviceId ||
        ![id,version,authorizationId].every(x=>typeof x==='string')) throw changed()
    await this.store.update(data=>{
      if (!targetsCurrent(data,[target])) throw changed()
      const rows=this.decode(lookup(data,target))
      const index=rows.findIndex(row=>row.kind===kind && row.id===serviceId)
      if (remove) {
        if (index<0 || rows[index].uid!==remove) throw changed()
        rows.splice(index,1)
      } else {
        const last=this.latest,source=last?.reading[kind]
        const age=this.clock()-last?.reading.at
        if (!current(data,target) || !last || last.requestId!==requestId ||
            hostKey(last.target)!==hostKey(target) || age< -5 || age>90 || index>=0 ||
            source?.state!=='ok' || source.partial) throw changed()
        const item=source.items.find(x=>x.id===serviceId)
        if (!item) throw changed()
        rows.push(observe({kind,id:item.id,name:item.name,uid:randomUUID(),history:[]},
          source,last.reading.at,false))
      }
      this.save(data,target,rows)
    })
    return this.list()
  }
}
module.exports={ServiceFollows,observe,pruneFollows,hostKey,current,lookup}
