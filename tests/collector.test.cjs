const test=require('node:test'),assert=require('node:assert/strict')
const {request,configuration,Collector}=require('../electron/collector.cjs')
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
test('unavailable installed collector still exposes version and recovery state',async()=>{
 const wb={open:async()=>({id:'s'}),close:()=>{},command:async(id,cmd)=>cmd.startsWith('if ')?{code:0,stdout:'installed'}:cmd.endsWith(' version')?{code:0,stdout:JSON.stringify({version:'0.1.0-alpha.1',protocol:1,schema:2})}:{code:1,stderr:'connection refused'}}
 const result=await new Collector(wb,'unused').snapshot('server',{from:1,to:2,entity:''})
 assert.equal(result.installed,true);assert.equal(result.unavailable,true);assert.equal(result.status.version,'0.1.0-alpha.1')
})
test('uninstall is explicit, scoped to managed program files, and retains history',async()=>{
 let command='';const wb={open:async()=>({id:'s'}),close:()=>{},command:async(id,cmd)=>{if(cmd==='id -u')return {code:0,stdout:'0'};command=cmd;return {code:0,stdout:''}}}
 const result=await new Collector(wb,'unused').manage('server','uninstall')
 assert.equal(result.retainedData,true);assert.match(command,/readlink -f/);assert.match(command,/serverloom-collector-v1/);assert.match(command,/rm -f --/);assert.doesNotMatch(command,/rm -rf|\/var\/lib\/serverloom-collector/)
})
