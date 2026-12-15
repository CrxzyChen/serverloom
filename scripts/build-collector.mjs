import { spawnSync } from 'node:child_process'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { createHash } from 'node:crypto'
import { resolve } from 'node:path'
const root=resolve('collector'), out=resolve('resources/collector')
await mkdir(out,{recursive:true})
const version=(await readFile(`${root}/core.go`,'utf8')).match(/const Version = "([^"]+)"/)[1]
const manifest={version,protocol:1,schema:2,files:{}}
for(const arch of ['amd64','arm64']){
 const name=`serverloom-collector-linux-${arch}`
 const result=spawnSync('go',['build','-trimpath','-buildvcs=false','-ldflags=-s -w','-o',`${out}/${name}`,'.'],{cwd:root,env:{...process.env,GOOS:'linux',GOARCH:arch,CGO_ENABLED:'0'},stdio:'inherit'})
 if(result.status!==0)throw new Error(`Collector build failed: ${arch}`)
 manifest.files[name]=createHash('sha256').update(await readFile(`${out}/${name}`)).digest('hex')
}
// Also handle pre-existing Windows checkouts made before the LF attribute.
const installer = (await readFile(`${root}/install.sh`, 'utf8')).replace(/\r\n/g, '\n')
await writeFile(`${out}/install.sh`, installer)
manifest.files['install.sh']=createHash('sha256').update(await readFile(`${out}/install.sh`)).digest('hex')
await writeFile(`${out}/manifest.json`,JSON.stringify(manifest,null,2)+'\n')
await import('./collector-notices.mjs')
console.log(`Collector ${version}: Linux amd64 + arm64 verified artifacts generated`)
