const { test } = require('node:test')
const assert = require('node:assert/strict')
const { gzipSync } = require('node:zlib')
const { manifests, checkManifest, checkBlockmap } = require('../scripts/release-integrity.cjs')

const version = '0.11.0-beta.3'
const installer = 'NodeTern-Setup-' + version + '-x64.exe'

test('channel metadata is complete and cannot mix releases', () => {
  assert.deepEqual(manifests(version, ['beta.yml', 'builder-debug.yml', 'latest.yml']), ['latest.yml', 'beta.yml'])
  assert.deepEqual(manifests('1.0.0', ['latest.yml']), ['latest.yml'])
  for (const files of [['beta.yml'], ['latest.yml'], ['alpha.yml', 'beta.yml', 'latest.yml']]) {
    assert.throws(() => manifests(version, files))
  }
  assert.throws(() => manifests('1.0.0', ['latest.yml', 'beta.yml']))
})

test('both updater formats describe exactly the verified installer', () => {
  const entry = { url: installer, size: 42, sha512: Buffer.alloc(64, 7).toString('base64') }
  const check = patch => checkManifest({ version, path: installer, sha512: entry.sha512,
    files: [entry], ...patch }, version, installer, entry.size, entry.sha512)
  check({})
  for (const patch of [{ version: '1.0.0' }, { files: [] }, { files: [entry, entry] },
    { path: 'unrelated.exe' }, { sha512: 'other' }, { files: [{ ...entry, size: 43 }] },
    { files: [{ ...entry, sha512: 'other' }] }, { files: [{ ...entry, url: '../' + installer }] }]) {
    assert.throws(() => check(patch))
  }
})

test('differential map covers the installer with valid block sizes and checksums', () => {
  const entry = { name: 'file', offset: 0, sizes: [10, 12], checksums: ['a'.repeat(24), 'b'.repeat(24)] }
  const check = patch => checkBlockmap(gzipSync(JSON.stringify({ version: '2', files: [{ ...entry, ...patch }] })), 22)
  check({})
  for (const patch of [{ sizes: [10, 10] }, { sizes: [-2, 24] }, { checksums: [] },
    { checksums: ['1', '2'] }, { name: 'other' }, { offset: 1 }]) assert.throws(() => check(patch))
  assert.throws(() => checkBlockmap(Buffer.alloc(0), 22))
})
