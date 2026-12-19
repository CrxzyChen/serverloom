import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp, readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts',{recursive:true})
const data=await mkdtemp(resolve('artifacts/operations-'))
const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
console.log('Isolated operations UI',data)
try {
  const page=await app.firstWindow(), errors=[]
  page.setDefaultTimeout(10000)
  page.on('pageerror',e=>errors.push(e.message))
  const home=page.locator('.ops-home'), dialog=page.locator('.incident[open]')
  const button=(name,root=page)=>root.getByRole('button',{name,exact:true})
  const snapshot=()=>page.evaluate(()=>window.servers.watchSnapshot())
  const calls=()=>app.evaluate(()=>global.opsFixture.calls)
  const resize=async(w,h,z=1)=>{
    await app.evaluate(({BrowserWindow},[w,h,z])=>{
      const main=BrowserWindow.getAllWindows()[0]
      main.setContentSize(w,h)
      main.webContents.setZoomFactor(z)
    },[w,h,z])
    await page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r()))))
  }
  const capture=async name=>{
    await page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r()))))
    const problems=await page.evaluate(()=>{
      const problems=[]
      for(const el of document.querySelectorAll('.ops-home,.ops-home .host-row,.ops-home .content,.ops-home .tools,.ops-home .counts,.ops-home .commands,.ops-home .case,.ops-home .row-actions,.incident[open],.case-work,.case-form,.case-review,.timeline,.timeline li,.ops-home select,.case-work select')) {
        if(!el.getClientRects().length)continue
        if(el.scrollWidth>el.clientWidth+2)problems.push('width '+el.className+' '+el.scrollWidth+'/'+el.clientWidth)
        if(getComputedStyle(el).backgroundColor==='rgb(255, 255, 255)')problems.push('background '+el.className)
      }
      return problems
    })
    const png=await app.evaluate(async({BrowserWindow})=>{
      const main=BrowserWindow.getAllWindows()[0]
      for(let i=0;i<4;i++){
        try{
          const frame=await main.webContents.capturePage()
          if(!frame.isEmpty())return frame.resize({width:main.getContentSize()[0]}).toPNG().toString('base64')
        } catch(e){if(i===3)throw e}
        await new Promise(resolve=>setTimeout(resolve,80))
      }
    })
    await writeFile(resolve(data,name+'.png'),Buffer.from(png,'base64'))
    assert.deepEqual(problems,[],name+' '+problems.join(','))
  }
  await app.evaluate(({BrowserWindow})=>{
    const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
    const { Collector }=require('./electron/collector.cjs')
    const { InspectionWatch }=require('./electron/inspection-watch.cjs')
    const ops=global.opsFixture={calls:[], at:Math.floor(Date.now()/1000)-80, mode:'high'}
    const original=InspectionWatch.prototype.snapshot
    InspectionWatch.prototype.snapshot=function(){
      this.automatic=false
      this.clock=()=>ops.at
      this.online=()=>true
      ops.watch=this
      return original.call(this)
    }
    Collector.prototype.lightStatus=async(id,version,signal)=>{
      signal.throwIfAborted()
      ops.calls.push(id)
      if(ops.mode==='slow')return await new Promise((_,reject)=>signal.addEventListener('abort',()=>reject(signal.reason),{once:true}))
      const hot=ops.mode==='high'
      const at=ops.watch.running || id==='db' && ops.mode==='repeat' ? ops.at : Math.floor(Date.now()/1000)
      if(id==='backup' && hot)throw new Error('timeout')
      const sample=id==='old'?at-900:at
      return {installed:true,status:{protocol:1,schema:2,version:'0.1.0-alpha.4',lastSample:sample,
        config:{modules:['system','network'],intervalSeconds:30},
        modules:{system:{available:true,collectedAt:sample},network:{available:true,collectedAt:sample}},
        resources:{sampledAt:sample,cpuPercent:id==='db' && hot?94.3:26.8,
          memoryPercent:42.5,disks:[{mount:'/data',usedPercent:id==='db'&&hot?92.7:67.9}],
          network:[{name:'eth0',rxBytesPerSecond:28000,txBytesPerSecond:16000}]}}}
    }
    BrowserWindow.getAllWindows()[0].setContentSize(1360,880)
  })
  const tick=async(step=0,mode='high')=>app.evaluate(async(_,[step,mode])=>{
    const f=global.opsFixture
    f.at+=step
    f.mode=mode
    await f.watch.tick()
  },[step,mode])
  const mode=value=>app.evaluate((_,value)=>{global.opsFixture.mode=value},value)
  await button('多服务器巡检').waitFor()
  const group=await page.evaluate(async()=>{
    const api=window.servers
    await api.stop()
    await api.watchSnapshot()
    const group=await api.saveGroup({name:'生产环境'})
    const users=[]
    for(const [id,name,part] of [['gateway','边缘网关',true],['db','核心数据库',true],['backup','备份节点'],['old','开发环境'],['other','测试主机']]){
      users.push(await api.saveServer({id,name,host:id+'.invalid',user:'tester',authType:'sshAgent',groupId:part?group.id:''}))
    }
    await api.saveWatch({name:'生产巡检',targets:users.slice(0,3),desktop:false,intervalMinutes:1,thresholds:{cpu:{high:90,clear:80},disk:{high:90,clear:85}}})
    return group.id
  })
  await tick()
  await tick(60)
  assert.equal((await snapshot()).stats.open,2)
  await page.reload()
  await button('需关注 1 台',home).waitFor()
  assert.equal(await home.locator('.host-row').count(),5)
  assert.equal(await home.locator('.host-row').first().locator('.case').count(),2)
  assert.equal((await calls()).length,6)
  await button('采集正常 1 台',home).waitFor()
  await capture('overview')
  await button('收藏 核心数据库',home).click()
  await button('仅看收藏',home).click()
  assert.equal(await home.locator('.host-row').count(),1)
  await home.getByLabel('筛选首页主机').fill('找不到的节点')
  await button('显示全部主机',home).click()
  await home.getByLabel('总览分组').selectOption(group)
  assert.equal(await home.locator('.host-row').count(),2)
  await button('需关注 1 台',home).click()
  assert.equal(await home.locator('.host-row').count(),1)
  await button('打开 Copilot').click()
  await capture('wide')
  await button('打开 Copilot').click()
  await resize(990,760)
  await capture('narrow')
  await resize(960,720,1.25)
  await button('运维首页').click()
  await capture('compact')
  await resize(1360,880)
  const cpu=home.locator('.case').filter({hasText:'CPU'})
  await cpu.click()
  await dialog.getByLabel('处理状态').selectOption('working')
  const note='已调整批处理时段，等待下次采样'
  await dialog.getByLabel('处理备注').fill(note)
  await page.keyboard.press('Escape')
  await button('继续编辑').click()
  assert.equal(await dialog.getByLabel('处理备注').inputValue(),note)
  await button('保存记录',dialog).click()
  await dialog.getByText(note).waitFor()
  assert.equal(JSON.stringify(await snapshot()).includes(note),false)
  assert.equal((await readFile(resolve(data,'servers.json'),'utf8')).includes(note),false)
  await button('确认告警',dialog).click()
  await dialog.getByText('已确认告警',{exact:true}).waitFor()
  await mode('slow')
  await button('只读复查',dialog).click()
  await button('取消复查',dialog).click()
  await button('只读复查',dialog).waitFor()
  assert.equal((await snapshot()).actions.length,1)
  await mode('repeat')
  await button('只读复查',dialog).click()
  await dialog.locator('.last-probe').filter({hasText:'没有更新的采样'}).waitFor()
  await mode('clear')
  await page.waitForFunction(at=>Math.floor(Date.now()/1000)>at,(await snapshot()).actions.at(-1).seen)
  await button('只读复查',dialog).click()
  await dialog.locator('.last-probe').filter({hasText:'本次达到恢复条件'}).waitFor()
  await dialog.getByLabel('处理状态').selectOption('review')
  await button('保存记录',dialog).click()
  await dialog.locator('.case-title').getByText('待复查').waitFor()
  assert.equal((await snapshot()).plans[0].targets[1].rules.cpu.count,0)
  assert.equal((await snapshot()).stats.open,2)
  await resize(1360,1040)
  await dialog.evaluate(el=>{el.scrollTop=0})
  await capture('timeline')
  await resize(960,720,1.5)
  await capture('timeline-150')
  await resize(1360,880)
  await button('关闭复盘',dialog).click()
  await page.reload()
  await button('仅看收藏',home).click()
  await cpu.filter({hasText:'待复查'}).click()
  await dialog.getByText(note).waitFor()
  await button('关闭复盘',dialog).click()
  await button('仅看收藏',home).click()
  await mode('slow')
  await button('刷新全部 · 5',home).click()
  await button('取消刷新',home).waitFor()
  await home.getByLabel('总览分组').selectOption(group)
  await home.getByText(/筛选范围已变化/).waitFor()
  await mode('clear')
  await button('刷新范围 · 2',home).click()
  await home.getByText(/已检查 2 台/).waitFor()
  assert.deepEqual((await calls()).slice(-2).sort(),['db','gateway'])
  await home.getByLabel('总览分组').selectOption('*')
  await button('刷新全部 · 5',home).click()
  await home.getByText(/已检查 5 台/).waitFor()
  await home.getByText('采样已过期',{exact:true}).waitFor()
  await capture('refreshed')
  const advance=async()=>app.evaluate(async()=>{
    const f=global.opsFixture
    f.at+=60
    await f.watch.tick(f.watch.state.plans[0])
  })
  await advance()
  await cpu.filter({hasText:'恢复确认 1/2'}).waitFor()
  assert.equal((await snapshot()).stats.open,2)
  await advance()
  await button('需关注 0 台',home).waitFor()
  assert.equal((await snapshot()).stats.open,0)
  await home.locator('.recent>button').filter({hasText:'已恢复'}).filter({hasText:'CPU'}).click()
  await dialog.getByText(note).waitFor()
  await dialog.getByText('巡检已确认恢复').waitFor()
  assert.equal(await dialog.getByLabel('处理状态').count(),0)
  await button('关闭复盘',dialog).click()
  const before=await calls()
  await page.reload()
  const last=home.locator('.host-row').filter({hasText:'测试主机'})
  await last.getByText('上次检查 · 待刷新').waitFor()
  await last.getByText('旧读数').waitFor()
  assert.equal(await button('AI 预览',last).count(),0)
  const cache=await page.evaluate(()=>localStorage.getItem('nodetern.fleet.lastInspections'))
  assert.doesNotMatch(cache,/\/data|tester|\.invalid|requestId|reason|private/)
  assert.deepEqual(await calls(),before)
  assert.deepEqual(errors,[])
  console.log('Fleet, filtering, safe notes, timeline, cancellation, sample freshness and independent recovery passed.')
} finally { await app.close() }
