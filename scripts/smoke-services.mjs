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
      if(id!=='edge' || !version || !signal || !execOnly)throw Error('unexpected connection')
      this.workbench.command=async (sid,cmd,stdin)=>{
        f.calls++
        if(sid!=='local' || stdin!=='' || !Object.values(defs).includes(cmd))throw Error('unexpected command')
        if(f.mode==='delay')return new Promise((_,reject)=>signal.addEventListener('abort',()=>{f.cancelled=true;reject(signal.reason)},{once:true}))
        let output='NT6 '+Math.floor(Date.now()/1000)+'\n'
        if(cmd===defs.docker) {
          if(f.mode==='denied')return {code:1,stderr:'permission denied private-reason'}
          if(f.mode==='empty')return {code:0,stdout:output}
          const hot=f.mode!=='changed'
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
  console.log('PASS service sources, foreground refresh, cancellation, partial lists, name replacement, retained draft and explicit encrypted note')
} finally {await app.close()}
