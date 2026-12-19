const { prerelease } = require('semver')
const { createHash } = require('node:crypto')
const { RELEASES } = require('../electron/updates.cjs')

function manifest(version, data = Buffer.from('NodeTern setup test')) {
  const path = 'NodeTern-Setup-' + version + '-x64.exe'
  const sha512 = createHash('sha512').update(data).digest('base64')
  return { version, path, sha512, files: [{ url: path, size: data.length, sha512 }] }
}

function release(version, body = 'fixture') {
  const name = 'NodeTern-' + version + '-x64.zip'
  const asset = { name, size: 200, digest: 'sha256:' + 'a'.repeat(64), state: 'uploaded',
    browser_download_url: RELEASES + '/download/v' + version + '/' + name }
  return { tag_name: 'v' + version, draft: false, prerelease: !!prerelease(version), body, assets: [asset] }
}

module.exports = { manifest, release }
