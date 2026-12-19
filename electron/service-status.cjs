const commands = require('../mobilecore/internal/serviceview/commands.json')
const { targetsCurrent } = require('./store.cjs')

// Match mobilecore/internal/serviceview. Keep only selected status fields.
// In particular no raw stderr, command lines, labels or unit descriptions
// cross the renderer boundary.
const maxItems = 512
const allowedWord = /^[a-z][a-z0-9-]{0,35}$/
const allowedKeys = new Set(['Id','LoadState','ActiveState','SubState','Result','NRestarts','StateChangeTimestamp'])
const units = { second:'秒', minute:'分钟', hour:'小时', day:'天', week:'周', month:'个月', year:'年' }

function container(line) {
  const cols = line.split('|')
  const [id,name,state,status] = cols
  if (cols.length !== 4 || !/^[a-f0-9]{64}$/.test(id) || !/^[A-Za-z0-9][A-Za-z0-9_.-]{0,254}$/.test(name) ||
      !/^(created|restarting|running|removing|paused|exited|dead)$/.test(state)) return
  const item = { id,name,state }
  const health = status.match(/\((healthy|unhealthy|health: starting)\)$/)?.[1]
  if (health) item.health = health === 'health: starting' ? 'starting' : health
  const code = status.match(/^(?:Exited|Restarting) \(([0-9]{1,3})\)/)?.[1]
  if (code !== undefined && +code <= 255) item.exit = +code
  const age = status.match(/^(?:Up|Exited \([0-9]{1,3}\)|Restarting \([0-9]{1,3}\)) (?:about )?(an?|[0-9]{1,6}) (second|minute|hour|day|week|month|year)s?\b/i)
  if (age) item.age = (Number.isNaN(+age[1]) ? 1 : +age[1]) + units[age[2].toLowerCase()]
  return item
}

function service(block,remote) {
  const p = new Map()
  for (const line of block.split('\n')) {
    const i = line.indexOf('='), key = line.slice(0,i)
    if (i < 0 || !allowedKeys.has(key) || p.has(key) || line.length - i > 256) return
    p.set(key,line.slice(i+1))
  }
  const id = p.get('Id') || '', state=p.get('ActiveState'), load=p.get('LoadState'), sub=p.get('SubState')
  const result=p.get('Result')
  if (!/^[a-zA-Z0-9_@:.\\-]{1,247}\.service$/.test(id) ||
      ![state,load,sub].every(word => word && allowedWord.test(word)) ||
      result && !allowedWord.test(result)) return
  const item = {id,name:id,state,load,sub}
  if (result) item.result=result
  if (/^[0-9]{1,9}$/.test(p.get('NRestarts'))) item.restarts=Number(p.get('NRestarts'))
  const m = p.get('StateChangeTimestamp')?.match(/^(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) (\d{4}-\d\d-\d\d) (\d\d:\d\d:\d\d) UTC$/)
  if (m) {
    const iso=m[1]+'T'+m[2]+'Z', stamp=Date.parse(iso)
    if (stamp>0 && stamp/1000<=remote+5 && new Date(stamp).toISOString().replace('.000Z','Z')===iso)
      item.changedAt=stamp/1000
  }
  return item
}

function parseSource(kind,{code,stdout='',stderr=''},now) {
  if (Buffer.byteLength(stdout)>262144 || Buffer.byteLength(stderr)>4096) return {state:'oversize'}
  if (code!==0) {
    if (code===127) return {state:'absent'}
    if (code===126 || /permission denied|access denied|operation not permitted/i.test(stderr)) return {state:'denied'}
    if (/cannot connect|connection refused|failed to connect to bus|not been booted with systemd|no such file or directory/i.test(stderr)) return {state:'unavailable'}
    if (/unknown option|unknown flag|template parsing/i.test(stderr)) return {state:'unsupported'}
    return {state:'failed'}
  }
  const raw=stdout.replaceAll('\r\n','\n')
  const m=raw.match(/^NT6 ([0-9]{1,12})\n/)
  if (!m || raw.includes('\ufffd')) return {state:'invalid'}
  const remote=Number(m[1]), seen=new Set()
  const source={state:'ok',items:[]}
  if (Math.abs(remote-now)>120) source.skew=true
  if (stderr.trim()) source.partial=true
  const blocks=raw.slice(m[0].length).split(kind==='docker'?'\n':'\n\n')
  for (const chunk of blocks) {
    const block=chunk.replace(/^\n+|\n+$/g,'')
    if (!block) continue
    if (source.items.length>=maxItems) {source.partial=true; break}
    const item=kind==='docker'?container(block):service(block,remote)
    if (!item || seen.has(item.id)) {source.partial=true; continue}
    source.items.push(item)
    seen.add(item.id)
  }
  if (source.partial && !source.items.length) source.state='invalid'
  return source
}

class ServiceStatus {
  constructor(store,collector,blocked=()=>false,timeout=24000) {
    Object.assign(this,{store,collector,blocked,timeout})
  }
  cancel(id,reason='服务查询已取消') {
    const current=this.current
    if (current && (id===undefined || id===current.id)) current.abort.abort(new Error(reason))
  }
  changed(servers) {
    if (this.current && !targetsCurrent({servers},[this.current.target]))
      this.cancel(undefined,'连接已变化，请重新打开服务状态')
  }
  async read(input) {
    const {requestId,id,connectionVersion:version,authorizationId}=input || {}
    if (typeof requestId!=='string' || !/^[a-zA-Z0-9_-]{1,80}$/.test(requestId) ||
        !id || !version || ![id,version,authorizationId].every(x=>typeof x==='string' && x.length<=256))
      throw new Error('服务查询目标无效')
    if (this.blocked()) throw new Error('当前暂停连接，请稍后重试')
    this.cancel()
    const job=this.current={id:requestId,target:{id,version,authorizationId},abort:new AbortController()}
    const {signal}=job.abort
    const timer=setTimeout(()=>job.abort.abort(new Error('服务查询超时，请稍后重试')),this.timeout)
    const interrupted=new Promise((_,reject)=>signal.addEventListener('abort',()=>reject(signal.reason),{once:true}))
    const valid=async()=>{
      const data=await this.store.read()
      signal.throwIfAborted()
      if (this.blocked() || this.current!==job || !targetsCurrent(data,[job.target]) ||
          data.servers.find(s=>s.id===id)?.configStatus!=='configured') throw new Error('连接已变化或未配置，请重新核对')
    }
    const run=async()=>{
      await valid()
      const result=await this.collector.connected(id,version,async session=>{
        signal.throwIfAborted()
        const read=async kind=>{
          try {
            const response=await this.collector.workbench.command(session.id,commands[kind],'',13500)
            signal.throwIfAborted()
            return parseSource(kind,response,Math.floor(Date.now()/1000))
          } catch(e) {
            signal.throwIfAborted()
            const state=e.code==='SSH_COMMAND_TIMEOUT'?'timeout':/查询结果超过上限/.test(e.message)?'oversize':'failed'
            return {state}
          }
        }
        const [docker,systemd]=await Promise.all([read('docker'),read('systemd')])
        return {at:Math.floor(Date.now()/1000),docker,systemd}
      },{signal,execOnly:true}).catch(error=>{
        signal.throwIfAborted()
        if (/指纹|verification failed/i.test(error.message)) throw new Error('主机指纹未通过核验，请检查 SSH 信任配置')
        throw new Error('无法建立只读连接，请核对 SSH 配置和网络')
      })
      await valid()
      return result
    }
    try { return await Promise.race([run(),interrupted]) }
    finally { clearTimeout(timer); if(this.current===job)this.current=null }
  }
}
module.exports={ ServiceStatus, parseSource }
