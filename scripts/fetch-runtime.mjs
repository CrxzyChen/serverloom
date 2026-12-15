import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { createWriteStream } from 'node:fs'
import { mkdir, mkdtemp, rename, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { pipeline } from 'node:stream/promises'
import runtime from './codex-runtime.cjs'

const { tag, asset, manifest, fileDigest, verifyRuntime } = runtime
if (process.platform !== manifest.platform || process.arch !== manifest.arch) {
  throw new Error('Bundled desktop runtime currently targets Windows x64')
}
const cache = resolve('artifacts/public-runtime', tag)
const archive = join(cache, asset)
const target = resolve('resources/runtime')

async function fetchArchive() {
  await mkdir(cache, { recursive: true })
  try {
    if (await fileDigest(archive) !== manifest.archiveSha256) throw new Error('Cached runtime archive checksum mismatch')
    return
  } catch (error) {
    if (error.code !== 'ENOENT') throw error
  }

  console.log('Downloading public Codex ' + tag)
  const response = await fetch(manifest.source)
  if (!response.ok) throw new Error('Download failed: ' + response.status)
  const partial = join(cache, asset + '.' + randomUUID() + '.part')
  await pipeline(response.body, createWriteStream(partial, { flags: 'wx' }))
  if (await fileDigest(partial) !== manifest.archiveSha256) throw new Error('Downloaded runtime archive checksum mismatch')
  await rename(partial, archive)
}

async function install() {
  await fetchArchive()
  const stage = await mkdtemp(join(cache, 'install-'))
  const files = Object.keys(manifest.files)
  const entries = files.map(name => (name === 'codex.exe' || name === 'codex-code-mode-host.exe' ? 'bin/' : 'codex-resources/') + name)
  execFileSync('tar', ['-xzf', archive, '-C', stage, '--strip-components', '1', ...entries], { windowsHide: true })
  await writeFile(join(stage, 'manifest.json'), JSON.stringify(manifest, null, 2) + '\n')

  // Check the entire set before running the new CLI or replacing any installed files.
  await verifyRuntime(stage)
  const version = execFileSync(join(stage, 'codex.exe'), ['--version'], { encoding: 'utf8', windowsHide: true }).trim()
  if (version !== manifest.version) throw new Error('Unexpected runtime version: ' + version)
  await mkdir(target, { recursive: true })
  for (const name of [...files, 'manifest.json']) await rename(join(stage, name), join(target, name))
  await verifyRuntime(target)
}

try {
  await verifyRuntime(target)
} catch {
  await install()
}
console.log('Verified public ' + manifest.version)
