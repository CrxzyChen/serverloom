const { gunzipSync } = require('node:zlib')
const { prerelease } = require('semver')
const { checkManifest } = require('../electron/update-artifacts.cjs')

function manifests(version, names) {
  const channel = prerelease(version)?.[0] || 'latest'
  const expected = [...new Set(['latest.yml', channel + '.yml'])]
  const found = names.filter(name => name.endsWith('.yml') && !name.startsWith('builder-'))
  if (found.length !== expected.length || expected.some(name => !found.includes(name))) {
    throw Error('Missing or unexpected release channel metadata')
  }
  return expected
}

function checkBlockmap(bytes, installerSize) {
  const map = JSON.parse(gunzipSync(bytes, { maxOutputLength: 16 * 1024 * 1024 }))
  const entry = map?.files?.[0]
  if (map?.version !== '2' || !Array.isArray(map.files) || map.files.length !== 1 ||
      entry?.name !== 'file' || entry.offset !== 0 || !Array.isArray(entry.sizes) ||
      !Array.isArray(entry.checksums) || !entry.sizes.length || entry.sizes.length !== entry.checksums.length ||
      entry.sizes.some(size => !Number.isSafeInteger(size) || size <= 0 || size > installerSize) ||
      entry.sizes.reduce((total, size) => total + size, 0) !== installerSize ||
      entry.checksums.some(sum => typeof sum !== 'string' || !/^[a-zA-Z0-9+/]{24}$/.test(sum))) {
    throw Error('Invalid differential block map or installer size')
  }
}

module.exports = { manifests, checkManifest, checkBlockmap }
