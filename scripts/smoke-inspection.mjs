import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp } from 'node:fs/promises'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts', { recursive:true })
const data = await mkdtemp(resolve('artifacts/inspection-ui-'))
const app = await electron.launch({ args:['.'], env:{ ...process.env, SERVERS_TEST_DATA:data, SERVERS_DEV:'0' } })
try {
  const page = await app.firstWindow(), errors = []
  page.setDefaultTimeout(12000)
  page.on('pageerror', e => errors.push(e.message))
  await app.evaluate(({ BrowserWindow }) => {
    BrowserWindow.getAllWindows()[0].setSize(1520, 950)
    const require = process.getBuiltinModule('module').createRequire(process.cwd() + '/package.json')
    const { Collector } = require('./electron/collector.cjs')
    const fixture = global.inspection = { pending:0, peak:0, starts:[], details:[], prompts:[], hold:false, timeout:true }
    Collector.prototype.lightStatus = async function(id, version, signal) {
      if (!version) throw new Error('missing connection binding')
      fixture.starts.push(id)
      fixture.pending++
      fixture.peak = Math.max(fixture.pending, fixture.peak)
      try {
        if (fixture.hold) await new Promise((_, reject) => signal.addEventListener('abort', () => reject(signal.reason), { once:true }))
        await new Promise(resolve => setTimeout(resolve, 45))
        signal.throwIfAborted()
        if (id === 'node-9') return { installed:false }
        if (id === 'node-10' && fixture.timeout) throw new Error('SSH timeout')
        const status = { version:'0.1.0-alpha.3', protocol:1, schema:2,
          config:{ intervalSeconds:5, modules:['network','system'] },
          modules:{ network:{ available:true }, system:{ available:true } }, lastSample:Math.floor(Date.now()/1000) - 4 }
        if (id === 'node-7') status.modules.system = { available:false, error:'private service output' }
        if (id === 'node-8') status.lastSample -= 240
        return { installed:true, status }
      } finally { fixture.pending-- }
    }
    Collector.prototype.snapshot = async function(id) { fixture.details.push(id); return { installed:false } }
    require('./scripts/fixtures/diagnostic-runtime.cjs')(fixture)
  })
  await page.evaluate(async () => {
    const group = await window.servers.saveGroup({ name:'生产节点' })
    for (let i = 1; i <= 11; i++) await window.servers.saveServer({
      id:'node-' + i, name:'华东节点 ' + String(i).padStart(2,'0'), host:'node-' + i + '.invalid',
      port:22, user:'test', authType:'sshAgent', groupId:i < 11 ? group.id : '', notes:'sensitive fixture'
    })
  })
  await page.reload()
  const fixture = () => app.evaluate(() => global.inspection)
  const start = page.getByRole('button',{ name:'检查本组 生产节点',exact:true })
  const rows = page.locator('.inspection .results li')
  const inspect = page.getByRole('button',{name:/AI 只读诊断/})
  await start.waitFor()
  assert.equal((await fixture()).starts.length, 0)
  await start.click()
  await page.getByText(/本轮已检查 10 台/).waitFor()
  assert.equal(await rows.count(), 10)
  assert.equal(await rows.first().getAttribute('data-state'), 'fault')
  for (const [state,n] of Object.entries({ ok:6, fault:1, stale:1, absent:1, timeout:1 })) {
    assert.equal(await page.locator('.results li[data-state="'+state+'"]').count(), n)
  }
  assert.equal((await fixture()).peak,3)
  assert.deepEqual((await fixture()).details,[])
  assert.deepEqual((await fixture()).prompts,[])
  await page.screenshot({ path:resolve(data,'group.png') })
  await page.getByRole('button',{name:/需关注/}).click()
  assert.equal(await rows.count(),2)
  await inspect.click()
  const review = page.getByRole('dialog',{ name:'只读诊断预览' })
  await review.waitFor()
  const summary = await review.getByLabel('待发送的诊断摘要').innerText()
  assert.match(summary, /采集异常/)
  assert.match(summary, /采样已过期/)
  assert.doesNotMatch(summary, /invalid|private|华东|sensitive|node-/)
  await page.screenshot({ path:resolve(data,'draft.png') })
  await review.getByRole('button',{ name:'取消' }).click()
  assert.deepEqual((await fixture()).prompts,[])
  await page.waitForFunction(async () => (await window.servers.load()).runtime.state === 'ready')
  await inspect.click()
  await review.getByRole('button',{ name:'确认发送只读诊断' }).click()
  await page.getByRole('dialog').getByText('模拟诊断完成，请核对系统模块。').waitFor()
  assert.deepEqual((await fixture()).prompts,[summary])
  await page.getByRole('dialog').getByRole('button',{ name:'关闭',exact:true }).click()
  assert.equal(await page.getByText('模拟诊断完成，请核对系统模块。').count(),0)
  await page.getByRole('button',{ name:'定时任务',exact:true }).click()
  await page.getByRole('button',{ name:/2 台 · 已完成/ }).click()
  const archived = page.getByRole('dialog',{ name:'AI 只读诊断' })
  await archived.getByText('模拟诊断完成，请核对系统模块。').waitFor()
  assert.match(await archived.innerText(), /华东节点 07/)
  assert.equal(await archived.getByRole('button',{ name:'确认发送只读诊断' }).count(),0)
  await archived.getByRole('button',{ name:'关闭',exact:true }).click()
  await page.getByRole('button',{ name:'运维工作台',exact:true }).click()
  await page.getByRole('button',{name:/^全部 \d/}).click()
  await app.evaluate(()=>{global.inspection.timeout=false})
  await page.getByRole('button',{name:'重试失败项'}).click()
  await page.getByText(/已重试 1 台/).waitFor()
  assert.deepEqual((await fixture()).starts.slice(10),['node-10'])
  await page.getByRole('button',{name:'重新检查 华东节点 07'}).click()
  await page.getByText('连续两次需关注').waitFor()
  assert.deepEqual((await fixture()).starts.slice(11),['node-7'])
  await page.getByRole('button',{name:'安装说明 华东节点 09'}).click()
  await page.getByRole('heading',{name:'启用长期网络监控'}).waitFor()
  assert.deepEqual((await fixture()).details,['node-9'])
  await page.getByRole('tab',{name:/分组巡检/}).click()
  await app.evaluate(()=>{global.inspection.hold=true})
  await page.getByRole('button',{name:'重新巡检'}).click()
  await page.getByText(/检查中 0/).waitFor()
  await page.getByRole('button',{name:'取消巡检'}).click()
  await page.getByText(/已取消，已完成/).waitFor()
  assert.ok((await fixture()).starts.length <= 15)
  assert.equal((await fixture()).pending,0)
  await app.evaluate(()=>{global.inspection.hold=false})
  await page.getByLabel('巡检分组').selectOption('')
  await page.getByRole('button',{name:'开始巡检'}).click()
  await page.getByText(/本轮已检查 1 台/).waitFor()
  assert.equal((await fixture()).starts.at(-1),'node-11')
  await page.getByRole('button',{ name:'收起 Copilot',exact:true }).click()
  await page.getByRole('button',{ name:'收起功能侧栏',exact:true }).click()
  await app.evaluate(({BrowserWindow})=>{ const w=BrowserWindow.getAllWindows()[0];w.setSize(900,710);w.webContents.setZoomFactor(1.5) })
  await page.waitForFunction(()=>innerWidth<=610)
  assert.ok(await page.locator('.inspection').evaluate(p=>p.scrollWidth<=p.clientWidth+1 && p.querySelector('.inspector').scrollWidth<=p.querySelector('.inspector').clientWidth+1))
  await page.screenshot({ path:resolve(data,'compact.png') })
  await app.evaluate(({powerMonitor})=>{powerMonitor.emit('suspend')})
  await page.getByText(/电脑已休眠/).waitFor()
  assert.ok(await inspect.isDisabled())
  assert.equal(await page.locator('.results li[data-state="ok"]').count(),0)
  assert.deepEqual(errors,[])
  console.log('PASS 10-host inspection, sorting, retry, cancellation, group isolation, target navigation, AI preview, user confirmation and isolated result')
  console.log(data)
} finally { await app.close() }
