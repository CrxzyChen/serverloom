import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp, readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts',{recursive:true})
const data=await mkdtemp(resolve('artifacts/services-'))
const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
console.log('Isolated services UI',data)
try {
  const page=await app.firstWindow(), errors=[]
  page.setDefaultTimeout(9500)
  page.on('pageerror',e=>errors.push(e.message))
  const home=page.locator('.ops-home'), incident=page.locator('.incident[open]'), dialog=page.locator('.service-dialog[open]')
  const button=(name,root=dialog)=>root.getByRole('button',{name,exact:true})
  const mode=value=>app.evaluate((_,value)=>{global.fixture.mode=value},value)
  const refresh=async value=>{
    await mode(value)
    const before=await app.evaluate(()=>global.fixture.calls)
    await button('刷新状态').click()
    await page.waitForFunction(()=>document.querySelector('.service-dialog .service-list[aria-busy=false]'))
    assert.equal(await app.evaluate(()=>global.fixture.calls),before+2)
  }
  const capture=async(name,w,h,z=1)=>{
    await app.evaluate(({BrowserWindow},[w,h,z])=>{
      const win=BrowserWindow.getAllWindows()[0]
      win.setContentSize(w,h)
      win.webContents.setZoomFactor(z)
    },[w,h,z])
    await page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r()))))
    const overflow=await dialog.evaluate(root=>[root,...root.querySelectorAll('.toolbar,.service-row,.search,.providers,.service-list,header,footer')]
      .filter(el=>el.clientWidth && el.scrollWidth>el.clientWidth+2).map(el=>el.className))
    const clipped=await dialog.evaluate(root=>[...root.querySelectorAll('.notices,.context,header,footer')]
      .filter(el=>el.clientHeight+1<Math.min(el.scrollHeight,76)).map(el=>el.className || el.tagName))
    const frame=await app.evaluate(async({BrowserWindow})=>{
      const win=BrowserWindow.getAllWindows()[0]
      return (await win.webContents.capturePage()).resize({width:win.getContentSize()[0]}).toPNG().toString('base64')
    })
    await writeFile(resolve(data,name+'.png'),Buffer.from(frame,'base64'))
    assert.deepEqual(overflow,[],name)
    assert.deepEqual(clipped,[],name)
  }
  await app.evaluate(()=>{
    const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
    const {Collector}=require('./electron/collector.cjs')
    const {InspectionWatch}=require('./electron/inspection-watch.cjs')
    const defs=require('./mobilecore/internal/serviceview/commands.json')
    const f=global.fixture={mode:'normal',calls:0,at:Math.floor(Date.now()/1000)-90}
    const {ServiceWatch}=require('./electron/service-watch.cjs')
    const configure=ServiceWatch.prototype.change
    f.notices=[]
    f.monitorNow=f.at-3600
    ServiceWatch.prototype.change=function(value){
      this.automatic=false
      this.supported=true
      this.online=()=>true
      this.clock=()=>f.monitorNow
      this.notify=(events,batch)=>f.notices.push({events,batch})
      f.monitor=this
      return configure.call(this,value)
    }
    const original=InspectionWatch.prototype.snapshot
    InspectionWatch.prototype.snapshot=function(){
      this.automatic=false
      this.clock=()=>f.at
      this.online=()=>true
      f.watch=this
      return original.call(this)
    }
    Collector.prototype.lightStatus=async()=>({installed:true,status:{
      protocol:1,schema:2,version:'0.1.0-alpha.4',lastSample:f.at,config:{modules:['system'],intervalSeconds:30},
      modules:{system:{available:true,collectedAt:f.at}},resources:{sampledAt:f.at,cpuPercent:96}
    }})
    Collector.prototype.connected=async function(id,version,fn,{signal,execOnly}) {
      if(!['edge','cache'].includes(id) || !version || !signal || !execOnly)throw Error('unexpected connection')
      this.workbench.command=async (sid,cmd,stdin)=>{
        f.calls++
        if(sid!=='local' || stdin!=='' || !Object.values(defs).includes(cmd))throw Error('unexpected command')
        if(f.mode==='delay')return new Promise((_,reject)=>signal.addEventListener('abort',()=>{f.cancelled=true;reject(signal.reason)},{once:true}))
        let output='NT6 '+Math.floor(Date.now()/1000)+'\n'
        if(cmd===defs.docker) {
          if(f.mode==='denied')return {code:1,stderr:'permission denied private-reason'}
          if(f.mode==='empty')return {code:0,stdout:output}
          const hot=id==='cache' || f.mode!=='changed'
          const row=(n,name,state,text)=>(n*187907).toString(16).padStart(6,'0').repeat(11).slice(0,64)+'|'+name+'|'+state+'|'+text+'\n'
          output+=row(1,'edge-api','running','Up 3 minutes ('+(hot?'unhealthy':'healthy')+')')
          output+=row(hot?2:5,'jobs-worker',hot?'exited':'running',hot?'Exited (137) 2 minutes ago':'Up 30 seconds')
          output+=row(3,'postgres','running','Up 2 days (healthy)')
          if(hot)output+=row(4,'nightly-export','exited','Exited (0) 4 hours ago')
          if(f.mode==='partial')output+=row(6,'long-'+('x'.repeat(215)),'running','Up 2 days')+'invalid\n'
        } else {
          const stamp=sec=>new Date(sec*1000).toISOString().replace('T',' ').slice(0,19)
          const unit=(id,active,sub,result,min,restarts=0)=>'Id='+id+'.service\nLoadState=loaded\nActiveState='+active+'\nSubState='+sub+
            '\nResult='+result+'\nNRestarts='+restarts+'\nStateChangeTimestamp=Sat '+stamp(f.at-min*60)+' UTC\n\n'
          output+=unit('sync-worker','failed','failed','exit-code',2,3)
          output+=unit('nginx','active','running','success',45)
          output+=unit('snapshot-backup','inactive','dead','success',389)
          output+=unit('init-db','active','exited','success',511)
        }
        return {code:0,stdout:output}
      }
      return fn({id:'local'})
    }
  })
  await button('多服务器巡检',page).waitFor()
  await page.evaluate(async()=>{
    const api=window.servers
    await api.stop()
    await api.watchSnapshot()
    const target=await api.saveServer({id:'edge',name:'生产网关',host:'edge.invalid',user:'tester',authType:'sshAgent'})
    await api.saveWatch({name:'生产巡检',targets:[target],desktop:false,intervalMinutes:1,thresholds:{cpu:{high:90,clear:80}}})
  })
  await app.evaluate(async()=>{const f=global.fixture;await f.watch.tick();f.at+=60;await f.watch.tick()})
  await page.reload()
  await button('需关注 1 台',home).waitFor()
  assert.equal(await app.evaluate(()=>global.fixture.calls),0)
  await button('服务状态',home).click()
  await button('异常 3').waitFor()
  await capture('services',1320,865)
  for (const name of ['postgres','jobs-worker','edge-api','sync-worker.service']) {
    await button('关注 '+name).click()
    await button('取消关注 '+name).waitFor()
  }
  await button('关注 4').click()
  assert.equal(await dialog.locator('.service-row').count(),4)
  await button('取消关注 postgres').click()
  await button('保留').click()
  await button('全部 8').click()
  await capture('pinned',1320,865)
  await button('Docker 来源').click()
  await button('异常 2').click()
  assert.equal(await dialog.locator('.service-row').count(),2)
  await button('Docker 来源').click()
  await refresh('changed')
  await button('变化 3').click()
  await dialog.getByText('同名容器已更换').waitFor()
  await dialog.getByText('未再列出',{exact:true}).waitFor()
  await capture('changes',880,640,1.25)
  await refresh('denied')
  await dialog.getByText(/无权读取 Docker/).waitFor()
  await capture('permission-compact',880,640,1.5)
  await button('异常 1').click()
  await dialog.getByText('sync-worker.service').waitFor()
  assert.doesNotMatch(await dialog.innerText(),/private-reason/)
  assert.equal(await dialog.getByText('未再列出',{exact:true}).count(),0)
  await refresh('partial')
  await button('全部 9').click()
  assert.ok(await button('关注 nightly-export').isDisabled())
  await capture('partial',880,640,1.5)
  await refresh('empty')
  await button('变化 0').waitFor()
  await mode('delay')
  await button('刷新状态').click()
  await button('取消查询').click()
  await dialog.getByText(/本次查询已取消/).waitFor()
  await refresh('normal')
  await button('变化 0').waitFor()
  await dialog.getByLabel('搜索服务或容器').fill('异常退出')
  assert.equal(await dialog.locator('.service-row').count(),1)
  await dialog.getByText('jobs-worker',{exact:true}).waitFor()
  // Chromium consumes the first Escape to clear a non-empty search field.
  await page.keyboard.press('Escape')
  assert.equal(await dialog.getByLabel('搜索服务或容器').inputValue(),'')
  await page.keyboard.press('Escape')
  await dialog.waitFor({state:'hidden'})
  assert.equal(await app.evaluate(()=>global.fixture.cancelled),true)
  await mode('normal')
  await home.locator('.case').first().click()
  const field=incident.getByLabel('处理备注')
  await field.fill('保留现有说明')
  await button('服务状态',incident).click()
  await button('异常 3').waitFor()
  await dialog.getByText('告警前后 10 分钟内').waitFor()
  await capture('incident-services',1360,920)
  await capture('incident-compact',880,640,1.5)
  await refresh('partial')
  await capture('incident-warning',880,640,1.5)
  await refresh('normal')
  await capture('incident-restored',1360,920)
  await dialog.getByLabel('搜索服务或容器').fill('WORKER')
  assert.equal(await dialog.locator('.service-row').count(),2)
  await button('填入备注 sync-worker.service').click()
  await dialog.waitFor({state:'hidden'})
  const note=await field.inputValue()
  assert.match(note,/^保留现有说明 · .*systemd · sync-worker\.service · 运行失败/)
  const snapshot=()=>page.evaluate(()=>window.servers.watchSnapshot())
  assert.equal((await snapshot()).actions?.length ?? 0,0)
  await button('保存记录',incident).click()
  await incident.getByText(note).waitFor()
  assert.doesNotMatch(await readFile(resolve(data,'servers.json'),'utf8'),/sync-worker|private-reason|edge-api/)
  assert.equal((await snapshot()).stats.open,1)
  await page.keyboard.press('Escape')
  await incident.waitFor({state:'hidden'})
  await page.evaluate(()=>window.servers.saveServer({id:'cache',name:'缓存节点',group:'测试集群',host:'cache.invalid',user:'tester',authType:'sshAgent'}))
  await page.reload()
  await home.locator('.host-row').filter({hasText:'缓存节点'}).getByRole('button',{name:'服务状态'}).click()
  await button('关注 0').waitFor()
  await button('关注 edge-api').click()
  await button('取消关注 edge-api').waitFor()
  await button('关闭服务状态').click()
  await page.reload()
  await button('关注服务',home).click()
  const board=home.locator('.service-board')
  const tab=name=>button(name,board)
  const view=async(name,width,height,zoom)=>{
    await app.evaluate(({BrowserWindow},[width,height,zoom])=>{
      const win=BrowserWindow.getAllWindows()[0]
      win.setContentSize(width,height)
      win.webContents.setZoomFactor(zoom)
    },[width,height,zoom])
    await page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))))
    await board.waitFor({state:'visible'})
    assert.deepEqual(await board.evaluate(b=>[b,...b.querySelectorAll('article,.line,.scope,.filters,header,.history,.service-monitor,.monitor-line,.consent,.health-strip,.watch-timeline,.watch-batch,.selection,.stages')]
      .filter(e=>e.scrollWidth>e.clientWidth+2).map(e=>e.className)),[])
    const screenshot=await app.evaluate(async({BrowserWindow})=>{
      const win=BrowserWindow.getAllWindows()[0]
      return (await win.webContents.capturePage()).resize({width:win.getContentSize()[0]}).toPNG().toString('base64')
    })
    await writeFile(resolve(data,name+'.png'),Buffer.from(screenshot,'base64'))
  }
  await tab('待核对 5').waitFor()
  assert.equal(await page.evaluate(async()=>Object.hasOwn(await window.servers.load(),'serviceFollows')),false)
  const start=await app.evaluate(()=>global.fixture.calls)
  await board.getByLabel('服务分组').selectOption({label:'未分组'})
  await tab('全部 4').waitFor()
  await tab('刷新关注 · 1 台').click()
  await tab('异常 3').waitFor()
  assert.equal(await app.evaluate(()=>global.fixture.calls),start+2)
  await board.getByLabel('服务分组').selectOption({label:'全部分组'})
  await mode('changed')
  await tab('刷新关注 · 2 台').click()
  await board.getByText('已查询 2 台').waitFor()
  await tab('异常 2').waitFor()
  assert.equal(await app.evaluate(()=>global.fixture.calls),start+6)
  assert.equal(await board.locator('article').first().getAttribute('data-bucket'),'bad')
  await tab('待核对 1').click()
  await tab('刷新关注 · 1 台').waitFor()
  await tab('全部 5').click()
  await board.getByText('同名容器已更换',{exact:true}).waitFor()
  await tab('变化记录 edge-api 生产网关').click()
  await board.getByText(/观察到恢复/).first().waitFor()
  await view('following',1320,865,1)
  await board.getByRole('button',{name:/同期告警/}).first().click()
  await incident.waitFor()
  await page.keyboard.press('Escape')
  await incident.waitFor({state:'hidden'})
  await board.getByLabel('搜索关注服务').fill('edge-api')
  await tab('全部 2').waitFor()
  await view('following-compact',880,640,1.5)
  // A real IPC change arms the encrypted row. Drive the main process clock
  // without modifying system time or submitting a real desktop notification.
  await tab('开启监控').click()
  await tab('监控并通知').waitFor()
  await view('monitor-prompt',880,640,1.5)
  await tab('取消').click()
  assert.equal(await page.evaluate(async()=>(await window.servers.load()).serviceWatch.count),0)
  await tab('开启监控').click()
  await tab('监控并通知').click()
  await tab('监控中 1').waitFor()
  const step=async(mode,seconds=900)=>app.evaluate(async(_,{mode,seconds})=>{
    const f=global.fixture
    f.mode=mode
    f.monitorNow+=seconds
    await f.monitor.tick()
    return {calls:f.calls,notices:f.notices.map(n=>n.events)}
  },{mode,seconds})
  const base=await app.evaluate(()=>global.fixture.calls)
  assert.deepEqual(await step('normal',0),{calls:base+1,notices:[]})
  assert.deepEqual((await step('normal')).notices,[['alert']])
  await tab('未恢复 1').waitFor()
  const follows=()=>page.evaluate(async()=> (await window.servers.followedServices()).rows)
  const alertAt=(await follows()).find(r=>r.watch?.since).watch.since
  for(const label of ['已知晓','处理中','等待复查']){
    await tab(label).click()
    await board.getByText('标为'+label+' · ',{exact:false}).waitFor()
    assert.equal((await follows()).find(r=>r.watch?.since).watch.since,alertAt)
  }
  await view('monitor-handling',1330,955,1)
  assert.deepEqual((await step('normal')).notices,[['alert']])
  assert.deepEqual((await step('changed')).notices,[['alert']])
  assert.deepEqual((await step('changed')).notices,[['alert'],['recovery']])
  await board.getByText('服务恢复 · 运行正常').waitFor()
  await tab('监控中 1').click()
  await board.getByLabel('搜索关注服务').fill('')
  await tab('监控中 1').click()
  await view('monitor',1320,885,1)
  await tab('维护静默').click()
  const preview=board.locator('dialog.watch-batch[open]')
  await preview.getByLabel('静默范围').selectOption('host')
  await preview.getByLabel('静默时长').selectOption('120')
  await view('monitor-maintenance',880,640,1.5)
  await tab('确认维护静默 · 1 项').click()
  await tab('管理静默').waitFor()
  const quiet=(await follows()).find(r=>r.watch?.enabled).watch
  assert.equal(quiet.quietUntil-quiet.quietFrom,7200)
  assert.equal(quiet.events[1].stage,'review')
  await tab('管理静默').click()
  await tab('确认结束静默 · 1 项').click()
  await tab('维护静默').waitFor()
  await tab('监控历史').click()
  await tab('7 天').click()
  assert.equal(await board.locator('.bars button').count(),28)
  await board.locator('.bars button').last().click()
  await board.locator('.detail').getByText(/确认恢复/).waitFor()
  await tab('24 小时').click()
  assert.equal(await board.locator('.bars button').count(),24)
  await view('monitor-summary',1290,840,1)
  await board.locator('.watch-timeline').evaluate(el=>el.scrollIntoView({block:'center'}))
  await view('monitor-history',1290,840,1)
  await tab('监控历史').click()
  await tab('仅记录').click()
  await tab('开启通知').waitFor()
  await tab('暂停监控').click()
  await tab('继续监控').waitFor()
  assert.equal((await step('normal')).calls,base+5)
  await view('monitor-paused',880,640,1.5)
  await app.evaluate(({BrowserWindow})=>BrowserWindow.getAllWindows()[0].webContents.send(
    'runtime:event',{method:'services/open',params:{notification:{batch:global.fixture.notices[0].batch}}}))
  await tab('本次通知 1').waitFor()
  await board.locator('.notice.match').filter({hasText:'服务异常'}).waitFor()
  await view('monitor-notice',880,640,1.5)
  assert.equal(await board.locator('.notice.match').evaluate(el=>{
    const rect=el.getBoundingClientRect()
    return rect.top>40 && rect.bottom<window.innerHeight-24
  }),true,'matched notification visible in compact view')
  await tab('全部 5').click()
  await board.getByLabel('搜索关注服务').fill('edge-api')
  await tab('全部 2').waitFor()
  await tab('批量管理').click()
  await preview.getByLabel('预览主机').selectOption({index:1})
  assert.equal(await preview.getByRole('checkbox').count(),1)
  await preview.getByLabel('预览主机').selectOption({index:0})
  await tab('取消全选').click()
  assert.equal(await tab('确认启用并通知 · 0 项').isDisabled(),true)
  await tab('全选').click()
  await view('monitor-batch',1230,810,1)
  await tab('取消').click()
  assert.equal((await follows()).filter(r=>r.watch?.enabled).length,0)
  await tab('批量管理').click()
  await tab('确认启用并通知 · 2 项').click()
  await tab('监控中 2').waitFor()
  await step('denied',0)
  await step('denied',1811)
  const late=await step('denied',900)
  assert.deepEqual(late.notices,[['alert'],['recovery'],['gap'],['gap']])
  const clock=await app.evaluate(()=>global.fixture.monitorNow)
  // Only the isolated renderer follows the deterministic main process clock.
  await page.evaluate(t=>{ window.realNow=Date.now;Date.now=()=>t*1000 },clock)
  await tab('筛选检查中断 2 项').click()
  assert.equal(await board.locator('article').count(),2)
  await view('monitor-interrupted',1320,920,1)
  await tab('返回运维总览').click()
  await button('筛选检查中断 2 项',home).waitFor()
  await button('筛选检查中断 2 项',home).click()
  await tab('筛选检查中断 2 项').waitFor()
  assert.equal(await tab('筛选检查中断 2 项').getAttribute('aria-pressed'),'true')
  await app.evaluate(({BrowserWindow})=>BrowserWindow.getAllWindows()[0].webContents.send(
    'runtime:event',{method:'services/open',params:{notification:{batch:global.fixture.notices[2].batch}}}))
  await tab('本次通知 1').waitFor()
  await board.locator('.notice.match').filter({hasText:'检查中断'}).waitFor()
  await tab('监控中 2').click()
  for(const [value,label] of [['mute','仅记录'],['notify','开启通知'],['pause','暂停监控']]) {
    await tab('批量管理').click()
    await preview.getByLabel('监控操作').selectOption(value)
    await tab('确认'+label+' · 2 项').click()
    await preview.waitFor({state:'hidden'})
    const updated=(await follows()).filter(r=>r.watch)
    assert.equal(updated.length,2)
    assert.ok(updated.every(r=>value==='pause'?!r.watch.enabled:r.watch.notify===(value==='notify')))
  }
  await page.evaluate(()=>{Date.now=window.realNow})
  await tab('全部 5').click()
  await board.getByLabel('搜索关注服务').fill('edge-api')
  const expanded=tab('变化记录 edge-api 生产网关')
  if(await expanded.getAttribute('aria-expanded')==='false')await expanded.click()
  await tab('全部 2').waitFor()
  await mode('delay')
  await app.evaluate(()=>{global.fixture.cancelled=false})
  await tab('刷新关注 · 2 台').click()
  await tab('停止刷新').click()
  await board.getByText(/已停止刷新/).waitFor()
  assert.equal(await app.evaluate(()=>global.fixture.cancelled),true)
  await tab('变化记录 edge-api 缓存节点').click()
  await tab('取消关注').click()
  await tab('确认取消关注').click()
  await tab('全部 1').waitFor()
  await tab('返回运维总览').click()
  await mode('normal')
  assert.doesNotMatch(await readFile(resolve(data,'servers.json'),'utf8'),/jobs-worker|private-reason|edge-api|postgres/)
  await home.locator('.server').first().click()
  await button('服务状态',page.locator('.workspace-home')).click()
  await button('异常 3').waitFor()
  // Simulate an inactive window for longer than one refresh interval. A stale
  // caption proves the renderer timer did run while the SSH count stayed put.
  const calls=await app.evaluate(()=>global.fixture.calls)
  const auto=dialog.getByRole('checkbox',{name:'每 30 秒刷新'})
  assert.equal(await auto.isChecked(),false)
  await mode('delay')
  await app.evaluate(()=>{global.fixture.cancelled=false})
  await page.evaluate(()=>{document.hasFocus=()=>false})
  await auto.check()
  await page.evaluate(()=>{const now=Date.now;Date.now=()=>now()+100_000})
  await dialog.getByText(/上次结果 · 已过期/).waitFor()
  assert.equal(await app.evaluate(()=>global.fixture.calls),calls)
  await page.evaluate(()=>{document.hasFocus=()=>true})
  await button('取消查询').waitFor()
  await page.waitForTimeout(1100)
  assert.equal(await app.evaluate(()=>global.fixture.calls),calls+2)
  await page.evaluate(()=>{
    Object.defineProperty(document,'hidden',{value:true,configurable:true})
    document.dispatchEvent(new Event('visibilitychange'))
  })
  await dialog.getByText(/本次查询已取消/).waitFor()
  assert.equal(await auto.isChecked(),false)
  assert.equal(await app.evaluate(()=>global.fixture.cancelled),true)
  await button('关闭服务状态').click()
  assert.deepEqual(errors,[])
  console.log('PASS services, probes, health, gaps, handling, maintenance, history, batch changes, notification navigation, encrypted state and draft')
} finally {await app.close()}
