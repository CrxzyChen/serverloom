// Final local bundle. Run after the platform-specific signature and archive
// checks. Only --create writes a new SHA256SUMS.txt, never replacing one.
const { readFile, writeFile, readdir, lstat } = require('node:fs/promises')
const { createReadStream } = require('node:fs')
const { join, resolve } = require('node:path')
const { createHash } = require('node:crypto')
const { prerelease } = require('semver')
const { manifests, checkManifest, checkBlockmap } = require('./release-integrity.cjs')
const yaml = require('js-yaml')

function checkSums(text, expected, hashes, prefix = '') {
  const missing = new Set(expected)
  for (const line of text.replace(/\r?\n$/, '').split(/\r?\n/)) {
    const match = /^([a-f0-9]{64})  (.+)$/.exec(line)
    if (!match || !missing.delete(match[2])) throw Error('Malformed, duplicate or unexpected checksum entry')
    if (hashes.get(prefix + match[2]) !== match[1]) throw Error('Checksum mismatch: ' + prefix + match[2])
  }
  if (missing.size) throw Error('Missing checksums: ' + [...missing].join(', '))
}

async function inventory(root, names, create) {
  const files = new Set(names)
  if (!create) files.add('SHA256SUMS.txt')
  for (const prefix of ['', 'Windows/', 'Android/', 'Android/images/']) {
    for (const entry of await readdir(join(root, prefix), { withFileTypes: true })) {
      const file = prefix + entry.name
      if (entry.isDirectory() && ['Windows', 'Android', 'Android/images'].includes(file)) continue
      if (!entry.isFile() || !files.delete(file)) throw Error('Unexpected delivery entry: ' + file)
    }
  }
  if (files.size) throw Error('Missing delivery files: ' + [...files].join(', '))
}

async function checkDelivery(directory, create = false) {
  const root = resolve(directory)
  if (!(await lstat(root)).isDirectory()) throw Error('Expected a delivery directory')
  const version = require('../package.json').version
  const source = await readFile(join(__dirname, '../android/app/build.gradle'), 'utf8')
  const phone = /versionName\s+'([0-9]+\.[0-9]+\.[0-9]+(?:-beta\.[0-9]+)?)'/.exec(source)?.[1]
  if (!phone) throw Error('Missing Android version')
  const setup = 'NodeTern-Setup-' + version + '-x64.exe'
  const channel = prerelease(version)?.[0] || 'latest'
  const metadata = [...new Set(['latest.yml', channel + '.yml'])]
  const windows = [setup, setup + '.blockmap', 'NodeTern-' + version + '-x64.zip', ...metadata]
  const stem = 'NodeTern-Android-' + phone
  const kit = stem + '-kit.zip', universal = stem + '.apk', arm = stem + '-arm64.apk'
  const guide = await readFile(join(__dirname, '../docs/android-' + (phone.split('-')[1] || phone) + '.md'), 'utf8')
  const images = [...new Set(guide.match(/images\/[a-z0-9-]+\.png/g) || [])]
  const android = [universal, 'NodeTern-Relay.exe', 'THIRD-PARTY-NOTICES.txt', 'LICENSE', 'README.md', ...images]
  const sidecars = [universal, arm, kit]
  const names = [
    'README.md',
    ...[...windows, 'SHA256SUMS.txt', '更新说明.md'].map(file => 'Windows/' + file),
    ...[...android, 'SHA256SUMS.txt', arm, kit, ...sidecars.map(file => file + '.sha256')].map(file => 'Android/' + file)
  ].sort()
  await inventory(root, names, create)
  const text = file => readFile(join(root, file), 'utf8')
  if (await text('Android/README.md') !== guide) throw Error('Outdated Android guide')
  const summary = await text('README.md')
  if (![version, phone, setup, universal, kit, arm].every(label => summary.includes(label))) {
    throw Error('Outdated delivery notes')
  }
  const hashes = new Map()
  const setupDigest = createHash('sha512')
  let size = 0
  for (const file of names) {
    const sum = createHash('sha256')
    for await (const chunk of createReadStream(join(root, file))) {
      sum.update(chunk)
      if (file === 'Windows/' + setup) { setupDigest.update(chunk); size += chunk.length }
    }
    hashes.set(file, sum.digest('hex'))
  }
  checkSums(await text('Windows/SHA256SUMS.txt'), windows, hashes, 'Windows/')
  checkSums(await text('Android/SHA256SUMS.txt'), android, hashes, 'Android/')
  for (const file of sidecars) checkSums(await text('Android/' + file + '.sha256'), [file], hashes, 'Android/')
  const sha512 = setupDigest.digest('base64')
  for (const name of manifests(version, windows)) {
    checkManifest(yaml.load(await text('Windows/' + name)), version, setup, size, sha512)
  }
  checkBlockmap(await readFile(join(root, 'Windows', setup + '.blockmap')), size)
  if (create) {
    const data = names.map(name => hashes.get(name) + '  ' + name).join('\n') + '\n'
    await writeFile(join(root, 'SHA256SUMS.txt'), data, { flag: 'wx' })
  }
  checkSums(await text('SHA256SUMS.txt'), names, hashes)
  return { desktop: version, android: phone, verified: names.length }
}

if (require.main === module) {
  const [dir, option, ...more] = process.argv.slice(2)
  if (!dir || (option && option !== '--create') || more.length) throw Error('Usage: node scripts/check-delivery.cjs <directory> [--create]')
  checkDelivery(dir, option === '--create').then(result => console.log('Verified delivery', result)).catch(error => {
    console.error(error.message)
    process.exitCode = 1
  })
}
module.exports = { checkDelivery, checkSums, inventory }
