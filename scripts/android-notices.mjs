// Generate one offline license inventory for the APK and the optional relay.
import { execFileSync } from 'node:child_process'
import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { join, resolve, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const repo = dirname(dirname(fileURLToPath(import.meta.url)))
const app = resolve(process.argv[2] || join(repo, 'android/app'))
const generated = join(app, 'src/main/assets/generated')
const read = path => readFile(path, 'utf8')
const libraries = (await read(join(app, 'build/reports/mobile-runtime.txt'))).trim().split(/\r?\n/)
if (!libraries.includes('com.google.protobuf:protobuf-java:4.33.6') ||
    libraries.some(s => !/^(?:androidx\.|org\.jetbrains|org\.jspecify|org\.unifiedpush|com\.google\.)/.test(s))) {
  throw Error('Review license assignments for the updated Android dependencies.')
}
const go = (...args) => execFileSync('go', ['-C', join(repo, 'mobilecore'), ...args], {encoding:'utf8'}).trim()
const mit = await read(join(repo, 'node_modules/@xterm/xterm/LICENSE'))
if (!mit.includes('Permission is hereby granted')) throw Error('Review MIT license text')
const core = JSON.parse(await read(join(repo, 'android/codex-runtime.json')))
if (core.version !== '0.177.4') {
  throw Error('Review Android runtime source and notices for the new Codex version.')
}
const lines = [
  'NodeTern Android and optional Windows relay',
  await read(join(repo, 'LICENSE')),
  'OpenAI Codex 0.177.4 · https://github.com/openai/codex/tree/rust-v0.177.4',
  'Android builds by Termux (codex 0.177.4-1 and OpenSSL 4.1.1). NodeTern changed the ELF library names and lookup paths for APK installation.',
  'https://github.com/termux/termux-packages/tree/master/packages/codex',
  await read(join(repo, 'resources/third-party/CODEX-NOTICE.txt')),
  'MIT License for the Ratatui-derived code above',
  mit.slice(mit.indexOf('Permission is hereby granted')),
  'OpenSSL 4.1.1 · Copyright The OpenSSL Project Authors · Apache License 2.0',
  'https://github.com/openssl/openssl/tree/openssl-4.1.1',
  await read(join(repo, 'resources/third-party/CODEX-LICENSE.txt')),
  'Android runtime components (Apache License 2.0 unless noted)',
  ...libraries.map(s => s.startsWith('com.google.protobuf:') ? s + ' (BSD 3-Clause)' : s),
  'AndroidX and Compose © The Android Open Source Project',
  'Kotlin and Kotlinx © JetBrains and contributors',
  'UnifiedPush Android Connector © UnifiedPush contributors',
  'Gson, Guava, Tink and Error Prone © Google and contributors',
  'JSR 305 © University of Maryland. JSpecify © JSpecify contributors.',
  await read(join(repo, 'node_modules/playwright/LICENSE')),
  'Protocol Buffers v33.6 · https://github.com/protocolbuffers/protobuf/blob/v33.6/LICENSE',
  await read(join(repo, 'android/licenses/protobuf-LICENSE.txt')),
  'Go ' + go('env','GOVERSION'), await read(join(go('env','GOROOT'), 'LICENSE'))
]
const modules = new Set(go('list','-deps','-f','{{with .Module}}{{if not .Main}}{{.Path}}{{end}}{{end}}', '.', './cmd/relay').split(/\r?\n/))
modules.add('golang.org/x/mobile')
for (const name of [...modules].sort()) {
  const {Dir, Version} = JSON.parse(go('list','-m','-json',name))
  lines.push(name + ' ' + Version, await read(join(Dir, 'LICENSE')))
}
await mkdir(generated, {recursive:true})
await writeFile(join(generated, 'licenses.txt'), lines.join('\n\n'))
console.log('Prepared notices for %d Android artifacts and %d Go modules.', libraries.length, modules.size)
