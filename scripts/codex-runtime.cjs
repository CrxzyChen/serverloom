const { createHash } = require('node:crypto')
const { createReadStream } = require('node:fs')
const { readFile } = require('node:fs/promises')
const { join } = require('node:path')

// Pin the archive and its four Windows x64 executables to the SHA-256
// digests published in the corresponding openai/codex GitHub release.
const version = '0.177.4'
const tag = `rust-v${version}`
const asset = 'codex-package-x86_64-pc-windows-msvc.tar.gz'
const manifest = Object.freeze({
  platform: 'win32',
  arch: 'x64',
  version: `codex-cli ${version}`,
  source: `https://github.com/openai/codex/releases/download/${tag}/${asset}`,
  archiveSha256: '16e5d6075f1df947e1df994eef322f18b5fadba095ea61ad60b70d4553c8526a',
  files: Object.freeze({
    'codex.exe': 'a7e945068d6eee4c2f6ffbaf0e7532fb1f2fbee787f87c967c0303d81a19b03b',
    'codex-code-mode-host.exe': '62e3c8308cdfdb0bfe300108b10ca33fbd8ca1dc9bd6bf8c9d408501f1a85be6',
    'codex-command-runner.exe': 'b5933ab6a17e6226f36ad45631aa387ae6951d0935a2ab1eeb94f05d23b08a8b',
    'codex-windows-sandbox-setup.exe': 'f136a2e50461c972a9fd5547aa9a29e5387db9657a4f7088acec691ff3c6a123'
  })
})

async function fileDigest(path) {
  const hash = createHash('sha256')
  for await (const chunk of createReadStream(path)) hash.update(chunk)
  return hash.digest('hex')
}

function checkManifest(candidate) {
  for (const key of ['platform', 'arch', 'version', 'source', 'archiveSha256']) {
    if (candidate?.[key] !== manifest[key]) throw new Error(`Unexpected public Codex ${key}. Run npm run runtime:fetch`)
  }
  const names = Object.keys(manifest.files)
  if (Object.keys(candidate.files || {}).length !== names.length ||
      names.some(name => candidate.files[name] !== manifest.files[name])) {
    throw new Error('Unexpected public Codex executable list or digests. Run npm run runtime:fetch')
  }
}

async function verifyRuntime(directory) {
  checkManifest(JSON.parse(await readFile(join(directory, 'manifest.json'), 'utf8')))
  for (const [name, digest] of Object.entries(manifest.files)) {
    if (await fileDigest(join(directory, name)) !== digest) throw new Error(`Runtime checksum mismatch: ${name}`)
  }
}

module.exports = { version, tag, asset, manifest, fileDigest, checkManifest, verifyRuntime }
