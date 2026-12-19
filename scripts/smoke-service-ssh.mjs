// Exercise a trusted unpacked build against a new loopback SSH server. Its
// in-memory host only accepts the two bundled status queries for this test.
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdir, mkdtemp, readFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import { _electron as electron } from 'playwright'

const [build, output = 'artifacts', ...options] = process.argv.slice(2)
if (!build) throw Error('Expected an unpacked NodeTern executable')
const base = options.includes('--from-beta8') ? 8 : 7
const from = options.indexOf('--from-beta' + base)
const previous = from < 0 ? undefined : options[from + 1]
if (from >= 0 && (!previous || previous.startsWith('--') || resolve(previous) === resolve(build)))
  throw Error('Supply the separate trusted previous release after --from-beta' + base)
const root = fileURLToPath(new URL('..', import.meta.url))
const { version } = JSON.parse(await readFile(join(root, 'package.json'), 'utf8'))
const env = { ...process.env }
for (const k of Object.keys(env)) {
  if (/^(OPENAI_|CODEX_|SERVERS_|ELECTRON_RUN_AS_NODE)/.test(k)) delete env[k]
}
await mkdir(resolve(output), { recursive: true })
const dir = await mkdtemp(resolve(output, 'service-ssh-'))
const profile = join(dir, 'profile')
const bundle = join(dir, 'fixture.servers')
const exe = join(dir, process.platform === 'win32' ? 'fixture.exe' : 'fixture')
execFileSync('go', ['build', '-mod=readonly', '-o', exe, './cmd/fixture'], {
  env, cwd: join(root, 'mobilecore'), windowsHide: true
})
const server = spawn(exe, ['-port', '0', '-bundle', bundle, '-module', join(root, 'electron/migration.cjs')], {
  env, windowsHide: true, stdio: ['ignore', 'pipe', 'inherit']
})
const exited = once(server, 'exit')
const lines = createInterface({ input: server.stdout })
let app
try {
  await Promise.race([
    once(lines, 'line', { signal: AbortSignal.timeout(20_000) })
      .then(([line]) => assert.match(line, /^Loopback fixture ready /)),
    exited.then(() => { throw Error('Loopback fixture did not start') })
  ])
  const launch = executable => electron.launch({
    executablePath: resolve(executable), env,
    args: ['--hidden', '--user-data-dir=' + profile, '--force-device-scale-factor=1']
  })
  app = await launch(previous || build)
  const installed = await app.evaluate(({ app }) => ({
    data: app.getPath('userData'), version: app.getVersion()
  }))
  assert.equal(resolve(installed.data), profile)
  assert.equal(installed.version, previous ? '0.11.0-beta.'+base : version)
  const page = await app.firstWindow()
  page.setDefaultTimeout(15_000)
  await page.locator('.brand-logo').waitFor()
  await page.evaluate(async () => {
    await window.servers.stop()
    await window.servers.updateSettings({ channel: 'stable', autoCheck: false })
  })
  // Only the native picker is substituted. The normal import, host validation,
  // SSH sessions and renderer-to-main calls must run in the packaged program.
  await app.evaluate(({ dialog }, file) => {
    dialog.showOpenDialog = async () => ({ canceled: false, filePaths: [file] })
  }, bundle)
  const count = await page.evaluate(async () => {
    const api = window.servers
    if ((await api.load()).servers.length) throw Error('Expected a new QA profile')
    const { token } = await api.selectMigration()
    const { rows } = await api.previewMigration({ token, passphrase: ' 手机互通 Synthetic 2026 ' })
    if (rows.length !== 8 || !rows.every(r => r.config.host === '127.0.0.1' &&
        r.config.port === rows[0].config.port && r.config.port > 0 && r.keyIncluded &&
        r.fingerprints.length === 1 && !r.hostConflict)) throw Error('Unexpected SSH fixture')
    const choices = rows.map(r => ['demo', 'limited', 'legacy', 'missing', 'clock'].includes(r.config.user) ? 'add' : 'skip')
    await api.commitMigration({ token, choices, trustHosts: true })
    return (await api.load()).servers.length
  })
  assert.equal(count, 5)
  await page.reload()
  const sheet = page.locator('.service-dialog[open]')
  async function follow(name) {
    await sheet.getByRole('button', { name: '关注 ' + name, exact: true }).click()
    await sheet.getByRole('button', { name: '取消关注 ' + name, exact: true }).waitFor()
  }
  async function check(name, verify) {
    const host = page.locator('.ops-home .host-row').filter({ hasText: name })
    await host.getByRole('button', { name: '服务状态', exact: true }).click()
    await sheet.locator('.service-list[aria-busy=false]').waitFor()
    await verify(await sheet.innerText())
    await sheet.getByRole('button', { name: '关闭服务状态' }).click()
    await sheet.waitFor({ state: 'hidden' })
  }
  await check('edge-01', async text => {
    assert.match(text, /jobs-worker/)
    assert.match(text, /退出码 137/)
    assert.match(text, /sync-worker\.service/)
    assert.match(text, /自动重启 3 次/)
    await follow('edge-api')
    await follow('sync-worker.service')
    await sheet.getByRole('button', { name: '刷新状态' }).click()
    await sheet.getByText(/健康检查失败 → 运行正常|运行正常 → 健康检查失败/).waitFor()
  })
  await check('batch-08', async text => {
    assert.match(text, /权限不足/)
    assert.match(text, /sync-worker\.service/)
    assert.doesNotMatch(text, /private-fixture/)
    await follow('sync-worker.service')
  })
  await check('clock-03', text => assert.match(text, /时间偏差/))
  await check('app-05', text => assert.match(text, /未找到命令/))
  await check('api-07', text => {
    assert.match(text, /列表不完整/)
    assert.match(text, /queue@511\.service/)
    assert.doesNotMatch(text, /queue@512\.service/)
  })
  assert.doesNotMatch(await readFile(join(profile,'servers.json'),'utf8'), /edge-api|sync-worker|private-fixture/)
  const existing = !!previous && base===8
  if(existing) {
    // Opt in two synthetic units on the actual predecessor, then pause one.
    // The unmonitored Docker star must remain off after the upgrade.
    await page.evaluate(async()=>{
      const api=window.servers
      const units=(await api.followedServices()).rows.filter(r=>r.kind==='systemd')
      const {servers}=await api.load()
      for(const row of units){
        const host=servers.find(s=>s.id===JSON.parse(row.key)[0])
        if(host.host!=='127.0.0.1') throw Error('Expected local fixture')
        await api.watchService({...host,uid:row.uid,revision:'',mode:'silent'})
      }
    })
    // Read back both committed samples before pausing. A newly enabled
    // monitor can still have its first read queued when the page is hidden.
    const started=Date.now()
    for (;;) {
      const units=await page.evaluate(async()=>(await window.servers.followedServices())
        .rows.filter(r=>r.kind==='systemd').map(r=>r.watch))
      assert.equal(units.length,2)
      if(units.every(w=>w?.checkedAt>0)){
        assert.deepEqual(units.map(w=>w.verdict),['bad','bad'])
        break
      }
      if(Date.now()-started>60_000) throw Error('Beta.8 has not saved both scheduled observations')
      await delay(250)
    }
    await page.evaluate(async()=>{
      const api=window.servers
      const row=(await api.followedServices()).rows.find(r=>r.kind==='systemd')
      const host=(await api.load()).servers.find(s=>s.id===JSON.parse(row.key)[0])
      await api.watchService({...host,uid:row.uid,revision:row.watch.revision,mode:'pause'})
    })
  }
  const selections = await page.evaluate(() => window.servers.followedServices())
  const history = rows => rows.map(({uid,id,kind,history}) => ({uid,id,kind,history}))
    .sort((a,b) => a.uid.localeCompare(b.uid))
  assert.equal(selections.rows.length, 3)
  if(existing) assert.equal(selections.rows.filter(r=>r.watch?.checkedAt && r.watch.verdict==='bad').length,2)
  await app.close()
  app = await launch(build)
  assert.deepEqual(await app.evaluate(({ app }) => [app.getPath('userData'), app.getVersion()]), [profile, version])
  const resumed = await app.firstWindow()
  resumed.setDefaultTimeout(20_000)
  await resumed.locator('.ops-home').getByRole('button',{name:'关注服务',exact:true}).click()
  const board = resumed.locator('.service-board')
  await board.getByRole('button',{name:'待核对 3',exact:true}).waitFor()
  await board.getByRole('button',{name:existing?'监控中 1':'监控中 0',exact:true}).waitFor()
  const restored = await resumed.evaluate(() => window.servers.followedServices())
  assert.deepEqual(history(restored.rows), history(selections.rows))
  if(existing) {
    assert.equal(restored.rows.filter(r=>r.watch?.enabled).length,1)
    assert.equal(restored.rows.filter(r=>r.watch && !r.watch.enabled).length,1)
    assert.equal(restored.rows.find(r=>r.kind==='docker').watch,undefined)
    for(const row of restored.rows)assert.deepEqual(row.watch,selections.rows.find(r=>r.uid===row.uid).watch)
    await board.getByRole('button',{name:'筛选已暂停 1 项',exact:true}).waitFor()
    await board.getByRole('button',{name:'批量管理',exact:true}).click()
    await board.getByLabel('监控操作').selectOption('pause')
    await board.getByRole('button',{name:'确认暂停监控 · 1 项',exact:true}).click()
    await board.getByRole('button',{name:'监控中 0',exact:true}).waitFor()
    const paused=await resumed.evaluate(()=>window.servers.followedServices())
    assert.ok(paused.rows.some(r=>r.watch?.health?.validAt>0 && !r.watch.enabled))
    console.log('PASS Beta.8 encrypted histories, scheduled reads, paused and unmonitored selections, batch pause')
  } else {
    assert.ok(restored.rows.every(row => !row.watch), 'Following a service must not grant background access')
    if (previous) console.log('PASS Beta.7 encrypted selections and histories, all monitors remain off after upgrade')
  }
  await board.getByRole('button',{name:'刷新关注 · 2 台',exact:true}).click()
  await board.getByText('已查询 2 台',{exact:true}).waitFor()
  const result = await resumed.evaluate(() => window.servers.followedServices())
  assert.equal(result.error,'')
  assert.equal(result.rows.length,3)
  assert.equal(result.rows.filter(r=>r.name==='sync-worker.service' && r.tone==='bad' && r.live).length,2)
  assert.equal(result.rows.find(r=>r.name==='edge-api').history.some(e=>e.text.includes('→')),true)
  assert.equal(new Set(result.rows.map(r=>r.key)).size,2)
  console.log('PASS', version, 'packaged SSH, encrypted selections after restart, 2-host refresh, permissions, skew, missing Docker and 520 units')
  if (options.includes('--period')) {
    // A fresh fixture user returns three failed checks followed by sustained
    // health. The foreground read below consumes the first failure. No time
    // jumps or manual ticks. The installed scheduler owns all later checks.
    const uid = await resumed.evaluate(async()=>{
      const api=window.servers
      const previous=(await api.load()).servers.find(s=>s.user==='demo')
      if(previous.host!=='127.0.0.1') throw Error('Expected local fixture')
      const host=await api.saveServer({...previous,user:'service-cycle'})
      const requestId=crypto.randomUUID()
      const reading=await api.serviceStatus({...host,requestId})
      const item=reading.docker.items.find(r=>r.name==='edge-api')
      if(item.health!=='unhealthy') throw Error('Expected simulated failure')
      const selected=await api.followService({...host,requestId,kind:'docker',serviceId:item.id})
      const row=selected.rows.find(r=>r.name==='edge-api')
      if(!row || row.watch) throw Error('A new follow must not inherit monitoring')
      await api.watchService({...host,uid:row.uid,revision:'',mode:'silent'})
      return row.uid
    })
    const state = () => resumed.evaluate(async uid=>(await window.servers.followedServices())
      .rows.find(r=>r.uid===uid).watch,uid)
    const times=[]
    for(let i=0;i<4;i++){
      const start=Date.now()
      const before=times.at(-1) || 0
      let watch
      do {
        if(Date.now()-start>(i?23*60_000:60_000)) throw Error('Periodic check missed')
        await delay(i?4000:350)
        watch=await state()
      } while(watch.checkedAt<=before)
      times.push(watch.checkedAt)
      if(i) assert.ok(watch.checkedAt-before>=900)
      assert.equal(watch.events.length,[0,1,1,2][i])
      assert.equal(watch.status,i<2?'健康检查失败':'运行正常')
      assert.equal(watch.health.validAt,watch.checkedAt)
      assert.equal(watch.health.state,i<2?'b':'g')
      assert.equal(watch.health.trace.split(',').filter(p=>/[gb]$/.test(p)).length,i+1)
      assert.equal(!!watch.since,i===1 || i===2)
      assert.ok(watch.events.every(e=>e.delivery==='muted' && !e.batch))
      console.log('Background check',i+1,watch.checkedAt,'alerts and recoveries',watch.events.length)
    }
    const {events,revision}=await state()
    assert.equal(events[0].kind,'recovery')
    assert.equal(events[0].since,events[1].at)
    await resumed.evaluate(async ({uid,revision})=>{
      const api=window.servers
      const host=(await api.load()).servers.find(s=>s.user==='service-cycle')
      await api.watchService({...host,uid,revision,mode:'pause'})
    },{uid,revision})
    assert.equal((await state()).enabled,false)
    assert.doesNotMatch(await readFile(join(profile,'servers.json'),'utf8'),/edge-api|健康检查失败|服务恢复/)
    console.log('PASS packaged real service scheduler, hidden window, observed seconds',times.at(-1)-times[0])
  }
} finally {
  try { await app?.close() } finally {
    lines.close()
    if (server.exitCode === null && server.signalCode === null) server.kill()
    await exited
  }
}
