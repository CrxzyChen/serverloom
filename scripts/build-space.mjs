import { existsSync, lstatSync, readdirSync, realpathSync, statfsSync } from 'node:fs'
import { dirname, isAbsolute, join, parse, relative, resolve, sep, win32 } from 'node:path'
import { pathToFileURL } from 'node:url'

const GiB = 1024 ** 3
const budgets = new Map([['android',12], ['desktop',8], ['pack',4]])
const size = n => n >= GiB ? (n/GiB).toFixed(2)+' GiB' :
  n >= 1024**2 ? (n/1024**2).toFixed(1)+' MiB' :
  n >= 1024 ? (n/1024).toFixed(1)+' KiB' : n+' B'

export function buildRoot(env, hasF) {
  if (env.NODETERN_BUILD_ROOT) {
    if (!/^[a-z]:[\\/]/i.test(env.NODETERN_BUILD_ROOT)) throw Error('NODETERN_BUILD_ROOT must be an absolute drive path')
    return win32.normalize(env.NODETERN_BUILD_ROOT)
  }
  if (hasF) return 'F:\\NodeTernBuilds'
  if (!env.LOCALAPPDATA) throw Error('Choose an explicit build directory')
  return win32.join(env.LOCALAPPDATA,'NodeTernBuilds')
}

export function checkSpace(kind, directory, volume=statfsSync) {
  if (!budgets.has(kind)) throw Error('Unknown build type')
  const target = resolve(directory)
  let parent = target
  while (!existsSync(parent)) {
    if (parent===dirname(parent)) throw Error('Build volume unavailable')
    parent=dirname(parent)
  }
  if (!lstatSync(parent).isDirectory()) throw Error('Build parent is not a directory')
  const {bavail,bsize} = volume(parent)
  const bytes = bavail*bsize
  const required = budgets.get(kind)*GiB
  if (!Number.isSafeInteger(bytes) || bytes < required)
    throw Error('Insufficient space for '+kind+' on '+parent+' ('+size(bytes)+' free, '+size(required)+' reserved). Choose another work directory. No files removed.')
  return {target,bytes,required}
}

// This is an inventory, never a removal tool. Only specific intermediate trees
// inside an explicit isolated stage are eligible. Never follow a link, including
// one in a parent or a nested directory. Retain unfamiliar and unreadable trees.
function within(root,file) {
  const rel=relative(root,file)
  return rel!=='' && !isAbsolute(rel) && rel!=='..' && !rel.startsWith('..'+sep)
}
function ordinary(root,file,dir) {
  const stat=lstatSync(file)
  if (stat.isSymbolicLink() || (dir ? !stat.isDirectory() : !stat.isFile() || stat.nlink!==1) ||
      !within(root,realpathSync.native(file))) throw Error('linked or non-regular path')
  return stat
}
function measure(root,dir) {
  let bytes=0, files=0
  const stack=[dir]
  while (stack.length) {
    const current=stack.pop()
    ordinary(root,current,true)
    for (const entry of readdirSync(current,{withFileTypes:true})) {
      const path=join(current,entry.name)
      if (entry.isDirectory()) stack.push(path)
      else {
        bytes+=ordinary(root,path,false).size
        files++
      }
    }
  }
  return {bytes,files}
}

export function review(directory) {
  if (!directory || !isAbsolute(directory)) throw Error('Use an absolute isolated build directory')
  const root=resolve(directory)
  if (root===parse(root).root || relative(root,realpathSync.native(root)) || !lstatSync(root).isDirectory() ||
      existsSync(join(root,'.git'))) throw Error('Do not review a drive, link or working checkout')
  const candidates=[], skipped=[]
  const inspect=(dir,marker,paths)=>{
    const base=join(root,dir)
    if (!existsSync(join(base,marker))) return
    try {
      if (base!==root) ordinary(root,base,true)
      if (existsSync(join(base,'.git'))) throw Error('working checkout')
      ordinary(root,join(base,marker),false)
    } catch {skipped.push(base); return}
    for (const sub of paths) {
      const path=join(base,sub)
      if (!existsSync(path)) continue
      try {
        for (let p=dirname(path);p!==root;p=dirname(p)) ordinary(root,p,true)
        const result=measure(root,path)
        if (result.files) candidates.push({path,...result})
      } catch {skipped.push(path)}
    }
  }
  const stages=['']
  for (const name of ['desktop','desktop-final','signed','signed-release','signed-final']) {
    const path=join(root,name)
    if (!existsSync(path)) continue
    try { ordinary(root,path,true); stages.push(name) } catch { skipped.push(path) }
  }
  for (const dir of stages) {
    if (existsSync(join(root,dir,'.git'))) continue
    inspect(dir,'android/app/build.gradle',['android/.gradle','android/.kotlin','android/app/build/intermediates','android/app/build/tmp'])
    if (existsSync(join(root,dir,'electron/main.cjs')))
      inspect(dir,'package-lock.json',['dist','node_modules','release-update/win-unpacked'])
  }
  return {root,candidates:candidates.sort((a,b)=>b.bytes-a.bytes),skipped,
    total:candidates.reduce((n,r)=>n+r.bytes,0)}
}

function main([action,kind,path,...extra]) {
  if (action==='review' && kind && !path) {
    const {root,candidates,skipped,total}=review(kind)
    console.log('构建中间文件复核清单\n'+root+'\n')
    console.log('按文件逻辑大小合计 '+size(total)+'。仅供复核，未删除文件。')
    console.log('先确认已交付并停止构建。安装包、归档、签名材料、测试状态和未知目录不列入候选。')
    for (const row of candidates) console.log(size(row.bytes)+'  '+row.files+' 个文件  '+row.path)
    for (const path of skipped) console.log('已跳过  '+path)
    return
  }
  if (action!=='plan' || !budgets.has(kind) || extra.length) throw Error('Use plan android|desktop|pack [path] or review <absolute-stage>')
  if (!path) {
    if (kind==='pack') path=process.cwd()
    else {
      if (process.platform!=='win32') throw Error('Specify a target path')
      const stamp=new Date().toISOString().replace(/\D/g,'').slice(0,17)
      path=join(buildRoot(process.env,existsSync('F:\\')),kind+'-'+stamp)
    }
  }
  const {target,bytes,required}=checkSpace(kind,path)
  if (kind==='pack') console.log('Packaging on '+target+' · '+size(bytes)+' free · '+size(required)+' minimum')
  else console.log(target)
}
if (process.argv[1] && import.meta.url===pathToFileURL(resolve(process.argv[1])).href) {
  try { main(process.argv.slice(2)) }
  catch(e) { console.error(e.message); process.exitCode=1 }
}
