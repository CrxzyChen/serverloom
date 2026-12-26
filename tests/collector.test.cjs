const test=require('node:test'),assert=require('node:assert/strict')
const {request,configuration,Collector}=require('../electron/collector.cjs')
test('bundle rejects a stale collector or a CRLF installer even with matching packaged hashes', async () => {
 const {verifyCollector} = require('../scripts/verify-bundle.cjs')
 const {mkdtemp, mkdir, writeFile} = require('node:fs/promises')
 const {join} = require('node:path')
 const {createHash} = require('node:crypto')
 const root = await mkdtemp(join(require('node:os').tmpdir(), 'serverloom-bundle-'))
 const source = join(root, 'collector'), out = join(root, 'resources/collector')
 await mkdir(source)
 await mkdir(out, {recursive:true})
 const script = '#!/bin/sh\necho fixture\n'
 await writeFile(join(source,'core.go'), 'const Version = "1.0.0"\n')
 await writeFile(join(source,'install.sh'), script.replaceAll('\n','\r\n'))
 async function bundle(version, installer) {
  const files = {}
  for (const name of ['serverloom-collector-linux-amd64','serverloom-collector-linux-arm64','install.sh']) {
   const bytes = name === 'install.sh' ? installer : name
   await writeFile(join(out, name), bytes)
   files[name] = createHash('sha256').update(bytes).digest('hex')
  }
  await writeFile(join(out,'manifest.json'), JSON.stringify({protocol:1, schema:2, version, files}))
 }
 await bundle('1.0.0', script)
 await verifyCollector(root)
 await bundle('0.9.0', script)
 await assert.rejects(verifyCollector(root), /version is stale/)
 await bundle('1.0.0', script.replaceAll('\n','\r\n'))
 await assert.rejects(verifyCollector(root), /CRLF/)
 await bundle('1.0.0', '#!/bin/sh\n')
 await assert.rejects(verifyCollector(root), /installer is stale/)
})
test('missing socket is classified using actual systemd state, not guessed authentication',()=>{
 const {serviceDiagnosis}=require('../electron/collector.cjs'),raw='dial unix /run/serverloom-collector/query.sock: connect: no such file or directory'
 assert.equal(serviceDiagnosis('LoadState=loaded\nActiveState=inactive\nResult=success',raw).reason,'service_stopped')
 assert.equal(serviceDiagnosis('LoadState=loaded\nActiveState=failed\nResult=exit-code\nExecMainStatus=1',raw).reason,'service_failed')
 assert.equal(serviceDiagnosis('LoadState=not-found',raw).reason,'unit_missing')
 assert.equal(serviceDiagnosis('',raw).reason,'socket_missing')
})
test('start does not report success until collector health passes',async()=>{
 const wb={open:async()=>({id:'s'}),close:()=>{},command:async(id,cmd)=>{
  if(cmd==='id -u')return {code:0,stdout:'0'}
  if(cmd.includes('until '))return {code:1,stderr:'socket missing'}
  if(cmd.startsWith('systemctl show'))return {code:0,stdout:'LoadState=loaded\nActiveState=failed\nResult=exit-code\nExecMainStatus=1'}
  return {code:0,stdout:''}
 }}
 const result=await new Collector(wb,'unused').manage('server','start')
 assert.equal(result.completed,false);assert.equal(result.diagnostic.reason,'service_failed')
})
test('monitor queries and maintenance pin their SSH connection and verify it again before changes', async () => {
 const calls = [], closed = []
 const wb = {
  async open(id, kind, cols, rows, quiet, version) {
   assert.equal(id, 'server')
   assert.equal(version, 'version-a')
   return {id: 'session'}
  },
  close: id => closed.push(id),
  command: async (id, cmd) => {
   calls.push(cmd)
   return {code: 0, stdout: cmd === 'id -u' ? '1000' : 'absent'}
  },
  async verifyTarget(id) {
   assert.equal(id, 'session')
   throw new Error('服务器连接配置已变化')
  }
 }
 const collector = new Collector(wb, 'unused')
 await collector.snapshot('server', {from:1,to:2,entity:''}, 'version-a')
 await collector.query('server', {op:'status'}, 'version-a')
 for (const action of ['start', 'stop', 'disable', 'uninstall']) {
  await assert.rejects(collector.manage('server', action, 'version-a'), /连接配置已变化/)
 }
 assert.equal(closed.length, 6)
 assert.ok(calls.every(command => command === 'id -u' || command.startsWith('if ')))
})
test('collector requests are versioned, bounded and readonly',()=>{
 assert.deepEqual(request({op:'status',command:'ignored'}),{protocol:1,op:'status'})
 assert.throws(()=>request({op:'exec'}));assert.throws(()=>request({op:'history',from:2,to:1,metric:'x',entity:'eth0'}))
 assert.equal(request({op:'history',from:1,to:2,metric:'network.rx_bytes',entity:'eth0'}).maxPoints,300)
 assert.throws(()=>configuration({modules:['network','network']}));assert.throws(()=>configuration({intervalSeconds:0}));assert.throws(()=>configuration({budgetMiB:1}))
})
test('absent collector is distinct from unreachable installed service; SSH sessions always close',async()=>{
 let closed=0,installed=false,reply=JSON.stringify({protocol:1,ok:true,data:{lastSample:1}})
 const wb={open:async()=>({id:'session'}),close:()=>closed++,command:async(id,cmd)=>({code:0,stdout:cmd.startsWith('if ')?installed?'installed':'absent':reply,stderr:''})}
 const c=new Collector(wb,'unused')
 assert.deepEqual(await c.query('server',{op:'status'}),{installed:false});assert.equal(closed,1)
 installed=true;assert.equal((await c.query('server',{op:'status'})).data.lastSample,1)
 reply=JSON.stringify({protocol:9,ok:true});await assert.rejects(c.query('server',{op:'status'}),/不兼容/)
 wb.command=async()=>({code:1,stderr:'connection refused',stdout:''});await assert.rejects(c.query('server',{op:'status'}),/connection refused/);assert.equal(closed,4)
})
test('historical chart never bridges missing or reset data',async()=>{
 const {seriesPaths}=await import('../src/lib/monitor.mjs')
 const points=[{time:0,value:1,invalid:0},{time:5,value:2,invalid:0},{time:10,value:null,invalid:1},{time:15,value:3,invalid:0},{time:40,value:4,invalid:0}]
 assert.equal(seriesPaths(points,0,60,10,5).length,3)
})
test('trend lines follow the saved sample interval and display isolated readings as dots',async()=>{
 const {chartGeometry}=await import('../src/lib/monitor.mjs')
 for(const interval of [5,30,60,300]){
  const step = interval === 5 ? 5 : 15
  const points = Array.from({length:3600/interval},(_,i)=>({time:i*interval,value:1,invalid:0}))
  const data={from:0,to:3600,points,stepSeconds:step}
  const chart=chartGeometry(data,10,interval)
  assert.equal(chart.lines.length,1)
  assert.equal(chart.lines[0].split(' ').length,points.length)
  assert.deepEqual(chart.dots,[])
  const broken=chartGeometry({...data,points:[points[0],points[3],points[4],{...points[5],invalid:1,value:null},points[6]]},10,interval)
  assert.equal(broken.lines.length,1)
  assert.equal(broken.dots.length,2)
 }
 for(const [interval,step] of [[6,5],[16,15],[31,15]]){
  const points=Array.from({length:60},(_,i)=>({time:Math.floor(i*interval/step)*step,value:1,invalid:0}))
  const chart=chartGeometry({from:0,to:3600,points,stepSeconds:step},10,interval)
  assert.equal(chart.lines.length,1)
  assert.equal(chart.dots.length,0)
 }
})
test('Veil chart shading never crosses missing intervals and the cursor keeps actual sample times',async()=>{
 const {chartGeometry,trafficSamples}=await import('../src/lib/monitor.mjs')
 const rx={from:0,to:60,stepSeconds:10,points:[{time:0,value:0},{time:10,value:20},{time:20,value:null,invalid:1},{time:30,value:10},{time:40,value:12}]}
 const tx={points:[{time:10,value:0},{time:15,value:8},{time:30,value:10,invalid:1,coverageSeconds:0}]}
 const {areas}=chartGeometry(rx,30,10)
 assert.equal(areas.length,2)
 assert.match(areas[0],/^0,170 .* 100,170$/)
 assert.match(areas[1],/^300,170 .* 400,170$/)
 assert.deepEqual(trafficSamples(rx,tx),[{time:0,rx:0},{time:10,rx:20,tx:0},{time:15,tx:8},{time:20},{time:30,rx:10},{time:40,rx:12}])
})
test('totals distinguish zero from missing history and count only recorded traffic', async () => {
 const {recordedTotal,chartGeometry}=await import('../src/lib/monitor.mjs')
 const reset={time:0,total:0,value:null,invalid:1,coverageSeconds:0}
 assert.equal(recordedTotal(null),null)
 assert.equal(recordedTotal({points:[]}),null)
 assert.equal(recordedTotal({points:[reset]}),null)
 assert.equal(recordedTotal({points:[reset,{total:0,value:0,invalid:0}]}),0)
 const data={from:0,to:60,stepSeconds:10,points:[reset,{time:10,total:200,value:40,invalid:1,coverageSeconds:5},{time:20,total:100,value:10,invalid:0}]}
 assert.equal(recordedTotal(data),300)
 const chart=chartGeometry(data,50,5)
 assert.equal(chart.dots.length,2)
 assert.deepEqual(chart.lines,[])
})
test('unavailable installed collector still exposes version and recovery state',async()=>{
 const wb={open:async()=>({id:'s'}),close:()=>{},command:async(id,cmd)=>cmd.startsWith('if ')?{code:0,stdout:'installed'}:cmd.endsWith(' version')?{code:0,stdout:JSON.stringify({version:'0.1.0-alpha.1',protocol:1,schema:2})}:{code:1,stderr:'connection refused'}}
 const result=await new Collector(wb,'unused').snapshot('server',{from:1,to:2,entity:''})
 assert.equal(result.installed,true);assert.equal(result.unavailable,true);assert.equal(result.status.version,'0.1.0-alpha.1')
})
test('disable performs stop and disable with independent noninteractive privileges on old systemd', async () => {
 const calls = []
 const wb = { open:async()=>({id:'s'}), close:()=>{}, command:async (id,command)=>{
  calls.push(command)
  return {code:0,stdout:command === 'id -u' ? '1001' : ''}
 }}
 await new Collector(wb,'unused').manage('server','disable')
 assert.deepEqual(calls, ['id -u','sudo -n systemctl stop serverloom-collector && sudo -n systemctl disable serverloom-collector'])
})
test('uninstall is explicit, scoped to managed program files, and retains history',async()=>{
 let command='';const wb={open:async()=>({id:'s'}),close:()=>{},command:async(id,cmd)=>{if(cmd==='id -u')return {code:0,stdout:'0'};command=cmd;return {code:0,stdout:''}}}
 const result=await new Collector(wb,'unused').manage('server','uninstall')
 assert.doesNotMatch(command,/--now/)
 assert.match(command,/systemctl stop serverloom-collector; systemctl disable serverloom-collector/)
 assert.equal(result.retainedData,true);assert.match(command,/readlink -f/);assert.match(command,/serverloom-collector-v1/);assert.match(command,/rm -f --/);assert.doesNotMatch(command,/rm -rf|\/var\/lib\/serverloom-collector/)
})

test('gauge queries bind metric, mount identity and window, preserve zero and reject stale responses',async()=>{
 const {readGauge,diskEntity}=require('../electron/resource-history.cjs')
 const status={resources:{disks:[{mount:'/'},{mount:'/sensitive-名字'}]},capabilities:['resources.history.v1']}
 const range={from:1200,to:1800,maxPoints:300}
 const get=(resource,read,extra={})=>readGauge(status,{resource,...extra},range,read)
 const series=q=>({...q,stepSeconds:60,points:[{time:1200,value:0,peak:0,samples:1},{time:1320,value:103},{time:1380,value:50,peak:99}]})
 const disk=await get('disk',q=>{
  assert.equal(q.entity,diskEntity('/sensitive-名字'))
  assert.doesNotMatch(JSON.stringify(q),/sensitive/)
  assert.equal(q.metric,'filesystem.used_percent')
  return series(q)
 },{mount:'/sensitive-名字'})
 assert.deepEqual(disk.series.points.map(p=>p.value),[0,null,50])
 assert.equal(disk.series.points[2].peak,99)
 assert.equal(disk.mount,'/sensitive-名字')
 await assert.rejects(get('disk',series,{mount:'relative'}),/挂载点/)
 await assert.rejects(get('cpu',q=>({...series(q),metric:'system.memory_percent'})),/不一致/)
 await assert.rejects(get('memory',q=>({...series(q),from:1})),/不一致/)
 await assert.rejects(get('memory',q=>({...series(q),points:[{time:1810,value:50}]})),/时间戳/)
 assert.equal((await readGauge({},{resource:'cpu'},range,()=>assert.fail('old versions cannot serve gauges'))).supported,false)
})
test('legacy resource histories keep the 300 point limit without a catalog scan or delimiter reset', async () => {
 const from=1700000000, to=1700003600
 const calls=[]
 const wb={open:async()=>({id:'s'}),close:()=>{},command:async(id,cmd,input)=>{
  const ok=data=>({code:0,stdout:JSON.stringify({protocol:1,ok:true,data})})
  if(cmd.startsWith('if '))return {code:0,stdout:'installed'}
  const q=JSON.parse(input)
  calls.push(q.op)
  if(q.op==='status')return ok({version:'0.1.0-alpha.5',capabilities:['resources.history.v1']})
  assert.equal(q.op,'history')
  assert.equal(q.maxPoints,300)
  assert.equal(Buffer.byteLength(JSON.stringify(q)),128)
  assert.equal(Buffer.byteLength(input),129)
  assert.equal(input.trim(),JSON.stringify(q))
  return ok({...q,stepSeconds:15,points:[{time:from,value:25,peak:28,samples:3,invalid:0}]})
 }}
 const c=new Collector(wb,'unused')
 const snap=await c.snapshot('server',{from,to,resource:'memory',entity:'eth0'})
 assert.equal(snap.gauge.series.points[0].value,25)
 assert.deepEqual(snap.catalog,[])
 await c.query('server',{op:'history',metric:'system.memory_percent',entity:'host',from,to})
 // Use byte length even if the interface has multibyte characters.
 await c.query('server',{op:'history',metric:'network.rx_bytes',entity:'网卡卡',from,to})
 assert.deepEqual(calls,['status','history','history','history'])
})

test('an exact alert interface is never substituted with the first current NIC',async()=>{
 const wb={open:async()=>({id:'s'}),close:()=>{},command:async(id,cmd,input)=>{
   if(cmd.startsWith('if '))return {code:0,stdout:'installed'}
   const q=JSON.parse(input)
   assert.notEqual(q.op,'history')
   return {code:0,stdout:JSON.stringify({protocol:1,ok:true,data:q.op==='catalog'?[{name:'network.rx_bytes',entity:'other'}]:{}})}
 }}
 const r=await new Collector(wb,'unused').snapshot('server',{from:1,to:60,strictEntity:true,entity:'old'})
 assert.equal(r.entity,'old')
 assert.ok(r.noInterface)
 assert.equal(r.rx,null)
})
