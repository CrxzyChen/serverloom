const { test } = require('node:test')
const assert = require('node:assert/strict')
const { mkdir, mkdtemp, readFile, writeFile } = require('node:fs/promises')
const { join, resolve } = require('node:path')
const { version, tag, asset, manifest, checkManifest, verifyRuntime } = require('../scripts/codex-runtime.cjs')

test('the public runtime pin and developer documentation describe the same stable release', async () => {
  assert.match(version, /^\d+\.\d+\.\d+$/)
  assert.equal(manifest.version, 'codex-cli ' + version)
  assert.equal(manifest.source, 'https://github.com/openai/codex/releases/download/rust-v' + version + '/' + asset)
  for (const digest of [manifest.archiveSha256, ...Object.values(manifest.files)]) assert.match(digest, /^[a-f\d]{64}$/)

  const readme = await readFile(resolve(__dirname, '../README.md'), 'utf8')
  const release = await readFile(resolve(__dirname, '../docs/alpha-release.md'), 'utf8')
  for (const doc of [readme, release]) assert.ok(doc.includes('https://github.com/openai/codex/releases/tag/' + tag))
  assert.ok(release.includes(asset))
  assert.ok(release.includes(manifest.archiveSha256))
})

test('a release cannot substitute a different Codex build or executable list in its own manifest', () => {
  const installed = structuredClone(manifest)
  assert.doesNotThrow(() => checkManifest(installed))
  for (const key of ['platform', 'arch', 'version', 'source', 'archiveSha256']) {
    assert.throws(() => checkManifest({ ...installed, [key]: 'different' }), new RegExp(key))
  }
  for (const name of Object.keys(installed.files)) {
    const files = { ...installed.files, [name]: '0'.repeat(64) }
    assert.throws(() => checkManifest({ ...installed, files }), /digests/)
  }
  assert.throws(() => checkManifest({ ...installed, files: {} }), /executable list/)
  assert.throws(() => checkManifest({ ...installed, files: { ...installed.files, 'other.exe': '0'.repeat(64) } }), /executable list/)
})

test('matching release metadata cannot hide damaged executable bytes', async () => {
  await mkdir('artifacts', { recursive: true })
  const directory = await mkdtemp(resolve('artifacts/runtime-bundle-test-'))
  await writeFile(join(directory, 'manifest.json'), JSON.stringify(manifest))
  await writeFile(join(directory, 'codex.exe'), 'incomplete test fixture')
  await assert.rejects(verifyRuntime(directory), /Runtime checksum mismatch: codex\.exe/)
})
