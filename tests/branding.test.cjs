const { test } = require('node:test')
const assert = require('node:assert/strict')
const { readFileSync, mkdtempSync, writeFileSync } = require('node:fs')
const { tmpdir } = require('node:os')
const { join, resolve } = require('node:path')
const { master, sizes, artwork, brandingFiles } = require('../scripts/branding.cjs')
const { installedDesktop, configureProfile, appId, migrateLoginItem } = require('../electron/identity.cjs')
const pkg = require('../package.json')

const source = file => readFileSync(resolve(__dirname, '..', file), 'utf8').replaceAll('\r\n', '\n')
const svg = source(master)

test('display names and package names can change without replacing either app identity', () => {
  assert.equal(pkg.productName, 'NodeTern')
  assert.equal(pkg.build.productName, pkg.productName)
  assert.equal(pkg.name, 'serverloom')
  assert.equal(pkg.build.appId, 'dev.serverloom.desktop')
  assert.equal(pkg.build.appId, appId)
  assert.equal(pkg.build.nsis.deleteAppDataOnUninstall, false)
  assert.match(pkg.build.nsis.artifactName, /^\$\{productName\}-Setup-/)
  assert.match(source('android/app/build.gradle'), /applicationId 'dev\.serverloom\.android'/)
  assert.match(source('android/app/src/main/res/values/values.xml'), /name="app_name">NodeTern</)
  assert.match(source('android/app/src/main/res/values-zh/strings.xml'), /name="app_name">巡燕</)
  assert.match(source('android/app/src/main/res/values-b+zh+Hant/strings.xml'), /name="app_name">巡燕</)
  assert.match(source('index.html'), /<title>NodeTern · 巡燕<\/title>/)
})

test('Veil desktop and native Android assets match the vector master and adaptive layers', () => {
  const files = brandingFiles(svg)
  for (const [file, expected] of files) {
    assert.equal(source(file), expected, 'Regenerate with npm run brand:render — ' + file)
  }
  const { wing, silhouette } = artwork(svg)
  assert.ok(source('src/style.css').includes('--brand-wing:' + wing.color + ';'))
  assert.match(source('src/veil/desktop.css'), /var\(--brand-wing\)/)
  assert.match(source('src/veil/theme.css'), /--accent:\s*var\(--v-link\)/)
  const compose = source('android/app/src/main/java/dev/serverloom/android/PhoneDesign.kt')
  assert.match(compose, /VeilTheme\("node",\s*dark,/)
  assert.match(compose, /val Accent: Color\s+@Composable get\(\) = LocalVeil\.current\.colors\.link/)
  const res = 'android/app/src/main/res/'
  const adaptive = files.get(res + 'drawable/ic_nodetern_foreground.xml')
  assert.match(adaptive, /@drawable\/veil_tern/)
  const inset = Number(adaptive.match(/android:inset="([\d.]+)%"/)[1]) / 100
  assert.equal(inset, 0.2)
  for (const directory of ['drawable-xxxhdpi', 'drawable-night-xxxhdpi']) {
    for (const [name, size] of [['glass', 432], ['tern', Math.round(432 * (1 - 2 * inset))]]) {
      const png = readFileSync(resolve(__dirname, '..', res, directory, 'veil_' + name + '.png'))
      assert.equal(png.readUInt32BE(16), size)
      assert.equal(png.readUInt32BE(20), size)
    }
  }
  assert.match(files.get(res + 'values/brand.xml'), /@drawable\/veil_glass/)
  const mono = files.get(res + 'drawable/ic_nodetern_mono.xml')
  const scale = Number(mono.match(/android:scaleX="([0-9.]+)"/)[1])
  // All control points are inside the adaptive icon safe circle. The convex
  // hull property keeps the entire Bézier curve inside it, including the tips.
  const points = silhouette.match(/[\d.]+/g).map(Number)
  for (let i = 0; i < points.length; i += 2) {
    const radius = Math.hypot(points[i] - 64, points[i + 1] - 64) * scale * 108 / 128
    assert.ok(radius <= 33, 'adaptive mask clips the mark')
  }
  // Check the colored wing too, including the optical offset in the Veil master.
  const outline = wing.d.match(/[\d.]+/g).map(Number)
  for (let i = 0; i < outline.length; i += 2) {
    const x = (outline[i] - 64) * 1.01 + 1.25
    const y = (outline[i + 1] - 64) * 1.01 + 2.75
    assert.ok(Math.hypot(x, y) * 0.955 * 72 / 128 <= 33, 'adaptive mask clips a wing tip')
  }
  assert.match(files.get(res + 'mipmap-anydpi/ic_launcher.xml'), /<monochrome /)
  assert.equal(files.get(res + 'mipmap-anydpi-v33/ic_launcher.xml'), files.get(res + 'mipmap-anydpi/ic_launcher.xml'))
  assert.equal(files.get(res + 'drawable/ic_event.xml').match(/<path /g).length, 1)
})

test('Windows ICO contains a complete PNG at each taskbar and launcher size', () => {
  const ico = readFileSync(resolve(__dirname, '../resources/branding/servers.ico'))
  assert.equal(ico.readUInt16LE(2), 1)
  assert.equal(ico.readUInt16LE(4), sizes.length)
  let offset = 6 + sizes.length * 16
  for (const [index, size] of sizes.entries()) {
    const entry = 6 + index * 16
    assert.equal(ico[entry] || 256, size)
    assert.equal(ico[entry + 1] || 256, size)
    assert.equal(ico.readUInt32LE(entry + 12), offset)
    assert.equal(ico.toString('hex', offset, offset + 8), '89504e470d0a1a0a')
    assert.equal(ico.readUInt32BE(offset + 16), size)
    assert.equal(ico.readUInt32BE(offset + 20), size)
    offset += ico.readUInt32LE(entry + 8)
  }
  assert.equal(offset, ico.length)
})

test('profile stays on the existing ledger, with explicit prod and dev test isolation', () => {
  const root = mkdtempSync(join(tmpdir(), 'nodetern-profile-'))
  let override = ''
  const paths = {}
  const app = {
    isPackaged: true,
    commandLine: { getSwitchValue: name => name === 'user-data-dir' ? override : '' },
    getPath: name => { assert.equal(name, 'appData'); return root },
    setPath: (name, value) => { paths[name] = value }
  }
  const env = { SERVERS_TEST_DATA: join(root, 'dev') }
  configureProfile(app, env)
  assert.deepEqual(paths, { userData: join(root, 'serverloom'), sessionData: join(root, 'serverloom') })
  override = join(root, 'isolated')
  configureProfile(app, env)
  assert.deepEqual(paths, { userData: override, sessionData: override })
  app.isPackaged = false
  configureProfile(app, env)
  assert.deepEqual(paths, { userData: env.SERVERS_TEST_DATA, sessionData: env.SERVERS_TEST_DATA })
})

test('updater recognizes either installed desktop and excludes portable builds', () => {
  for (const name of ['ServerLoom', 'NodeTern']) {
    const root = mkdtempSync(join(tmpdir(), 'nodetern-install-'))
    const app = { isPackaged: true, getPath: () => join(root, 'NodeTern.exe') }
    assert.equal(installedDesktop(app, 'win32'), false)
    writeFileSync(join(root, 'Uninstall ' + name + '.exe'), '')
    assert.equal(installedDesktop(app, 'win32'), true)
    assert.equal(installedDesktop(app, 'linux'), false)
    app.isPackaged = false
    assert.equal(installedDesktop(app, 'win32'), false)
  }
})

test('only a matching enabled startup entry is eligible for a Windows rename', () => {
  const changes = []
  const entry = { name: appId, scope: 'user', enabled: true, path: join('example', 'ServerLoom.exe'), args: ['--hidden'] }
  const app = {
    isPackaged: true,
    getPath: () => join('example', 'NodeTern.exe'),
    commandLine: { hasSwitch: () => false },
    getLoginItemSettings: ({ path }) => ({ openAtLogin: path === entry.path, launchItems: [entry] }),
    setLoginItemSettings: value => changes.push(value)
  }
  const prefs = { loginStartup: true, startHidden: true }
  migrateLoginItem(app, { ...prefs, loginStartup: false })
  migrateLoginItem(app, { ...prefs, startHidden: false })
  migrateLoginItem({ ...app, commandLine: { hasSwitch: () => true } }, prefs)
  for (const override of [{ enabled: false }, { scope: 'machine' }, { name: 'other' }, { path: 'other' }, { args: ['--other'] }]) {
    migrateLoginItem({ ...app, getLoginItemSettings: () => ({ openAtLogin: true, launchItems: [{ ...entry, ...override }] }) }, prefs)
  }
  assert.equal(changes.length, 0)
  migrateLoginItem(app, prefs)
  assert.deepEqual(changes, [{ name: appId, openAtLogin: true, args: ['--hidden'] }])
})
