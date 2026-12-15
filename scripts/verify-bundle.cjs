const { readFile } = require('node:fs/promises')
const { resolve, join } = require('node:path')
const { createHash } = require('node:crypto')
const { manifest, verifyRuntime } = require('./codex-runtime.cjs')
async function verifyCollector(root = process.cwd()) {
  const bundle = join(root, 'resources/collector')
  const collector = JSON.parse(await readFile(join(bundle, 'manifest.json'), 'utf8'))
  if (collector.protocol !== 1 || collector.schema !== 2) throw new Error('Build compatible collector resources first: npm run collector:build')
  const version = (await readFile(join(root, 'collector/core.go'), 'utf8')).match(/const Version = "([^"]+)"/)?.[1]
  if (!version || collector.version !== version) throw new Error('Collector version is stale: npm run collector:build')
  const installer = (await readFile(join(root, 'collector/install.sh'), 'utf8')).replace(/\r\n/g, '\n')
  for (const name of ['serverloom-collector-linux-amd64', 'serverloom-collector-linux-arm64', 'install.sh']) {
    const bytes = await readFile(join(bundle, name))
    if (createHash('sha256').update(bytes).digest('hex') !== collector.files[name]) throw new Error(`Collector checksum mismatch: ${name}`)
    if (name === 'install.sh' && (bytes.includes(13) || bytes.toString('utf8') !== installer)) throw new Error('Collector installer is stale or contains CRLF: npm run collector:build')
  }
}
module.exports = async function verify() {
  await verifyCollector()
  if (manifest.platform !== process.platform || manifest.arch !== process.arch) throw new Error('Runtime platform/architecture mismatch')
  await verifyRuntime(resolve('resources/runtime'))
}
module.exports.verifyCollector = verifyCollector
