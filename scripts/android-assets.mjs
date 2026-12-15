// Keep the mobile WebView offline. Use exactly the xterm release pinned by npm.
import { readFile, writeFile, mkdir, copyFile } from 'node:fs/promises'
import { resolve, dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { transformWithEsbuild } from 'vite'

const root = dirname(dirname(fileURLToPath(import.meta.url)))
const target = resolve(process.argv[2] || join(root,'android/app/src/main/assets/generated'))
const vendor = join(root, 'node_modules/@xterm')
const pkg = JSON.parse(await readFile(join(root, 'package.json'), 'utf8'))
await mkdir(target, {recursive:true})
const notices = []
for (const name of ['xterm','addon-fit','addon-search']) {
  const p = JSON.parse(await readFile(join(vendor,name,'package.json'),'utf8'))
  if (p.version !== pkg.dependencies[p.name]) throw Error('Run npm ci to restore locked terminal dependencies')
  notices.push(p.name+' '+p.version+'\n'+await readFile(join(vendor,name,'LICENSE'),'utf8'))
  // API 29 AOSP ships a WebView older than optional chaining and class fields.
  // Lower syntax only, preserving the vendor's browser globals and licenses.
  const source = await readFile(join(vendor,name,p.main),'utf8')
  const { code } = await transformWithEsbuild(source, name+'.js', {
    target: 'chrome74', minify: true, legalComments: 'inline', sourcemap: false
  })
  await writeFile(join(target,name+'.js'),code)
}
await copyFile(join(vendor,'xterm/css/xterm.css'),join(target,'xterm.css'))
await writeFile(join(target,'terminal-licenses.txt'),notices.join('\n\n'))
