const { readFile, mkdtemp, writeFile } = require('node:fs/promises')
const { join } = require('node:path')
const { tmpdir } = require('node:os')
const { createHash, randomUUID } = require('node:crypto')
const {readGauge}=require('./resource-history.cjs')
const semver = require('semver')
const quote = value => "'" + String(value).replace(/'/g, "'\\''") + "'"
const binary = '/usr/local/lib/serverloom-collector/collector'
function serviceDiagnosis(output, rawError) {
 const properties={}
 for(const line of output.split(/\r?\n/)){const i=line.indexOf('=');if(i>0)properties[line.slice(0,i)]=line.slice(i+1)}
 let reason='query_failed',message='采集器查询失败，请查看服务诊断。'
 if(properties.LoadState==='not-found'){reason='unit_missing';message='采集器程序存在，但系统服务尚未安装完整。请在监控设置中重新部署。'}
 else if(properties.ActiveState==='failed'||(properties.Result&&properties.Result!=='success')){reason='service_failed';message=`采集服务启动失败（${properties.Result||'failed'}，退出状态 ${properties.ExecMainStatus||'未知'}）。请查看启动日志。`}
 else if(properties.ActiveState==='inactive'){reason='service_stopped';message='采集服务已停止，尚未建立查询通道。点击“启动并验证”恢复采集。'}
 else if(properties.ActiveState==='activating'){reason='service_starting';message='采集服务正在启动或重启，请稍后重试；持续重启时查看启动日志。'}
 else if(/permission denied/i.test(rawError)){reason='socket_permission';message='当前 SSH 账户没有查询通道权限，请重新部署以修复查询组权限。'}
 else if(/no such file or directory/i.test(rawError)){reason='socket_missing';message='采集器查询通道不存在，尚未确认服务可用。请查看诊断，或点击“启动并验证”。'}
 return {reason,message,properties,rawError}
}
function request(value) {
  if (!value || !['status','catalog','history'].includes(value.op)) throw new Error('不支持的监控查询')
  const q={protocol:1,op:value.op}
  if(value.op==='history'){
    if(!Number.isSafeInteger(value.from)||!Number.isSafeInteger(value.to)||value.from<0||value.to<=value.from||value.to-value.from>366*86400)throw new Error('历史查询时间范围无效')
    if(typeof value.metric!=='string'||value.metric.length>80||typeof value.entity!=='string'||value.entity.length>128)throw new Error('指标或网卡无效')
    Object.assign(q,{from:value.from,to:value.to,metric:value.metric,entity:value.entity,maxPoints:300})
  }
  return q
}
// Legacy Linux query clients append a delimiter after the JSON body. At
// a decoder boundary it can remain unread and reset the socket. Prefix one
// JSON whitespace byte so old binaries also return the full requested series.
function queryPayload(query) {
 const body=JSON.stringify(query)
 return Buffer.byteLength(body)%128===0 ? ' '+body : body
}
function configuration(value={}){
 const c={version:1,intervalSeconds:value.intervalSeconds??5,budgetMiB:value.budgetMiB??1024,modules:value.modules??['network','system']}
 if(!Number.isInteger(c.intervalSeconds)||c.intervalSeconds<5||c.intervalSeconds>300||!Number.isInteger(c.budgetMiB)||c.budgetMiB<64||c.budgetMiB>102400||!Array.isArray(c.modules)||!c.modules.length||new Set(c.modules).size!==c.modules.length||c.modules.some(m=>!['network','system'].includes(m)))throw new Error('采集配置无效')
 return c
}
class Collector {
 constructor(workbench,resourceDir,emit=()=>{}){this.workbench=workbench;this.resourceDir=resourceDir;this.emit=emit;this.busy=new Set()}
 async connected(serverId, version, fn, options = {}) {
  const session = await this.workbench.open(serverId, 'files', 80, 24, true, version, options)
  const stop = () => this.workbench.close(session.id)
  options.signal?.addEventListener('abort', stop, { once: true })
  try { options.signal?.throwIfAborted(); return await fn(session) }
  finally { options.signal?.removeEventListener('abort', stop); stop() }
 }
 async lightStatus(serverId, version, signal) {
  // Keep the group path independent of history, installation, sudo and service logs.
  return this.connected(serverId, version, async s => {
   const probe = await this.command(s, `if [ -x ${binary} ]; then printf installed; else printf absent; fi`)
   if (probe === 'absent') return { installed: false }
   if (probe !== 'installed') throw new Error('无法识别安装状态')
   signal.throwIfAborted()
   const raw = await this.command(s, `${binary} query`, queryPayload(request({ op: 'status' })))
   const reply = JSON.parse(raw)
   if (reply?.protocol !== 1) return { installed: true, incompatible: true }
   if (reply.ok !== true) throw new Error('采集器暂时无法返回状态')
   return { installed: true, status: reply.data }
  }, { signal, execOnly: true })
 }
 async command(s,cmd,input='',timeout=15000){const r=await this.workbench.command(s.id,cmd,input,timeout);if(r.code!==0)throw new Error(r.stderr.trim().slice(-3000)||`远程操作失败 (${r.code})`);return r.stdout}
 async diagnose(s,error){
  let output='',logs='',diagnosticError=''
  try{output=await this.command(s,'systemctl show serverloom-collector.service --no-pager -p LoadState -p ActiveState -p SubState -p Result -p ExecMainCode -p ExecMainStatus -p NRestarts -p UnitFileState')}catch(e){diagnosticError=e.message}
  // Explicitly bounded read-only logs. Never request an interactive sudo password.
  try{logs=await this.command(s,'if sudo -n true 2>/dev/null; then sudo -n journalctl -u serverloom-collector.service -n 30 --no-pager -o cat; else journalctl -u serverloom-collector.service -n 30 --no-pager -o cat; fi')}catch(e){logs=`无法读取日志：${e.message}`}
  return {...serviceDiagnosis(output,error.message||String(error)),logs:logs.slice(-10000),diagnosticError}
 }
 async query(serverId,value,version){const q=request(value);return this.connected(serverId,version,async s=>{
  const probe=await this.command(s,`if [ -x ${binary} ]; then printf installed; else printf absent; fi`)
  if(probe==='absent')return {installed:false}
  let raw;try{raw=await this.command(s,`${binary} query`,queryPayload(q))}catch(e){const diagnostic=await this.diagnose(s,e);return {installed:true,unavailable:true,error:diagnostic.message,diagnostic}}
  const reply=JSON.parse(raw);if(reply.protocol!==1)throw new Error('采集器查询协议不兼容，请升级客户端');if(!reply.ok)throw new Error(reply.error||'采集器查询失败');return {installed:true,...reply}
 })}
 async snapshot(serverId,value,version){
  const q=request({...value,op:'history',metric:'network.rx_bytes',entity:value.entity||''})
  return this.connected(serverId,version,async s=>{
   const probe=await this.command(s,`if [ -x ${binary} ]; then printf installed; else printf absent; fi`)
   if(probe==='absent')return {installed:false}
   const read=async query=>{const reply=JSON.parse(await this.command(s,`${binary} query`,queryPayload(query)));if(reply.protocol!==1)throw new Error('查询协议不兼容，请升级客户端');if(!reply.ok)throw new Error(reply.error);return reply.data}
   let status
   try { status=await read({protocol:1,op:'status'}) }
   catch(error){
    const info=JSON.parse(await this.command(s,`${binary} version`))
    const diagnostic=await this.diagnose(s,error)
    return {installed:true,unavailable:true,error:diagnostic.message,diagnostic,status:{...info,error:diagnostic.message,modules:{}},catalog:[]}
   }
   // CPU, memory and mount histories bind their entity using status.
   // Only a network query needs the potentially expensive interface catalog.
   if(value.resource) {
    const gauge=await readGauge(status,value,q,read)
    return {installed:true,status,catalog:[],entity:q.entity,rx:null,tx:null,gauge}
   }
   const catalog=await read({protocol:1,op:'catalog'})
   const interfaces=catalog.filter(m=>m.name==='network.rx_bytes').map(m=>m.entity)
   if(value.strictEntity && q.entity && !interfaces.includes(q.entity))
    return {installed:true,status,catalog,entity:q.entity,rx:null,tx:null,noInterface:true}
   const entity=interfaces.includes(q.entity)?q.entity:interfaces.find(n=>n!=='lo')||interfaces[0]
   if(!entity)return {installed:true,status,catalog,entity:'',rx:null,tx:null}
   const rx=await read({...q,entity}),tx=await read({...q,entity,metric:'network.tx_bytes'})
   return {installed:true,status,catalog,entity,rx,tx}
  })
 }
 async systemHistory(serverId, { from, to }, version, signal) {
  const metrics = ['load1', 'load5', 'load15', 'MemAvailable', 'MemTotal']
  return this.connected(serverId, version, async s => {
   const readings = {}
   for (const field of metrics) {
    signal?.throwIfAborted()
    const query = request({ op: 'history', from, to, entity: 'host', metric: 'system.' + field })
    const reply = JSON.parse(await this.command(s, binary + ' query', queryPayload(query)))
    if (reply.protocol !== 1 || reply.ok !== true) throw new Error('系统指标不可用，请检查采集器版本和服务状态')
    const data = reply.data
    if (data?.metric !== query.metric || data.entity !== query.entity || data.from !== from || data.to !== to) throw new Error('系统指标与目标时间范围不匹配')
    readings[field] = data
   }
   return readings
  }, { signal, execOnly: true })
 }
 async install(serverId,value,version){
  if(this.busy.has(serverId))throw new Error('此服务器已有采集器维护任务');this.busy.add(serverId)
  const progress=message=>this.emit({method:'collector/progress',params:{serverId,message}})
  try {
   const config=configuration(value), manifest=JSON.parse(await readFile(join(this.resourceDir,'manifest.json'),'utf8'))
   if(manifest.protocol!==1||manifest.schema!==2||!semver.valid(manifest.version))throw new Error('客户端采集器资源版本不兼容')
   const result=await this.connected(serverId,version,async s=>{
    progress('检查 Linux、systemd 和管理员权限')
    const env=JSON.parse(await this.command(s,`test "$(uname -s)" = Linux && test -d /run/systemd/system && printf '{"arch":"%s","user":"%s","uid":%s}' "$(uname -m)" "$(id -un)" "$(id -u)"`))
    const arch={x86_64:'amd64',aarch64:'arm64'}[env.arch];if(!arch)throw new Error('首版支持 Linux x64 / ARM64 和 systemd')
    if(!/^[a-zA-Z0-9_.-]+$/.test(env.user))throw new Error('当前登录用户名格式暂不支持自动部署')
    const sudo=env.uid===0?'':'sudo -n '
    if(sudo){
     const permission=await this.workbench.command(s.id,'sudo -n true')
     if(permission.code!==0){
      const reason=/password is required|a terminal is required|no tty present/i.test(permission.stderr||'')?'sudo 要求在终端由本人验证':'未获得免交互 sudo 授权'
      throw new Error(`SSH 已登录普通账户，${reason}。自动安装需要已有的管理员连接，尚未上传文件或修改服务。请勿在聊天中发送密码。`)
     }
    }
    const existing=await this.command(s,`if [ -x ${binary} ]; then ${binary} version; else printf '{}'; fi`)
    const previous=JSON.parse(existing)
    if(previous.version&&(!semver.valid(previous.version)||!semver.valid(manifest.version)||semver.gt(previous.version,manifest.version)))throw new Error('服务器采集器版本更新，不能使用此客户端降级')
    if(previous.schema && previous.schema!==manifest.schema)throw new Error('此升级涉及数据结构变化，需要专用迁移流程；已保留现有服务')
    // Mirror the collector's 64 MiB pause threshold using unprivileged
    // available blocks. Unsupported stat formats still use the health check.
    const space=await this.workbench.command(s.id,"if [ -d /var/lib/serverloom-collector ]; then stat -f -c '%a %S' /var/lib/serverloom-collector; else stat -f -c '%a %S' /var/lib; fi")
    const blocks=space.code===0 && /^(\d+) (\d+)$/.exec(space.stdout.trim())
    if(blocks&&Number(blocks[2])>0&&Number(blocks[1])*Number(blocks[2])<64*1048576)
     throw new Error('采集数据分区可用空间不足 64 MiB，服务将暂停采样。请检查分区占用后再安装。尚未上传文件或停止原服务。')
    const name=`serverloom-collector-linux-${arch}`
    for(const file of [name,'install.sh']){const bytes=await readFile(join(this.resourceDir,file));if(createHash('sha256').update(bytes).digest('hex')!==manifest.files[file])throw new Error('采集器资源校验失败')}
    const stage=`/tmp/serverloom-deploy-${randomUUID()}`
    await this.command(s,`umask 077; mkdir ${quote(stage)}`)
    progress('上传并校验采集器')
    const local=await mkdtemp(join(tmpdir(),'serverloom-collector-'));await writeFile(join(local,'config.json'),JSON.stringify(config),{mode:0o600})
    await this.workbench.transfer(s.id,`${stage}/collector`,join(this.resourceDir,name),true)
    await this.workbench.transfer(s.id,`${stage}/install.sh`,join(this.resourceDir,'install.sh'),true)
    await this.workbench.transfer(s.id,`${stage}/config.json`,join(local,'config.json'),true)
    const checksum=(await this.command(s,`sha256sum ${quote(stage+'/collector')} ${quote(stage+'/install.sh')} ${quote(stage+'/config.json')}`)).trim().split('\n').map(line=>line.trim().split(/\s+/)[0])
    const expectedConfig=createHash('sha256').update(JSON.stringify(config)).digest('hex')
    if(checksum[0]!==manifest.files[name]||checksum[1]!==manifest.files['install.sh']||checksum[2]!==expectedConfig)throw new Error('服务器上传校验失败')
    if (version) await this.workbench.verifyTarget(s.id)
    progress('安装系统服务并验证；失败时恢复旧程序和配置')
    // Stopping a busy unit can consume the full 90 s systemd stop window.
    // Leave the installer time for health checks and rollback on failure.
    try {
     await this.command(s,`${sudo}sh ${quote(stage+'/install.sh')} ${quote(stage)} ${quote(env.user)}`,'',240000)
    } catch(error) {
     if(error.code==='SSH_COMMAND_TIMEOUT')throw new Error('安装等待超时，远端结果尚未确认。请先刷新监控并核对服务和采集器版本，再决定是否重试。',{cause:error})
     throw error
    }
    return {installed:true}
   })
   progress('重新连接并验证监控查询权限')
   const status=await this.query(serverId,{op:'status'},version);if(!status.data?.lastSample)throw new Error(status.error||'服务已安装，但尚未验证首批采样；请重试查询')
   if(status.data.version!==manifest.version||status.data.schema!==manifest.schema||status.data.protocol!==manifest.protocol)
    throw new Error('运行中的采集器与本次安装版本不一致，请检查服务状态和回退结果。')
   if(status.data.error)throw new Error('采集器已启动，但采样异常，请检查服务诊断。')
   progress('采集器已启用');return {...result,status}
  } finally {this.busy.delete(serverId)}
 }
 async manage(serverId,action,version){
  if(!['start','stop','disable','uninstall'].includes(action))throw new Error('不支持的维护操作')
  if(this.busy.has(serverId))throw new Error('请等待当前维护任务完成');this.busy.add(serverId)
  try{return await this.connected(serverId,version,async s=>{
   const sudo=await this.command(s,'id -u');const prefix=sudo.trim()==='0'?'':'sudo -n '
   let command=action==='disable'?`${prefix}systemctl stop serverloom-collector && ${prefix}systemctl disable serverloom-collector`:`${prefix}systemctl ${action} serverloom-collector`
   if(action==='uninstall'){
    const base='/usr/local/lib/serverloom-collector',config='/etc/serverloom-collector'
    const files=[`${base}/collector`,`${base}/previous`,`${base}/collector.next`,'/etc/systemd/system/serverloom-collector.service']
    const script=`set -eu; test "$(readlink -f ${quote(base)})" = ${quote(base)}; test "$(readlink -f ${quote(config)})" = ${quote(config)}; test ! -L ${quote(config+'/managed')}; test "$(cat ${quote(config+'/managed')})" = serverloom-collector-v1; printf '%s\\n' ${files.map(quote).join(' ')}; systemctl stop serverloom-collector; systemctl disable serverloom-collector; rm -f -- ${files.map(quote).join(' ')}; systemctl daemon-reload; ls -ld ${quote(base)} ${quote(config)}`
    command=`${prefix}sh -c ${quote(script)}`
   }
   if (version) await this.workbench.verifyTarget(s.id)
   await this.command(s,command,'',30000)
   if(action==='start'){
    try{await this.command(s,`attempt=0; until ${binary} health; do attempt=$((attempt+1)); if [ "$attempt" -ge 10 ]; then exit 1; fi; sleep 1; done`,'',25000)}
    catch(error){const diagnostic=await this.diagnose(s,error);return {completed:false,action,diagnostic,message:diagnostic.message}}
   }
   return {completed:true,action,retainedData:true}
  })}finally{this.busy.delete(serverId)}
 }
}
module.exports={Collector,request,configuration,quote,serviceDiagnosis}
