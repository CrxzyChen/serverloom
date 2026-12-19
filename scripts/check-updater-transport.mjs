import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises'
import { resolve, join } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts', { recursive: true })
const data = await mkdtemp(resolve('artifacts/update-transport-'))
const packaged = process.argv.includes('--packaged')
await writeFile(join(data, 'package.json'), JSON.stringify({
  name: 'serverloom-update-test', version: '0.11.0-beta.7', main: 'main.cjs'
}))
await writeFile(join(data, 'main.cjs'), `
const { app, BrowserWindow } = require('electron')
app.setPath('userData', __dirname)
app.whenReady().then(() => new BrowserWindow({ show:false }).loadURL('about:blank'))
`)
const desktop = await electron.launch({ args: [data] })
try {
  const result = await desktop.evaluate(async ({ app, autoUpdater }, { root, packaged }) => {
    const require = process.getBuiltinModule('module').createRequire(root + '/package.json')
    const { NsisUpdater } = require('electron-updater')
    const { Updates } = require('./electron/updates.cjs')
    const { createServer } = require('node:http')
    const fs = require('node:fs/promises'), { createReadStream } = require('node:fs')
    const path = require('node:path'), assert = require('node:assert/strict')
    const dir = path.join(root, 'release-update')
    const payload = Buffer.alloc(1024 * 256, 42)
    const version = packaged ? require('./package.json').version : '0.11.0-beta.8'
    const channel = require('semver').prerelease(version)?.[0] || 'stable'
    const manifestName = (channel === 'stable' ? 'latest' : channel) + '.yml'
    const info = packaged
      ? require('js-yaml').load(await fs.readFile(path.join(dir, manifestName), 'utf8'))
      : require('./tests/update-fixtures.cjs').manifest(version, payload)
    assert.equal(info.version, version)
    const file = 'NodeTern-Setup-' + info.version + '-x64.exe'
    assert.equal(info.path, file)
    if (packaged) {
      const { verifyPortableFile } = require('./electron/update-artifacts.cjs')
      const sums = (await fs.readFile(path.join(dir, 'SHA256SUMS.txt'), 'utf8')).split(/\r?\n/)
      for (const name of ['NodeTern-' + info.version + '-x64.zip', file]) {
        const zipped = path.join(dir, name)
        const sha256 = sums.find(line => line.endsWith('  ' + name))?.slice(0, 64)
        const asset = { name, sha256, size: (await fs.stat(zipped)).size }
        assert.equal(await verifyPortableFile(zipped, [asset], undefined, () => {}), name)
      }
    }
    const userData = app.getPath('userData')
    const cache = path.join(userData, 'rehearsal', 'pending', file)
    const config = path.join(userData, 'update-test.yml')
    const phases = []
    let mode = 'cancel', requests = 0, started, installCalls = 0, quitCalls = 0, beforeQuit = false
    let suspended = false, pendingTasks = 1
    const server = createServer((req, res) => {
      const url = req.url.split('?')[0]
      if (url === '/' + manifestName) return res.end(JSON.stringify(info))
      if (url !== '/' + file) { res.writeHead(404); res.end(); return }
      requests++
      if (mode === 'corrupt') { res.end('invalid installer'); return }
      res.writeHead(200, { 'Content-Length': info.files[0].size, 'Content-Type': 'application/octet-stream' })
      if (mode === 'cancel') {
        res.write(payload.subarray(0, 4096))
        started()
        const timeout = setTimeout(() => res.destroy(), 5000)
        res.once('close', () => clearTimeout(timeout))
      } else if (packaged) createReadStream(path.join(dir, file)).pipe(res)
      else res.end(payload)
    })
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
    await fs.writeFile(config, 'provider: generic\nurl: http://127.0.0.1:' + server.address().port + '\nupdaterCacheDirName: rehearsal\n')
    function createUpdater() {
      const updater = new NsisUpdater()
      updater.forceDevUpdateConfig = true
      updater.updateConfigPath = config
      updater.disableDifferentialDownload = true
      // baseCachePath is a getter. Isolate every run, including previously cached downloads.
      Object.defineProperty(updater.app, 'baseCachePath', { value: userData })
      updater.doInstall = () => { installCalls++; return true }
      updater.app.quit = () => { quitCalls++ }
      return updater
    }
    const updates = new Updates({
      version: app.getVersion(), installed: true, createUpdater, emit: state => phases.push(state.phase),
      store: { update: async write => write({}) },
      activity: () => ({ tasks: pendingTasks, operations: 0 }), confirm: async () => true,
      suspend: () => { suspended = true }, resume: () => { suspended = false },
      install: async updater => {
        autoUpdater.once('before-quit-for-update', () => { beforeQuit = true })
        updater.quitAndInstall(false, true)
        await new Promise(resolve => setImmediate(resolve))
      }
    })
    try {
      await updates.settings({ channel, autoCheck: false })
      assert.equal((await updates.check()).phase, 'available')
      const firstChunk = new Promise(resolve => { started = resolve })
      const download = updates.download()
      assert.equal(await Promise.race([firstChunk.then(() => true), download.then(() => false)]), true)
      await updates.cancel()
      assert.equal((await download).phase, 'available')
      assert.ok(phases.includes('canceling'))
      mode = 'corrupt'
      assert.equal((await updates.download()).phase, 'error')
      mode = 'valid'
      assert.equal((await updates.download()).phase, 'ready')
      assert.equal(updates.updater.installerPath, cache)
      assert.equal((await updates.requestInstall()).phase, 'waiting')
      assert.equal(suspended, true)
      // Change only a byte of the private test copy. Keep its size unchanged.
      assert.equal(await fs.realpath(cache), path.join(await fs.realpath(userData), 'rehearsal', 'pending', file))
      const handle = await fs.open(cache, 'r+')
      try {
        const byte = Buffer.alloc(1)
        await handle.read(byte, 0, 1, 64)
        byte[0] ^= 1
        await handle.write(byte, 0, 1, 64)
      } finally { await handle.close() }
      pendingTasks = 0
      await updates.tryInstall()
      assert.equal(updates.state.phase, 'error')
      assert.equal(suspended, false)
      assert.equal(installCalls, 0)
      assert.equal((await updates.check()).phase, 'available')
      assert.equal((await updates.download()).phase, 'ready')
      assert.equal(requests, 4)
      await updates.requestInstall()
      return { installCalls, quitCalls, beforeQuit, version: info.version, bytes: info.files[0].size }
    } finally {
      updates.dispose()
      server.closeAllConnections()
      await new Promise(resolve => server.close(resolve))
    }
  }, { root: process.cwd(), packaged })
  assert.equal(result.installCalls, 1)
  assert.equal(result.quitCalls, 1)
  assert.equal(result.beforeQuit, true)
  console.log('PASS real updater HTTP cancellation, checksum failure, retry, changed cache rejection, fresh download and simulated installer', result)
} finally { await desktop.close() }
