// Exercise a trusted unpacked build against a new loopback SSH server. Its
// in-memory host only accepts the two bundled status queries for this test.
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdir, mkdtemp, readFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'
import { _electron as electron } from 'playwright'

const [build, output = 'artifacts'] = process.argv.slice(2)
if (!build) throw Error('Expected an unpacked NodeTern executable')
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
  const launch = () => electron.launch({
    executablePath: resolve(build), env,
    args: ['--hidden', '--user-data-dir=' + profile, '--force-device-scale-factor=1']
  })
  app = await launch()
  const installed = await app.evaluate(({ app }) => ({
    data: app.getPath('userData'), version: app.getVersion()
  }))
  assert.equal(resolve(installed.data), profile)
  assert.equal(installed.version, version)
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
  await app.close()
  app = await launch()
  const resumed = await app.firstWindow()
  resumed.setDefaultTimeout(20_000)
  await resumed.locator('.ops-home').getByRole('button',{name:'关注服务',exact:true}).click()
  const board = resumed.locator('.service-board')
  await board.getByRole('button',{name:'待核对 3',exact:true}).waitFor()
  await board.getByRole('button',{name:'刷新关注 · 2 台',exact:true}).click()
  await board.getByText('已查询 2 台',{exact:true}).waitFor()
  const result = await resumed.evaluate(() => window.servers.followedServices())
  assert.equal(result.error,'')
  assert.equal(result.rows.length,3)
  assert.equal(result.rows.filter(r=>r.name==='sync-worker.service' && r.tone==='bad' && r.live).length,2)
  assert.equal(result.rows.find(r=>r.name==='edge-api').history.some(e=>e.text.includes('→')),true)
  assert.equal(new Set(result.rows.map(r=>r.key)).size,2)
  console.log('PASS', version, 'packaged SSH, encrypted selections after restart, 2-host refresh, permissions, skew, missing Docker and 520 units')
} finally {
  try { await app?.close() } finally {
    lines.close()
    if (server.exitCode === null && server.signalCode === null) server.kill()
    await exited
  }
}
