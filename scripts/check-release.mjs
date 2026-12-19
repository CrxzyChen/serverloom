import { readFile, readdir, writeFile } from 'node:fs/promises'
import { createHash } from 'node:crypto'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { execFileSync } from 'node:child_process'
import { createReadStream } from 'node:fs'
import { checkBlockmap, checkManifest, manifests } from './release-integrity.cjs'
import yaml from 'js-yaml'

const pkg = JSON.parse(await readFile('package.json', 'utf8'))
const root = pkg.build.directories.output
const files = await readdir(root)
const installer = `${pkg.productName}-Setup-${pkg.version}-x64.exe`
const zip = `${pkg.productName}-${pkg.version}-x64.zip`
const blockmap = installer + '.blockmap'
const metadata = manifests(pkg.version, files)
const sourceFiles = [installer, blockmap, zip, ...metadata]
for (const name of sourceFiles) {
  if (!files.includes(name)) throw Error(`Missing release artifact: ${name}`)
}
if (files.some(name => /\.(exe|blockmap|zip)$/i.test(name) && !sourceFiles.includes(name))) {
  throw Error('Mixed output versions in release directory')
}

const checks = []
let size = 0
const integrity = createHash('sha512')
for (const name of sourceFiles) {
  const hash = createHash('sha256')
  for await (const chunk of createReadStream(join(root, name))) {
    hash.update(chunk)
    if (name === installer) {
      integrity.update(chunk)
      size += chunk.length
    }
  }
  checks.push(`${hash.digest('hex')}  ${name}`)
}
const sha512 = integrity.digest('base64')
for (const name of metadata) {
  const info = yaml.load(await readFile(join(root, name), 'utf8'))
  checkManifest(info, pkg.version, installer, size, sha512)
}
checkBlockmap(await readFile(join(root, blockmap)), size)
execFileSync('pwsh', ['-NoProfile', '-NonInteractive', '-File',
  fileURLToPath(new URL('./check-windows.ps1', import.meta.url)),
  '-Root', root, '-Installer', installer, '-Portable', zip, '-Product', pkg.productName,
  ...(!pkg.version.includes('-') ? ['-RequireSigning'] : [])], { stdio: 'inherit' })
await writeFile(join(root, 'SHA256SUMS.txt'), checks.join('\n') + '\n')
console.log(`Verified ${sourceFiles.length} release assets and generated SHA256SUMS.txt`)
