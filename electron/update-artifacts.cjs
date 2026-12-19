const { createHash } = require('node:crypto')
const { lstat } = require('node:fs/promises')
const { createReadStream } = require('node:fs')
const { basename, isAbsolute, extname } = require('node:path')
const { valid, prerelease, gt, rcompare } = require('semver')

const RELEASES = 'https://github.com/CrxzyChen/serverloom/releases'
const API = 'https://api.github.com/repos/CrxzyChen/serverloom/releases?per_page=100'

function eligible(version, current, channel) {
  if (!version || valid(version) !== version || !valid(current) || !gt(version, current)) return false
  if (!['stable', 'beta', 'alpha'].includes(channel)) return false
  const stage = prerelease(version)?.[0]
  return stage === undefined || stage === 'beta' && channel !== 'stable' || stage === 'alpha' && channel === 'alpha'
}

// Both the release verifier and the installed client expect a single offline x64 setup.
function checkManifest(info, version, installer, size, sha512) {
  if (info?.version !== version || info.tag != null && info.tag !== 'v' + version) throw Error('Manifest version mismatch')
  if (!Array.isArray(info.files) || info.files.length !== 1 || info.packages != null ||
      info.files[0]?.url !== installer || info.path !== installer) throw Error('Unexpected update payload')
  if (!Number.isSafeInteger(size) || size <= 0 || info.files[0].size !== size ||
      typeof sha512 !== 'string' || sha512.length !== 88 || Buffer.from(sha512, 'base64').length !== 64 ||
      Buffer.from(sha512, 'base64').toString('base64') !== sha512 ||
      info.files[0].sha512 !== sha512 || info.sha512 !== sha512) throw Error('Manifest integrity mismatch')
}

function installedArtifact(info) {
  const name = 'NodeTern-Setup-' + info.version + '-x64.exe'
  const size = info.files?.[0]?.size
  checkManifest(info, info.version, name, size, info.sha512)
  return { name, size, sha512: info.sha512 }
}

// Recheck cached bytes, including after waiting for ongoing jobs. The updater
// may reuse a download from this process by path without hashing it again.
async function verifyInstaller(path, artifact, signal) {
  if (!path || !isAbsolute(path) || basename(path) !== artifact.name) throw Error('Unexpected installer')
  const stat = await lstat(path)
  if (!stat.isFile() || stat.size !== artifact.size) throw Error('Unexpected size')
  const hash = createHash('sha512')
  for await (const block of createReadStream(path, { signal })) hash.update(block)
  if (hash.digest('base64') !== artifact.sha512) throw Error('Installer checksum mismatch')
}

// Only the main process sees the file returned by the native picker. Compare
// the bytes even when the browser has added a suffix to a duplicate filename.
async function verifyPortableFile(path, assets, signal, progress) {
  if (!isAbsolute(path)) throw Error('Expected an absolute path')
  const stat = await lstat(path)
  if (!stat.isFile()) throw Error('Expected a regular file')
  const matches = assets.filter(a => a.sha256 && a.size === stat.size && extname(a.name) === extname(path).toLowerCase())
  if (!matches.length) return null
  const hash = createHash('sha256')
  let read = 0, reported = -1
  for await (const block of createReadStream(path, { signal, end: stat.size })) {
    hash.update(block)
    read += block.length
    const percent = Math.min(99, Math.floor(100 * read / stat.size))
    if (percent !== reported) { reported = percent; progress(percent) }
  }
  if (read !== stat.size) return null
  const digest = hash.digest('hex')
  return matches.find(asset => asset.sha256 === digest)?.name || null
}

async function portableRelease(fetch, current, channel) {
  const response = await fetch(API, { headers: { Accept: 'application/vnd.github+json' },
    credentials: 'omit', redirect: 'error', signal: AbortSignal.timeout(20000) })
  const limit = 4 * 1024 * 1024
  if (!response.ok || !response.body || Number(response.headers.get('content-length')) > limit) {
    await response.body?.cancel()
    throw Error('Release source unavailable')
  }
  const chunks = []
  let total = 0
  for await (const chunk of response.body) {
    total += chunk.byteLength
    if (total > limit) throw Error('Oversized release index')
    chunks.push(chunk)
  }
  const releases = JSON.parse(new TextDecoder('utf8', { fatal: true }).decode(Buffer.concat(chunks)))
  if (!Array.isArray(releases) || releases.length > 100) throw Error('Invalid release index')
  const candidates = []
  for (const release of releases) {
    if (typeof release?.draft !== 'boolean' || typeof release.prerelease !== 'boolean') throw Error('Invalid release entry')
    if (release.draft || typeof release.tag_name !== 'string' || !release.tag_name.startsWith('v')) continue
    const version = release.tag_name.slice(1)
    if (!eligible(version, current, channel) || release.prerelease && !prerelease(version)) continue
    if (!Array.isArray(release.assets)) throw Error('Invalid release assets')
    const assets = []
    for (const name of ['NodeTern-' + version + '-x64.zip', 'NodeTern-Setup-' + version + '-x64.exe']) {
      const matches = release.assets.filter(a => a?.name === name && a.state === 'uploaded')
      if (matches.length !== 1) continue
      const { size, digest, browser_download_url: url } = matches[0]
      if (!Number.isSafeInteger(size) || size <= 0 || url !== RELEASES + '/download/v' + version + '/' + name) continue
      const sha256 = typeof digest === 'string' && /^sha256:[a-f0-9]{64}$/.test(digest) ? digest.slice(7) : ''
      assets.push({ name, size, sha256 })
    }
    if (assets.length) candidates.push({ version, releaseNotes: release.body, assets })
  }
  return candidates.sort((a, b) => rcompare(a.version, b.version))[0]
}

module.exports = { eligible, checkManifest, installedArtifact, verifyInstaller, verifyPortableFile, portableRelease, RELEASES }
