// Development build only. Uses synthetic hosts; never observes, sends or saves a private key.
import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp } from 'node:fs/promises'
import { resolve, join } from 'node:path'
import assert from 'node:assert/strict'
import { Store } from '../electron/store.cjs'

await mkdir('artifacts', { recursive: true })
const data = await mkdtemp(resolve('artifacts/lan-'))
const store = new Store(join(data, 'servers.json'))
for (const name of ['edge', 'db', 'agent']) {
  await store.saveServer({
    name, host: name + '.invalid', user: 'demo',
    authType: name === 'agent' ? 'sshAgent' : 'privateKey',
    privateKeyPath: name === 'agent' ? '' : join(data, 'deliberately-absent'),
  })
}
const app = await electron.launch({ args: ['.'], env: { ...process.env, SERVERS_TEST_DATA: data, SERVERS_DEV: '0' } })
try {
  const page = await app.firstWindow()
  const errors = []
  page.on('pageerror', e => errors.push(e.message))
  const dialog = page.locator('.migration-dialog')
  const open = () => page.locator('.asset-bottom').getByRole('button', { name: '迁移到我的设备', exact: true }).click()
  const button = name => dialog.getByRole('button', { name, exact: true })
  const keys = dialog.locator('input[aria-describedby="migration-keys-hint"]')
  const fields = dialog.locator('.migration-targets input')
  await open()
  assert.ok(!await keys.isChecked())
  await dialog.getByLabel('加密口令', { exact: true }).fill('test-phrase-for-files-only')
  await button('扫码迁移到手机').click()
  assert.equal(await dialog.locator('input[type=password]').count(), 0)
  await keys.check()
  await fields.nth(0).uncheck()
  await fields.nth(1).uncheck()
  assert.ok(await keys.isDisabled() && !await keys.isChecked())
  await button('清空选择').click()
  assert.ok(await button('生成二维码').isDisabled())
  await button('全选').click()
  await fields.nth(2).uncheck()
  await keys.check()
  assert.match(await dialog.locator('#migration-keys-hint').innerText(), /2 台/)
  await button('加密连接包').click()
  assert.equal(await dialog.getByLabel('加密口令', { exact: true }).inputValue(), '')
  await button('扫码迁移到手机').click()
  const addresses = await page.evaluate(async () => (await window.servers.lanInterfaces()).length)
  if (!addresses) {
    await dialog.getByText(/没有找到可用的局域网/).waitFor()
    assert.ok(await button('生成二维码').isDisabled())
    await button('取消').click()
  } else {
    const generate = async () => {
      await button('生成二维码').click()
      await dialog.locator('.lan-qr').waitFor()
      assert.ok(await dialog.locator('.lan-qr').evaluate(async img => {
        await img.decode()
        return img.naturalWidth >= 200 && img.src.startsWith('data:image/svg+xml;base64,')
      }))
      assert.equal(await dialog.locator('input[type=password]:visible').count(), 0)
      assert.equal(await button('确认发送').count(), 0)
    }
    await generate()
    await page.keyboard.press('Escape')
    await dialog.waitFor({ state: 'hidden' })
    await open()
    assert.ok(!await keys.isChecked())
    await button('扫码迁移到手机').click()
    await generate()
    await button('取消迁移').click()
  }
  assert.deepEqual(errors, [])
  assert.equal((await store.read()).history.filter(row => row.title === '手机已接收加密连接包').length, 0)
  console.log('PASS migration selection, file fallback, credentials off by default, ' +
    (addresses ? 'local QR, cancellation and restart' : 'offline mode'))
} finally {
  await app.close()
}
