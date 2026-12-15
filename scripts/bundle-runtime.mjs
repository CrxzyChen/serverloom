import { copyFile, mkdir, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import runtime from './codex-runtime.cjs'
import { execFileSync } from 'node:child_process'
const source = process.argv[2]
if (!source) throw new Error('Usage: npm run runtime:bundle -- <directory containing codex-rs binaries>')
if (process.platform !== 'win32') throw new Error('This initial runtime bundler targets Windows; add platform-specific artifacts for other targets.')
const target = resolve('resources/runtime')
await mkdir(target, { recursive: true })
const files = Object.keys(runtime.manifest.files)
const manifest = { platform: process.platform, arch: process.arch, version: execFileSync(join(resolve(source), 'codex.exe'), ['--version'], { encoding: 'utf8', windowsHide: true }).trim(), files: {} }
for (const file of files) {
  manifest.files[file] = await runtime.fileDigest(join(resolve(source), file))
  await copyFile(join(resolve(source), file), join(target, file))
}
await writeFile(join(target, 'manifest.json'), JSON.stringify(manifest, null, 2))
console.log(`Bundled ${manifest.version} (${manifest.platform}/${manifest.arch})`)
