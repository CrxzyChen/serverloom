const {createHash}=require('node:crypto')
const metrics=Object.freeze({cpu:'system.cpu_percent',memory:'system.memory_percent',disk:'filesystem.used_percent'})
const validMount=value=>typeof value==='string'&&value.startsWith('/')&&Buffer.byteLength(value)<=256&&
  !/[\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028-\u202e\u2066-\u2069]/u.test(value)
const diskEntity=mount=>'mount-'+createHash('sha256').update(mount).digest('hex')

async function readGauge(status,options,range,read) {
  const key=options.resource
  if(!Object.hasOwn(metrics,key)||typeof key!=='string')throw new Error('资源指标无效')
  const metric=metrics[key]
  const supported=Array.isArray(status?.capabilities)&&status.capabilities.includes('resources.history.v1')
  const disks=status?.resources?.disks
  const mounts=Array.isArray(disks)?[...new Set(disks.slice(0,64).map(d=>d?.mount).filter(validMount))]:[]
  const mount=key==='disk'?(options.mount||mounts[0]||'/'):''
  if(key==='disk'&&!validMount(mount))throw new Error('磁盘挂载点无效')
  const entity=key==='disk'?diskEntity(mount):'host'
  const result={key,mount,mounts,supported}
  if(!supported)return result
  const query={protocol:1,op:'history',from:range.from,to:range.to,maxPoints:range.maxPoints,metric,entity}
  const data=await read(query)
  if(data?.metric!==metric||data.entity!==entity||data.from!==query.from||data.to!==query.to||
    !Number.isSafeInteger(data.stepSeconds)||data.stepSeconds<1||
    !Array.isArray(data.points)||data.points.length>query.maxPoints)
    throw new Error('资源历史与目标或时间不一致')
  const points=[]
  for(const p of data.points) {
    if(!Number.isSafeInteger(p?.time)||p.time<query.from-data.stepSeconds||p.time>=query.to||
      (points.length && p.time<=points.at(-1).time))throw new Error('资源历史时间戳无效')
    const value=Number.isFinite(p.value)&&p.value>=0&&p.value<=100&&!(p.invalid>0)?p.value:null
    const peak=value!==null&&Number.isFinite(p.peak)&&p.peak>=value&&p.peak<=100?p.peak:value
    points.push({time:p.time,value,peak,samples:Number.isSafeInteger(p.samples)&&p.samples>0?p.samples:0})
  }
  return {...result,series:{from:query.from,to:query.to,stepSeconds:data.stepSeconds,points}}
}
module.exports={readGauge,diskEntity}
