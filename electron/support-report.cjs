const {randomUUID}=require('node:crypto')
const {writeFile}=require('node:fs/promises')
const {watchRules}=require('./inspection-alerts.mjs')

const pick=(value,allowed)=>allowed.includes(value)?value:'unknown'
const version=value=>typeof value==='string' && /^(?:codex-cli )?\d{1,6}\.\d{1,6}\.\d{1,6}(?:-(?:alpha|beta|rc)\.\d{1,6})?$/.test(value)?value:'unknown'
const time=value=>{
  const t=Number.isSafeInteger(value)?value*1000:
    typeof value==='string'&&/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,3})?Z$/.test(value)?Date.parse(value):NaN
  return Number.isSafeInteger(t)&&t>=0&&t<253402300800000?new Date(t).toISOString():null
}
const array=value=>Array.isArray(value)?value:[]
// Project onto a closed schema. No redaction of free-form messages, file paths,
// labels or log text is required because these fields never enter the output.
function supportReport(info,data,now=Date.now()){
  const errors=new Map()
  const count=(category,when)=>{
    const item=errors.get(category)||{category,count:0,lastAt:null}
    item.count++
    const at=time(when)
    if(at&&(!item.lastAt||at>item.lastAt))item.lastAt=at
    errors.set(category,item)
  }
  for(const s of array(data?.servers)){
    const c=s?.lastConnection
    if(c?.status==='failed'){
      const reason=pick(c.reason,['ssh_missing','host_key_changed','host_key_untrusted','key_permissions','key_unreadable','key_format','key_passphrase','authentication','key_load','network','refused','timeout','ssh_error','unexpected_response'])
      count('ssh.'+reason,c.checkedAt)
    }
  }
  for(const run of array(data?.runs)){
    if(['failed','interrupted','timeout','timed_out'].includes(run?.status))count('task.'+run.status,run.endedAt)
  }
  for(const event of array(data?.inspectionWatch?.events)){
    if(event?.kind==='alert' && typeof event.rule==='string' && Object.hasOwn(watchRules,event.rule))
      count('inspection.'+event.rule,event.at)
  }
  return {
    generatedAt:new Date(now).toISOString(),
    versions:{desktop:version(info.app),runtime:version(info.runtimeVersion),electron:version(info.electron),
      bundledCollector:version(info.collector),os:version(info.os)},
    components:{
      platform:pick(info.platform,['win32','darwin','linux']),arch:pick(info.arch,['x64','arm64']),
      startup:info.recovery===true?'recovery':'normal',ledger:data?'readable':'unavailable',
      runtime:pick(info.runtime,['starting','ready','stopped','error','idle']),
      scheduler:!data||info.recovery?'inactive':data.scheduler?.paused?'paused':'enabled',
      notifications:pick(info.notifications,['available','unsupported','failed']),
      updater:pick(info.updater,['idle','checking','current','error','available','downloading','ready','waiting','installing'])
    },
    errors:[...errors.values()].sort((a,b)=>a.category.localeCompare(b.category))
  }
}

class SupportReport {
  constructor(load,choose,clock=Date.now){this.load=load;this.choose=choose;this.clock=clock}
  async preview(){
    const {info,data}=await this.load()
    const now=this.clock()
    const body=JSON.stringify(supportReport(info,data,now),null,2)+'\n'
    const preview={token:randomUUID(),body,expires:now+300000}
    this.previewed=preview
    return {...preview}
  }
  async export(token){
    const item=this.previewed
    if(!item||token!==item.token||item.expires<=this.clock()||this.busy)throw new Error('预览已过期或正在导出，请重新预览')
    this.busy=true
    try {
      const result=await this.choose()
      if(result.canceled||!result.filePath)return false
      if(item!==this.previewed||this.clock()>=item.expires)throw new Error('预览已过期，请重新预览')
      if(!result.filePath.toLowerCase().endsWith('.json'))throw new Error('请选择新的 JSON 文件')
      try {await writeFile(result.filePath,item.body,{flag:'wx',mode:0o600})}
      catch(e){ throw new Error(e.code==='EEXIST'?'同名文件已存在，请选择新文件名':'导出失败，请检查目录权限和空间') }
      this.previewed=null
      return true
    }finally{this.busy=false}
  }
}
module.exports={SupportReport,supportReport}
