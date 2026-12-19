// Pass two trusted, unpacked builds. Never open an installed user's profile.
import { _electron as electron } from 'playwright'
import { join, resolve } from 'node:path'
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises'
import assert from 'node:assert/strict'

const [oldPath, newPath, output = 'artifacts'] = process.argv.slice(2)
if (!oldPath || !newPath) throw new Error('Expected previous and current portable executables')
await mkdir(resolve(output), { recursive: true })
const profile = await mkdtemp(resolve(output, 'brand-upgrade-'))
const env = { ...process.env }
for (const key of Object.keys(env)) {
  if (/^(OPENAI_|CODEX_|SERVERS_|ELECTRON_RUN_AS_NODE)/.test(key)) delete env[key]
}

async function run(executable, check) {
  const app = await electron.launch({
    executablePath: resolve(executable), env,
    args: ['--hidden', '--user-data-dir=' + profile, '--force-device-scale-factor=1']
  })
  try {
    const installed = await app.evaluate(({ app }) => ({
      data: app.getPath('userData'), session: app.getPath('sessionData'),
      name: app.getName(), version: app.getVersion()
    }))
    assert.equal(resolve(installed.data), profile)
    const page = await app.firstWindow()
    await page.locator('.brand-logo').waitFor()
    await check(page, app, installed)
  } finally {
    await app.close()
  }
}

let previousId, previousPlan
await run(oldPath, async (page, app, installed) => {
  assert.match((await page.locator('.brand strong').innerText()).toLowerCase(), /^(serverloom|nodetern)$/)
  ;[previousId, previousPlan] = await page.evaluate(async () => {
    await window.servers.stop()
    await window.servers.updateSettings({ channel: 'stable', autoCheck: false })
    await window.servers.saveServer({ name: '北区测试节点', host: 'north.example.invalid', user: 'demo', authType: 'sshAgent' })
    const { id, connectionVersion } = (await window.servers.load()).servers[0]
    const planId = await window.servers.saveWatch({ name: '升级验证', intervalMinutes: 30, desktop: false,
      targets: [{ id, connectionVersion }] })
    const plan = (await window.servers.watchSnapshot()).plans.find(row => row.id === planId)
    await window.servers.enableWatch({ id: plan.id, revision: plan.revision, enabled: false })
    return [id, planId]
  })
  assert.ok(previousId)
  console.log('Saved synthetic server in isolated profile with ' + installed.version)
})

await run(newPath, async (page, app, installed) => {
  assert.equal(installed.name, 'NodeTern')
  assert.equal(resolve(installed.session), profile)
  assert.equal(await page.title(), 'NodeTern · 巡燕')
  assert.equal(await page.locator('.brand strong').innerText(), 'NodeTern')
  assert.equal((await page.locator('.brand .brand-cn').textContent()).trim(), '巡燕')
  assert.equal(await page.locator('.brand-logo').evaluate(img => img.complete && img.naturalWidth > 0), true)
  const servers = await page.evaluate(async () => (await window.servers.load()).servers)
  assert.equal(servers.length, 1)
  assert.equal(servers[0].id, previousId)
  assert.equal(servers[0].name, '北区测试节点')
  const { watch, settings } = await page.evaluate(async () => ({
    watch: await window.servers.watchSnapshot(), settings: await window.servers.updateSnapshot()
  }))
  assert.equal(watch.plans.length, 1)
  assert.equal(watch.plans[0].id, previousPlan)
  assert.equal(watch.plans[0].enabled, false)
  assert.equal(watch.plans[0].targets[0].id, previousId)
  assert.equal(watch.plans[0].targets[0].connectionVersion, servers[0].connectionVersion)
  assert.equal(watch.plans[0].lastAt || 0, 0)
  assert.equal(watch.running.length, 0)
  assert.equal(settings.channel, 'stable')
  assert.equal(settings.autoCheck, false)
  for (const width of [1360, 880]) {
    await app.evaluate(({ BrowserWindow }, size) => {
      const w = BrowserWindow.getAllWindows()[0]
      w.webContents.setBackgroundThrottling(false)
      w.setContentSize(size, 820)
      w.webContents.setZoomFactor(1)
    }, width)
    await page.waitForFunction(size => window.innerWidth === size, width)
    await page.getByRole('button',{name:'运维首页',exact:true}).click()
    const home=page.locator('.ops-home')
    await home.getByText('计划已暂停',{exact:true}).waitFor()
    assert.equal(await home.locator('.host-row').count(),1)
    assert.equal(await home.locator('.host-row').first().getAttribute('data-bucket'),'review')
    assert.equal(await home.evaluate(el=>el.scrollWidth<=el.clientWidth+1),true)
    assert.equal(await page.locator('.brand .brand-cn').isVisible(), true)
    const geometry = await page.locator('.app-header').evaluate(el => {
      const box = selector => el.querySelector(selector).getBoundingClientRect()
      return { fits: el.scrollWidth <= el.clientWidth, gap: box('.header-actions').left - box('.brand').right }
    })
    assert.ok(geometry.fits && geometry.gap > 0, JSON.stringify(geometry))
    const frame = await app.evaluate(async ({ BrowserWindow }) => {
      const contents = BrowserWindow.getAllWindows()[0].webContents
      await contents.executeJavaScript('document.fonts.ready.then(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(() => done(true)))))')
      return (await contents.capturePage(undefined, { stayHidden: true })).toPNG().toString('base64')
    })
    const png = Buffer.from(frame, 'base64')
    assert.equal(png.readUInt32BE(16), width)
    await writeFile(join(profile, 'workbench-' + width + '.png'), png)
  }
  await page.getByRole('button', { name: '运行时设置', exact: true }).click()
  await page.getByText('NodeTern 巡燕 · ' + installed.version, { exact: false }).waitFor()
  console.log('PASS: NodeTern ' + installed.version + ' retained server identity and rendered both window sizes')
})
console.log('QA profile: ' + profile)
