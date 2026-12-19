const {test}=require('node:test')
const assert=require('node:assert/strict')
const { ServiceStatus, parseSource }=require('../electron/service-status.cjs')
const { compareServices, describe, serviceNote }=require('../electron/service-view.mjs')
const { forRenderer }=require('../electron/store.cjs')
const commands=require('../mobilecore/internal/serviceview/commands.json')
const at=Date.parse('2026-12-19T14:00:00Z')/1000
const header='NT6 '+at+'\n'
const id='1'.repeat(64)
const line=(i=1,health='unhealthy')=>i.toString(16).padStart(64,'0')+'|api-'+i+'|running|Up 5 minutes ('+health+')\n'
const unit='Id=worker@backup.service\nNRestarts=5\nActiveState=failed\nLoadState=loaded\nSubState=failed\nStateChangeTimestamp=Sat 2026-12-19 13:59:05 UTC\nResult=exit-code\n'
const read=(str,kind='docker',stamp=at)=>parseSource(kind,{code:0,stdout:header+str},stamp)
const sample=(text,stamp=at)=>({at:stamp,docker:read(text),systemd:read(unit,'systemd')})

test('a probe only accepts typed Docker fields, including real health and exit states',()=>{
  const r=read(line()+id+'|db|exited|Exited (137) 10 seconds ago\n')
  assert.equal(r.state,'ok')
  assert.equal(r.items[0].health,'unhealthy')
  assert.equal(r.items[0].age,'5分钟')
  assert.equal(read(id+'|job|running|Up 0 seconds').items[0].age,'0秒')
  assert.equal(r.items[1].exit,137)
  assert.deepEqual(describe('docker',r.items[1]),['bad','异常退出'])
  assert.equal(describe('docker',{...r.items[1],exit:0})[0],'muted')
  assert.equal(describe('docker',{state:'running',health:'starting'})[0],'warn')
  assert.equal(describe('docker',{state:'running'})[1],'运行中')
  assert.equal(read(id+'|test|running|Up 1 day private-raw').items[0].age,'1天')
  assert.doesNotMatch(JSON.stringify(read(id+'|test|running|Up 1 day private-raw')),/private-raw/)
  assert.equal(read(id+'|bad\u202e|exited|Exited (0)').state,'invalid')
  assert.equal(read(id+'|test|other|anything').state,'invalid')
  assert.equal(read('').state,'ok')
})

test('systemd properties retain precise time without treating one-shot success as a crash',()=>{
  const parsed=read(unit.replaceAll('\n','\r\n'),'systemd')
  const item=parsed.items[0]
  assert.equal(item.changedAt,at-55)
  assert.equal(item.restarts,5)
  assert.deepEqual(describe('systemd',item),['bad','运行失败'])
  assert.equal(describe('systemd',{...item,state:'active',sub:'exited',result:'success'})[1],'已执行')
  assert.equal(read(unit+'Environment=private\n','systemd').state,'invalid')
  assert.equal(read(unit+'Id=another.service\n','systemd').state,'invalid')
  assert.equal(read(unit.replace('2026-12-19','2027-12-19'),'systemd').items[0].changedAt,undefined)
  const photo=sample('')
  assert.equal(compareServices(photo,null,at).rows[0].near,true)
  photo.systemd=read(unit,'systemd',at+300)
  assert.equal(compareServices(photo,null,at).rows[0].near,false)
  assert.equal(compareServices(sample(''),null,at-660).rows[0].near,false)
})

test('absent, permission, unreachable and invalid sources never turn into healthy empty lists',()=>{
  for(const [code,stderr,expected] of [[127,'','absent'],[1,'permission denied secret','denied'],
    [1,'cannot connect to Docker','unavailable'],[2,'unknown flag','unsupported'],[1,'secret','failed'],
    [0,'secret','invalid'],[0,'a'.repeat(5000),'oversize']]){
    const source=parseSource('docker',{code,stderr,stdout:header},at)
    assert.equal(source.state,expected)
    assert.doesNotMatch(JSON.stringify(source),/secret/)
  }
  assert.equal(parseSource('systemd',{code:0,stdout:'banner\n'+header+unit},at).state,'invalid')
  assert.equal(parseSource('systemd',{code:0,stdout:'x'.repeat(262145)},at).state,'oversize')
  const list=read(Array.from({length:515},(_,i)=>line(i)).join(''))
  assert.equal(list.items.length,512)
  assert.equal(list.partial,true)
})

test('changes require two recent, complete results for each source and never compare display ages',()=>{
  const old=sample(line()+line(2)), now=sample(line(1,'healthy')+line(3),at+30)
  let {rows}=compareServices(now,old,at)
  assert.equal(rows[0].item.name,'worker@backup.service')
  const changed=rows.find(r=>r.item.name==='api-1')
  assert.equal(changed.change,'健康检查失败 → 运行正常')
  assert.match(serviceNote(changed,now.at),/Docker · api-1 · 运行正常/)
  assert.equal(rows.find(r=>r.item.name==='api-2').gone,true)
  assert.equal(rows.find(r=>r.item.name==='api-3').change,'新出现')
  for(const r of [sample(line()+line()),sample(line()+'bad'),sample(line(),at+301),sample(line(),at-60),
    {...now,docker:{state:'denied'}}]){
    assert.ok(compareServices(r,old).rows.every(row=>!row.gone && !row.change))
  }
  const replacement=sample(line(3).replace('api-3','api-1'))
  assert.equal(compareServices(replacement,sample(line())).rows.filter(r=>r.change).length,1)
  assert.equal(compareServices(replacement,sample(line())).rows.find(r=>r.kind==='docker').change,'同名容器已更换')
  assert.ok(compareServices(sample(line().replace('5 minutes','6 minutes')),sample(line())).rows.every(r=>!r.change))
})

function fixture(timeout) {
  const server={id:'host',name:'test',host:'fixture.invalid',user:'user',port:22,authType:'sshAgent',configStatus:'configured',authorizationId:'pin'}
  const input={...forRenderer(server),requestId:'probe-test',arbitrary:'never-execute'}
  const f={server,input,calls:[],run:async cmd=>cmd===commands.docker?{code:0,stdout:header+line()}:{code:126,stderr:'private'}}
  const collector={
    workbench:{command:async(s,cmd,stdin,limit)=>{
      assert.equal(s,'fixed'); assert.equal(stdin,'');assert.ok(limit<=14000)
      f.calls.push(cmd);return f.run(cmd)
    }},
    async connected(id,version,fn,options) {
      assert.equal(version,input.connectionVersion); assert.equal(id,input.id)
      assert.equal(options.execOnly,true)
      f.signal=options.signal
      return fn({id:'fixed'})
    }
  }
  f.monitor=new ServiceStatus({read:async()=>({servers:[server]})},collector,()=>!!f.blocked,timeout)
  return f
}
test('the desktop and mobile parsers share the same compatibility fixtures',()=>{
  for (const item of require('../mobilecore/internal/serviceview/testdata/compat.json')) {
    const result=parseSource(item.kind,item,1797688500)
    assert.equal(result.state,item.state)
    assert.equal(result.items?.length || 0,item.count || 0)
    assert.equal(Boolean(result.partial),Boolean(item.partial))
    if (item.changedAt!=null) assert.equal(result.items[0].changedAt || 0,item.changedAt)
    if (item.health) assert.equal(result.items[0].health,item.health)
    if (item.stderr) assert.equal(JSON.stringify(result).includes(item.stderr),false)
  }
})

test('an independent SSH session executes exactly the two local, fixed queries and preserves partial success',async()=>{
  const f=fixture()
  const out=await f.monitor.read(f.input)
  assert.deepEqual(f.calls,[commands.docker,commands.systemd])
  assert.match(commands.docker,/--host=unix:\/\/\/var\/run\/docker\.sock/)
  assert.match(commands.systemd,/--system\b.* show /)
  assert.doesNotMatch(f.calls.join(' '),/sudo|journalctl|never-execute|\.Command|\.Labels| inspect | restart | logs | start | stop /)
  assert.equal(out.docker.items[0].health,'unhealthy')
  assert.equal(out.systemd.state,'denied')
  assert.doesNotMatch(JSON.stringify(out),/private/)
  f.run=async()=>{throw Object.assign(new Error('private'),{code:'SSH_COMMAND_TIMEOUT'})}
  assert.equal((await f.monitor.read(f.input)).docker.state,'timeout')
})

test('stale identity, a changed and reverted target, cancellation and update holds discard results',async()=>{
  const f=fixture()
  await assert.rejects(f.monitor.read({...f.input,authorizationId:'old'}),/变化/)
  await assert.rejects(f.monitor.read({...f.input,connectionVersion:''}),/无效/)
  f.blocked=true
  await assert.rejects(f.monitor.read(f.input),/暂停/)
  assert.deepEqual(f.calls,[])
  f.blocked=false
  f.run=()=>new Promise(()=>{})
  const start=async()=>{await new Promise(resolve=>setImmediate(resolve))}
  const first=f.monitor.read(f.input)
  await start()
  f.monitor.changed([{...f.server,authorizationId:'changed'}])
  f.monitor.changed([f.server])
  await assert.rejects(first,/连接已变化/)
  assert.equal(f.signal.aborted,true)
  const second=f.monitor.read(f.input)
  await start()
  f.monitor.cancel('unknown')
  assert.equal(f.signal.aborted,false)
  f.monitor.cancel(f.input.requestId)
  await assert.rejects(second,/取消/)
  const t=fixture(25)
  t.run=f.run
  await assert.rejects(t.monitor.read(t.input),/超时/)
  assert.equal(t.signal.aborted,true)
  assert.equal(t.monitor.current,null)
})
