import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts', { recursive: true })
const data = await mkdtemp(resolve('artifacts/watch-ui-'))
const app = await electron.launch({ args: ['.'], env: { ...process.env, SERVERS_TEST_DATA: data, SERVERS_DEV: '0' } })
try {
  const page = await app.firstWindow()
  const errors = []
  page.setDefaultTimeout(10000)
  page.on('pageerror', error => errors.push(error.message))
  const button = (name, root = page) => root.getByRole('button', { name, exact: true })
  const snap = () => page.evaluate(() => window.servers.watchSnapshot())
  const capture = async name => {
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    const image = await app.evaluate(async ({ BrowserWindow }) => {
      const wc = BrowserWindow.getAllWindows()[0].webContents
      return (await wc.capturePage()).resize({ width: wc.getZoomFactor() > 1 ? 900 : 1520 }).toPNG().toString('base64')
    })
    await writeFile(resolve(data, name + '.png'), Buffer.from(image, 'base64'))
  }
  const wallClock = process.env.SERVERS_WATCH_WALL_CLOCK === '1'
  await app.evaluate(({ BrowserWindow, Notification, Tray }, wallClock) => {
    BrowserWindow.getAllWindows()[0].setSize(1520, 950)
    const require = process.getBuiltinModule('module').createRequire(process.cwd() + '/package.json')
    const { Collector } = require('./electron/collector.cjs')
    const { InspectionWatch } = require('./electron/inspection-watch.cjs')
    const fixture = global.watchFixture = {
      mode: 'fault', notices: [], calls: [], details: [], now: Math.floor(Date.now() / 1000), active: 0, peak: 0
    }
    if (wallClock) Object.defineProperty(fixture, 'now', { get: () => Math.floor(Date.now() / 1000) })
    const snapshot = InspectionWatch.prototype.snapshot
    InspectionWatch.prototype.snapshot = function () {
      if (!fixture.watch) {
        fixture.watch = this
        if (!wallClock) this.clock = () => fixture.now
        this.online = () => true
        this.supported = true
      }
      return snapshot.call(this)
    }
    Object.defineProperty(Notification.prototype, 'show', { configurable: true, value() {
      fixture.notices.push({ title: this.title, body: this.body })
      fixture.click = () => this.emit('click')
      this.emit('show')
    } })
    const setMenu = Tray.prototype.setContextMenu
    Tray.prototype.setContextMenu = function (menu) {
      fixture.menu = menu
      return setMenu.call(this, menu)
    }
    Collector.prototype.lightStatus = async (id, version, signal) => {
      if (!version) throw new Error('no connection version')
      fixture.calls.push(id)
      fixture.peak = Math.max(++fixture.active, fixture.peak)
      try {
        await new Promise(resolve => setTimeout(resolve, 65))
        signal.throwIfAborted()
        const at = fixture.now
        const status = {
          protocol: 1, schema: 2, config: { intervalSeconds: 5, modules: ['system', 'network'] }, lastSample: at,
          modules: { system: { available: true, collectedAt: at }, network: { available: true, collectedAt: at } }
        }
        if (fixture.mode === 'timeout' && id === 'node-1') throw new Error('timeout private details')
        if (fixture.mode === 'auth' && id === 'node-1') throw new Error('Authentication failed private details')
        if (fixture.mode === 'fault' && id === 'node-1') status.modules.system = { available: false, error: 'private log', collectedAt: at }
        if (fixture.mode === 'fault' && id === 'node-2') status.lastSample -= 240
        if (id === 'node-5') return { installed: false }
        return { installed: true, status }
      } finally { fixture.active-- }
    }
    Collector.prototype.snapshot = async id => { fixture.details.push(id); return { installed: false } }
  }, wallClock)
  const fixture = () => app.evaluate(({ BrowserWindow }) => {
    const f = global.watchFixture
    return { peak: f.peak, calls: f.calls, notices: f.notices, details: f.details,
      tray: f.menu?.items.map(item => item.label), visible: BrowserWindow.getAllWindows()[0].isVisible() }
  })
  // Advance the isolated main-process clock. The production timer, scheduler,
  // Store commit, IPC and Notification events run even when the window is hidden.
  const advance = (mode, seconds = 60) => app.evaluate(async (_, { mode, seconds, wallClock }) => {
    const f = global.watchFixture
    const version = f.watch.state.version
    f.mode = mode
    if (!wallClock) {
      f.now += seconds
      f.watch.arm()
    }
    const due = f.watch.state.plans[0].nextAt
    const deadline = Date.now() + (wallClock ? seconds + 15 : 5) * 1000
    while (Date.now() < deadline) {
      if (f.watch.state.version > version && !f.watch.running) {
        if (f.watch.state.plans[0].lastAt < due) throw new Error('Schedule ran early')
        return
      }
      await new Promise(resolve => setTimeout(resolve, wallClock ? 250 : 20))
    }
    throw new Error('No scheduled poll completed')
  }, { mode, seconds, wallClock })
  const checkLayout = async () => {
    const issues = await page.locator('.watch-pane').evaluate(pane => {
      const issues = []
      const style = getComputedStyle(pane)
      if (style.getPropertyValue('--accent').trim().toLowerCase() !== '#67f3e2' ||
          style.getPropertyValue('--v-accent').trim().toLowerCase() !== '#3ae1ce') issues.push('accent drift')
      if (style.backgroundColor !== 'rgb(20, 41, 68)' || style.colorScheme !== 'dark') issues.push('surface drift')
      for (const el of [pane, ...pane.querySelectorAll('.watch-content, .plan, li, .actions, dialog[open], .choices, input, select, button')]) {
        if (!el.getClientRects().length) continue
        const css = getComputedStyle(el)
        const painted = el.matches('dialog[open],button.primary')
        const correctLayer = painted ? css.backgroundImage.startsWith('linear-gradient(') : css.backgroundImage === 'none'
        if (!correctLayer || css.backgroundColor === 'rgb(255, 255, 255)') issues.push('unexpected background ' + el.className)
        if (!el.matches('input,select') && el.scrollWidth > el.clientWidth + 2) issues.push('overflow ' + el.className)
        if (el.matches('button') && el.offsetHeight < 28) issues.push('small button ' + el.textContent)
      }
      return issues
    })
    assert.deepEqual(issues, [])
  }
  await page.getByRole('heading', { name: '选择服务器，开始工作。' }).waitFor()
  const group = await page.evaluate(async () => {
    const api = window.servers
    await api.watchSnapshot()
    await api.stop()
    const group = await api.saveGroup({ name: '生产节点' })
    for (let i = 1; i <= 7; i++) await api.saveServer({
      id: 'node-' + i, name: '华东节点 0' + i, host: 'host-' + i + '.invalid', user: 'ops',
      authType: i === 7 ? 'unspecified' : 'sshAgent', groupId: i <= 5 ? group.id : ''
    })
    return group.id
  })
  await page.reload()
  await button('多服务器巡检').click()
  await page.getByLabel('巡检分组').selectOption(group)
  await button('定时巡检').click()
  const pane = page.locator('.watch-pane')
  await pane.getByText('尚未设置定时巡检').waitFor()
  assert.equal((await fixture()).calls.length, 0)
  await button('新建计划', pane).click()
  const editor = page.getByRole('dialog', { name: '新建巡检计划' })
  assert.equal(await editor.getByLabel('筛选计划分组').inputValue(), group)
  assert.equal(await editor.getByLabel('计划名称').inputValue(), '生产节点巡检')
  assert.equal(await editor.getByLabel('巡检间隔').inputValue(), '5')
  assert.ok(await button('启用并检查', editor).isDisabled())
  await editor.getByLabel('巡检间隔').selectOption('1')
  await button('全选当前', editor).click()
  await editor.getByText('已选 5 台').waitFor()
  await checkLayout()
  await capture('editor')
  await button('启用并检查', editor).click()
  await pane.getByText('系统模块异常 1/2').waitFor()
  assert.equal((await fixture()).notices.length, 0)
  assert.equal((await fixture()).peak, 3)
  assert.equal((await fixture()).calls.length, 5)
  await page.evaluate(() => window.servers.windowControl('close'))
  await advance('fault')
  await advance('fault')
  const background = await fixture()
  assert.equal(background.visible, false)
  assert.equal(background.notices.length, 1)
  assert.match(background.notices[0].body, /新增告警 2 项/)
  assert.doesNotMatch(JSON.stringify(background.notices), /private|invalid|华东|node-|ops/)
  assert.ok(background.tray.some(label => /2 项未恢复.*2 条未读/.test(label)))
  await app.evaluate(() => global.watchFixture.click())
  await pane.getByText('异常告警', { exact: true }).first().waitFor({ state: 'attached' })
  await button('全部标为已读', pane).waitFor()
  assert.equal((await fixture()).visible, true)
  assert.equal(await pane.locator('li.unread').count(), 2)
  await pane.getByText(/本次通知 · 2 \/ 2 条/).waitFor()
  assert.equal(await pane.getByText('已提交系统', { exact: true }).count(), 2)
  await button('巡检计划', pane).click()
  await pane.getByText('2 项未恢复').waitFor()
  await checkLayout()
  await capture('plans')
  await pane.getByLabel('筛选巡检记录').selectOption('open')
  assert.equal(await pane.locator('li.target').count(), 2)
  await pane.getByLabel('筛选巡检记录').selectOption('all')
  await advance('timeout')
  await advance('healthy')
  await pane.getByText(/系统模块异常 · 恢复确认/).waitFor()
  assert.equal((await snap()).stats.open, 1)
  await advance('healthy')
  assert.equal((await snap()).stats.open, 0)
  assert.equal((await fixture()).notices.length, 3)
  await app.evaluate(() => global.watchFixture.click())
  const review = page.getByRole('dialog', {name:'告警复盘'})
  await review.getByText(/华东节点 01/).waitFor()
  assert.equal(await pane.locator('li[data-kind=recovery]').count(), 1)
  await capture('notification-detail')
  await review.getByText('补充复盘信息 · 可选',{exact:true}).click()
  await review.getByRole('checkbox').check()
  await review.getByRole('textbox').fill('synthetic-secret timeout\nNo space left on device')
  await button('预览 AI 只读诊断', review).click()
  const preview = page.getByLabel('待发送的诊断摘要')
  await preview.waitFor()
  const content = await preview.innerText()
  assert.match(content, /前后 30 分钟/)
  assert.match(content, /超时 1 行/)
  assert.doesNotMatch(content, /synthetic-secret|No space left|华东节点|host-1/)
  await capture('incident-context')
  await page.getByRole('button', { name: '关闭诊断', exact: true }).click()
  await page.keyboard.press('Escape')
  await button('查看全部记录', pane).click()
  await page.getByRole('button', { name: /巡检提醒/ }).click()
  await pane.locator('li[data-kind=recovery]').first().waitFor()
  assert.equal(await pane.locator('li[data-kind=recovery]').count(), 2)
  await capture('events')
  await button('全部标为已读', pane).click()
  await page.waitForFunction(async () => (await window.servers.watchSnapshot()).stats.unread === 0)
  await pane.getByLabel('筛选巡检记录').selectOption('recovery')
  await pane.getByLabel('搜索巡检计划或服务器').fill('01')
  await button('查看监控 华东节点 01', pane).click()
  await page.getByRole('tab', { name: /华东节点 01/ }).waitFor()
  await page.getByRole('heading', { name: '启用长期网络监控' }).waitFor()
  assert.deepEqual((await fixture()).details, ['node-1'])
  await page.getByRole('tab', { name: '定时巡检' }).click()
  await button('巡检计划', pane).click()
  await button('暂停', pane).click()
  await button('启用', pane).waitFor()
  await page.reload()
  await button('定时任务').click()
  await button('定时巡检').click()
  await button('启用', pane).waitFor()
  assert.equal((await snap()).events.length, 4)
  const checks = (await fixture()).calls.length
  await button('测试通知', pane).click()
  await pane.getByText(/系统已接收测试通知/).waitFor()
  assert.equal((await fixture()).calls.length, checks)
  assert.equal((await snap()).events.length, 4)
  await button('启用', pane).click()
  await page.waitForFunction(async () => {
    const s = await window.servers.watchSnapshot()
    return s.plans[0].enabled && !s.running.length && s.plans[0].nextAt > s.plans[0].lastAt
  })
  await button('暂停任务和巡检调度').click()
  await pane.getByText('任务和巡检调度已暂停。').waitFor()
  assert.ok(await button('立即检查', pane).isDisabled())
  await button('恢复任务和巡检调度', pane).click()
  await page.waitForFunction(async () => {
    const s = await window.servers.watchSnapshot()
    return !s.paused && !s.running.length && s.plans[0].nextAt > s.plans[0].lastAt
  })
  await button('收起 Copilot').click()
  await button('收起功能侧栏').click()
  await app.evaluate(({ BrowserWindow }) => {
    const w = BrowserWindow.getAllWindows()[0]
    w.setSize(1080, 790)
    w.webContents.setZoomFactor(1.25)
  })
  await page.waitForFunction(() => innerWidth <= 870)
  await checkLayout()
  await app.evaluate(({ BrowserWindow }) => {
    const w = BrowserWindow.getAllWindows()[0]
    w.setSize(900, 710)
    w.webContents.setZoomFactor(1.5)
  })
  await page.waitForFunction(() => innerWidth <= 610)
  await checkLayout()
  await capture('compact')
  await button('编辑', pane).click()
  const edit = page.getByRole('dialog', { name: '编辑巡检计划' })
  await edit.getByLabel('计划名称').waitFor()
  assert.ok(await edit.getByLabel('巡检 华东节点 07').isDisabled())
  await checkLayout()
  await capture('edit-compact')
  await edit.getByLabel('发送异常和恢复的桌面通知').uncheck()
  await button('保存修改', edit).click()
  await pane.getByText('仅应用内').waitFor()
  const beforeSleep = (await snap()).version
  await app.evaluate(({ powerMonitor }) => { powerMonitor.emit('suspend') })
  await pane.getByText(/系统休眠或等待更新/).waitFor()
  assert.ok(await button('立即检查', pane).isDisabled())
  await app.evaluate(({ powerMonitor }) => { powerMonitor.emit('resume') })
  await page.waitForFunction(async before => {
    const s = await window.servers.watchSnapshot()
    return !s.held && !s.running.length && s.version > before
  }, beforeSleep)
  await app.evaluate(() => { global.watchFixture.mode = 'auth' })
  await button('立即检查', pane).click()
  await pane.getByText('请检查私钥或 SSH Agent').waitFor()
  await button('查看概览 华东节点 01', pane).click()
  await page.getByRole('heading', { name: '华东节点 01' }).waitFor()
  await page.getByRole('tab', { name: '定时巡检' }).click()
  await page.evaluate(async () => {
    const api = window.servers
    const { servers } = await api.load()
    const server = servers.find(s => s.id === 'node-1')
    await api.saveServer({ ...server, host: 'changed.invalid' })
    await api.saveServer(server)
  })
  await pane.getByText('待确认连接').waitFor()
  assert.equal((await snap()).stats.invalid, 1)
  await button('核对连接', pane).click()
  assert.equal(await edit.getByLabel('巡检 华东节点 01').isChecked(), false)
  await edit.getByLabel('巡检 华东节点 01').check()
  await button('保存修改', edit).click()
  await page.waitForFunction(async () => {
    const s = await window.servers.watchSnapshot()
    return s.stats.invalid === 0 && !s.running.length && s.plans[0].targets[0].last?.state === 'failed'
  })
  assert.doesNotMatch(JSON.stringify(await snap()), /private details|changed\.invalid/)
  await button('移除计划 生产节点巡检').click()
  await page.keyboard.press('Escape')
  assert.equal((await snap()).plans.length, 1)
  await button('移除计划 生产节点巡检').click()
  await button('移除计划', pane).click()
  await pane.getByText('尚未设置定时巡检').waitFor()
  assert.equal((await snap()).plans.length, 0)
  assert.equal((await snap()).events.length, 4)
  assert.deepEqual(errors, [])
  console.log('PASS opt-in plans, background checks, tray and native alerts, distinct recoveries, local history, pause, restart and narrow layout')
  console.log(data)
} catch (error) {
  console.error('Isolated watch fixture:', data)
  throw error
} finally { await app.close() }
