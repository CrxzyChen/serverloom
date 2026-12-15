import {execFileSync} from 'node:child_process'
import {readFile,readdir,writeFile,mkdir} from 'node:fs/promises'
import {join} from 'node:path'
function moduleList() {
 const output=execFileSync('go',['list','-m','-json','all'],{cwd:'collector',encoding:'utf8',maxBuffer:4*1024*1024})
 return JSON.parse('['+output.trim().replace(/}\s*{/g,'},{')+']')
}
let modules=moduleList()
// A local build may only have fetched the modules used by the target OS.
if(modules.some(mod=>!mod.Main&&!mod.Dir)){
 execFileSync('go',['mod','download','all'],{cwd:'collector',stdio:'inherit'})
 modules=moduleList()
}
const notes=['ServerLoom Collector third-party notices','Go modules are pinned in collector/go.mod and go.sum. SQLite engine is public domain; the Go adapter and other dependencies retain their respective licenses.']
const goroot=execFileSync('go',['env','GOROOT'],{cwd:'collector',encoding:'utf8'}).trim()
notes.push('\nGo runtime\n'+await readFile(join(goroot,'LICENSE'),'utf8'))
for(const mod of modules){
 if(mod.Main)continue
 if(!mod.Dir)throw new Error(`Missing downloaded license source: ${mod.Path}; run go mod download all`)
 const files=(await readdir(mod.Dir)).filter(name=>/^(license|copying|notice)(\.|$)/i.test(name))
 if(!files.length)throw new Error(`License review required: ${mod.Path}`)
 notes.push(`\n${'='.repeat(72)}\n${mod.Path} ${mod.Version}`)
 for(const file of files){try{notes.push(`\n--- ${file} ---\n`+await readFile(join(mod.Dir,file),'utf8'))}catch(e){if(e.code!=='EISDIR')throw e}}
}
await mkdir('resources/third-party',{recursive:true})
await writeFile('resources/third-party/COLLECTOR-NOTICES.txt',notes.join('\n').trimEnd()+'\n')
console.log(`Collector license notices generated for ${modules.length-1} pinned modules and Go runtime`)
