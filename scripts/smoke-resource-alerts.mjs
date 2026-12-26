import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts', { recursive: true })
const data = await mkdtemp(resolve('artifacts/resource-ui-'))
const app = await electron.launch({ args: ['.'], env: { ...process.env, SERVERS_TEST_DATA: data, SERVERS_DEV: '0' } })
try {
  const page = await app.firstWindow(), errors = []
  page.setDefaultTimeout(10000)
  page.on('pageerror', e => errors.push(e.message))
  const button = (name, root = page) => root.getByRole('button', { name, exact: true })
  const snap = () => page.evaluate(() => window.servers.watchSnapshot())
  const pane = page.locator('.watch-pane')
  const wallClock = process.env.SERVERS_WATCH_WALL_CLOCK === '1'
  await app.evaluate(({ BrowserWindow, Notification }, wallClock) => {
    BrowserWindow.getAllWindows()[0].setSize(1520, 950)
    const require = process.getBuiltinModule('module').createRequire(process.cwd() + '/package.json')
    const { Collector } = require('./electron/collector.cjs')
    const { InspectionWatch } = require('./electron/inspection-watch.cjs')
    const f = global.resourcesFixture = { at: Math.floor(Date.now()/1000), notices: [], mode:'high', details: [] }
    const snapshot = InspectionWatch.prototype.snapshot
    InspectionWatch.prototype.snapshot = function () {
      f.watch = this
      if (!wallClock) this.clock = () => f.at
      this.online = () => true
      this.supported = true
      return snapshot.call(this)
    }
    Object.defineProperty(Notification.prototype,'show',{ configurable: true, value() {
      f.notices.push(this.body)
      f.click = () => this.emit('click')
    } })
    const status = (id, at) => {
      const health = { protocol:1, schema:2, version:'0.1.0-alpha.4', lastSample:at,
        modules:{ network:{ available:true, collectedAt:at }, system:{ available:true, collectedAt:at } },
        config:{ intervalSeconds:30, modules:['network','system'], budgetMiB:1024 } }
      if (id === 's5') return { ...health, version:'0.1.0-alpha.3' }
      const hot = f.mode === 'high'
      return { ...health, resources:{ sampledAt:at, cpuPercent:hot && id==='s1' ? 85.5 : 30,
        memoryPercent:hot && id==='s2' ? 95.2 : 52.3,
        disks:[{mount:'/',usedPercent:36},{mount:'/data',usedPercent:hot && id==='s2' ? 94.1 : 67}],
        network:[{name:'eth0',rxBytesPerSecond:hot && id==='s3' ? 15000000 : 22000,txBytesPerSecond:14000},
          {name:'uplink1',rxBytesPerSecond:100,txBytesPerSecond:hot && id==='s3' ? 9500000 : 1200}]
      } }
    }
    Collector.prototype.lightStatus = async (id, version, signal) => {
      signal.throwIfAborted()
      const now = Math.floor(Date.now()/1000)
      if (wallClock && now - f.at >= 30) f.at = now
      return { installed:true, status:status(id, f.watch.running ? f.at : now) }
    }
    Collector.prototype.snapshot = async (id, query) => {
      f.details.push(id)
      f.query={...query,id}
      if(query.resource){
        const supported=id!=='s5'
        const mount=query.resource==='disk'?(query.mount||'/'):''
        const stepSeconds=Math.max(1,Math.floor((query.to-query.from)/60))
        const points=Array.from({length:60},(_,i)=>({time:query.from+i*stepSeconds,value:54+24*Math.sin(i/9)+i/4,peak:89,samples:5}))
        const gauge={key:query.resource,mount,mounts:['/','/data'],supported,series:supported?{...query,stepSeconds,points}:null}
        return {installed:true,status:status(id,Math.floor(Date.now()/1000)),catalog:[],entity:query.entity,gauge}
      }
      const series = { ...query, entity:'eth0', points:[], stepSeconds:30 }
      return { installed:true, status:status(id,Math.floor(Date.now()/1000)), catalog:[{name:'network.rx_bytes',entity:'eth0'}],
        entity:'eth0', rx:series, tx:series }
    }
  }, wallClock)
  // Drive the main-process scheduler, including while the renderer is hidden.
  const nextPoll = mode => app.evaluate(async (_, { mode, wallClock }) => {
    const f = global.resourcesFixture
    const due = f.watch.state.plans[0].nextAt
    f.mode = mode
    if (!wallClock) {
      f.at = due
      f.watch.arm()
    }
    const deadline = Date.now() + (wallClock ? 75000 : 5000)
    while (Date.now() < deadline) {
      if (f.watch.state.plans[0].lastAt >= due && !f.watch.running) return f.watch.snapshot()
      await new Promise(resolve => setTimeout(resolve, wallClock ? 250 : 20))
    }
    throw new Error('Scheduled resource check did not complete')
  }, { mode, wallClock })
  const hide = () => page.evaluate(() => window.servers.windowControl('close'))
  const showNotice = async () => {
    assert.equal(await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].isVisible()), false)
    await app.evaluate(() => global.resourcesFixture.click())
    await button('全部标为已读',pane).waitFor()
  }
  const capture = async name => {
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    const problems = await page.evaluate(() => {
      const issues=[]
      for (const el of document.querySelectorAll('.gauge,.metric-tabs,.incident[open],.quiet[open],.threshold-grid,.limit-row,.watch-editor[open],.resource-readings,.watch-content,li.target,.live-resources,.inspection .results, .limit-row input[type=number]')) {
        if (!el.getClientRects().length) continue
        if (el.scrollWidth > el.clientWidth+2) issues.push('overflow ' + el.className)
        const style = getComputedStyle(el)
        const correctLayer = el.matches('dialog[open]') ? style.backgroundImage.startsWith('linear-gradient(') : style.backgroundImage === 'none'
        if (style.backgroundColor === 'rgb(255, 255, 255)' || !correctLayer) issues.push('color ' + el.className)
        if (el.matches('input') && el.offsetHeight < 28) issues.push('height ' + el.className)
      }
      for (const el of document.querySelectorAll('.metric-tabs')) if(el.clientWidth>400 && el.offsetHeight>70)issues.push('vertical metric selector')
      return issues
    })
    assert.deepEqual(problems,[])
    const image = await app.evaluate(async ({ BrowserWindow }) => {
      const wc = BrowserWindow.getAllWindows()[0].webContents
      return (await wc.capturePage()).resize({ width:wc.getZoomFactor() > 1 ? 900 : 1520 }).toPNG().toString('base64')
    })
    await writeFile(resolve(data, name+'.png'),Buffer.from(image,'base64'))
  }
  await button('多服务器巡检').waitFor()
  await page.evaluate(async () => {
    const api=window.servers
    await api.stop()
    await api.watchSnapshot()
    for (let i=1;i<=5;i++) await api.saveServer({
      id:'s'+i, name:['应用服务器','数据库主机','边缘网关','备份主机','测试节点'][i-1],
      host:'node-'+i+'.invalid', user:'ops', authType:'sshAgent'
    })
  })
  await page.reload()
  await button('多服务器巡检').click()
  await button('定时巡检').click()
  await button('新建计划',pane).click()
  const dialog = page.getByRole('dialog',{name:'新建巡检计划'})
  await dialog.getByLabel('计划名称').fill('核心服务')
  await dialog.getByLabel('巡检间隔').selectOption('1')
  await button('全选当前',dialog).click()
  await button('资源阈值 · 5/5',dialog).click()
  await dialog.getByLabel('CPU告警值').fill('101')
  await dialog.getByText(/CPU告警值须/).waitFor()
  assert.ok(await button('启用并检查',dialog).isDisabled())
  await dialog.getByLabel('CPU告警值').fill('82.5')
  await dialog.getByLabel('CPU恢复值').fill('85')
  await dialog.getByText(/CPU恢复值须/).waitFor()
  await dialog.getByLabel('CPU恢复值').fill('65')
  await dialog.getByLabel('出站恢复值').fill('48')
  await dialog.getByLabel('出站告警值').fill('75')
  await dialog.getByLabel('启用磁盘告警').uncheck()
  assert.ok(await dialog.getByLabel('磁盘告警值').isDisabled())
  await dialog.getByLabel('启用磁盘告警').check()
  await capture('thresholds')
  await button('启用并检查',dialog).click()
  await pane.getByText(/CPU 使用率过高 1\/2/).waitFor()
  assert.equal((await snap()).plans[0].thresholds.cpu.high,82.5)
  await button('立即检查',pane).click()
  await page.waitForFunction(async () => !(await window.servers.watchSnapshot()).running.length)
  assert.equal((await snap()).stats.open,0, 'reading the same sample cannot confirm an alert')
  await hide()
  assert.equal((await nextPoll('high')).stats.open,5)
  assert.equal((await nextPoll('high')).events.length,5)
  const notices=await app.evaluate(()=>global.resourcesFixture.notices)
  assert.equal(notices.length,1)
  assert.match(notices[0],/新增告警 5 项/)
  assert.doesNotMatch(notices[0],/eth0|uplink|\/data|invalid|核心服务|数据库|服务器/)
  await showNotice()
  await button('巡检计划',pane).click()
  assert.equal(await pane.locator('.exceeded').count(),5)
  assert.equal(await pane.getByText('资源达到阈值',{exact:true}).count(),3)
  await pane.getByText('需升级采集器').waitFor()
  await button('确认 应用服务器 CPU 使用率过高',pane).click()
  await page.waitForFunction(async()=>(await window.servers.watchSnapshot()).events.some(e=>e.rule==='cpu'&&e.acknowledgedAt))
  assert.equal((await snap()).stats.open,5)
  await capture('plans')
  await button('查看监控 测试节点',pane).click()
  await button('查看采集器升级设置').click()
  await page.getByRole('heading',{name:'采集器设置与升级'}).waitFor()
  const settings = page.locator('.monitor-settings')
  await button('保存配置并安装内置版本',settings).waitFor()
  await button('取消',settings).click()
  await button('CPU',page.locator('.monitor-pane:visible')).click()
  await page.getByText(/采集器未提供资源历史/).waitFor()
  await page.getByRole('tab',{name:'定时巡检'}).click()
  await pane.getByLabel('筛选巡检记录').selectOption('resource')
  assert.equal(await pane.locator('li.target').count(),3)
  await button('查看监控 边缘网关',pane).click()
  await page.locator('.live-resources').getByText('120 Mbps').waitFor()
  await capture('monitor')
  await page.getByRole('tab',{name:'分组巡检'}).click()
  await button('开始巡检').click()
  await page.getByText(/本轮已检查 5 台/).waitFor()
  await page.getByRole('button',{name:/待核对/}).click()
  await page.locator('.inspection .results').getByText('需升级采集器').waitFor()
  await page.getByRole('button',{name:/正常 1/}).click()
  assert.equal(await page.locator('.inspection .results li').count(),1)
  await page.getByRole('button',{name:/需关注/}).click()
  assert.equal(await page.locator('.inspection .results li').count(),3)
  await capture('group')
  await page.getByRole('tab',{name:'定时巡检'}).click()
  await hide()
  assert.equal((await nextPoll('healthy')).stats.open,5)
  assert.equal((await nextPoll('healthy')).stats.open,0)
  assert.equal((await snap()).events.length,10)
  assert.equal((await app.evaluate(()=>global.resourcesFixture.notices)).length,2)
  await showNotice()
  await pane.getByText('本次通知 · 5 / 5 条', { exact: true }).waitFor()
  assert.equal(await pane.locator('li[data-kind=alert]').count(), 0)
  assert.equal(await pane.locator('li[data-kind=recovery]').count(), 5)
  await button('查看全部记录',pane).click()
  assert.equal(await pane.locator('li[data-kind=alert]').count(), 5)
  await pane.locator('li[data-kind=alert]').getByText(/85.5%.*≥.*82.5%/).waitFor()
  await pane.locator('li[data-kind=recovery]').getByText(/30%.*≤.*65%/).waitFor()
  await pane.locator('li[data-kind=recovery]').getByText(/出站流量过高.*uplink1/).waitFor()
  await capture('events')
  await button('告警复盘 磁盘使用率过高 数据库主机',pane.locator('li[data-kind=alert]')).click()
  const incident=page.getByRole('dialog',{name:'告警复盘'})
  await button('确认告警',incident).click()
  await incident.getByText('已确认',{exact:true}).waitFor()
  assert.equal((await snap()).stats.unread,10)
  await capture('incident')
  await button('预览 AI 只读诊断',incident).click()
  const summary=page.getByRole('dialog',{name:'只读诊断预览'})
  const prompt=await summary.getByLabel('待发送的诊断摘要').innerText()
  assert.match(prompt,/触发读数 94.1%/)
  assert.match(prompt,/恢复读数 67%/)
  assert.doesNotMatch(prompt,/\/data|数据库主机|node-2|invalid/)
  await button('关闭诊断',summary).click()
  await button('限时静默',incident).click()
  const quiet=page.getByRole('dialog',{name:'静默与维护'})
  assert.equal(await quiet.getByLabel('静默主机').inputValue(),'s2')
  assert.equal(await quiet.getByLabel('静默规则').inputValue(),'disk')
  await button('开始静默',quiet).click()
  await quiet.waitFor({state:'hidden'})
  assert.equal((await snap()).plans[0].silences.length,1)
  await button('巡检计划',pane).click()
  await button('静默与维护 核心服务',pane).click()
  await button('维护窗口',quiet).click()
  await capture('maintenance')
  await button('添加维护窗口',quiet).click()
  await quiet.waitFor({state:'hidden'})
  assert.equal((await snap()).plans[0].silences.length,2)
  await button('静默与维护 核心服务',pane).click()
  await button('提前结束',quiet).first().click()
  await page.waitForFunction(async()=>(await window.servers.watchSnapshot()).plans[0].silences.length===1)
  await button('关闭静默设置',quiet).click()
  await pane.getByRole('button',{name:/告警记录/}).click()
  await button('告警复盘 磁盘使用率过高 数据库主机',pane.locator('li[data-kind=alert]')).click()
  await button('查看事发时段',incident).click()
  const monitor=page.locator('.monitor-pane:visible')
  await monitor.getByText('磁盘使用率趋势 · /data').waitFor()
  assert.equal(await monitor.getByLabel('挂载点').inputValue(),'/data')
  const focus=await app.evaluate(()=>global.resourcesFixture.query)
  assert.equal(focus.id,'s2')
  assert.equal(focus.mount,'/data')
  const alert=(await snap()).events.find(e=>e.kind==='alert' && e.rule==='disk')
  assert.ok(focus.from<alert.at && focus.to>alert.at)
  await capture('disk-history')
  await button('返回最新监控',monitor).click()
  await button('CPU',monitor).click()
  await monitor.getByText('CPU使用率趋势').waitFor()
  const chart=monitor.getByRole('img',{name:/CPU使用率/})
  await chart.press('ArrowLeft')
  await button('内存',monitor).click()
  await monitor.getByText('内存使用率趋势').waitFor()
  await button('网络流量',monitor).click()
  await monitor.getByText(/带宽趋势/).waitFor()
  await page.getByRole('tab',{name:'定时巡检'}).click()
  await button('巡检计划',pane).click()
  await button('设置资源阈值 核心服务',pane).click()
  const edit=page.getByRole('dialog',{name:'编辑巡检计划'})
  assert.equal(await edit.getByLabel('出站告警值').inputValue(),'75')
  await app.evaluate(({ BrowserWindow }) => {
    const w=BrowserWindow.getAllWindows()[0]
    w.setSize(900,710)
    w.webContents.setZoomFactor(1.25)
  })
  await page.waitForFunction(()=>innerWidth<=725)
  await button('全部停用',edit).waitFor()
  await capture('limits-125')
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].webContents.setZoomFactor(1.5))
  await page.waitForFunction(()=>innerWidth<=610)
  await button('全部停用',edit).waitFor()
  await capture('limits-compact')
  await button('全部停用',edit).click()
  assert.ok(await edit.getByLabel('内存告警值').isDisabled())
  await button('全部启用',edit).click()
  await edit.getByLabel('启用出站告警').uncheck()
  await button('保存修改',edit).click()
  await pane.getByText('资源阈值 · 4/5').waitFor()
  await page.reload()
  const saved=(await snap()).plans[0].thresholds
  assert.equal(saved.tx,undefined)
  assert.equal(saved.cpu.clear,65)
  assert.deepEqual(errors,[])
  console.log('PASS custom CPU, memory, disk and directional network thresholds, recovery, privacy, persistence and resource views' +
    (wallClock ? ' with four real one-minute timer rounds' : ''))
  console.log(data)
} catch (error) {
  console.error('Resource alert fixture:',data)
  throw error
} finally { await app.close() }
