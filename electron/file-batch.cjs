const { randomUUID } = require('node:crypto')
const fs = require('node:fs/promises')
const path = require('node:path')
const { posix } = path
const { MAX_DEPTH, MAX_ITEMS, itemPath, validName, checkParent, ensureSource, walkRemote } = require('./file-tree.cjs')
const { call, ensureAbsent, requireUploadSupport, sourceVersion } = require('./file-transfer.cjs')

function downloadName(file) {
  const name = posix.basename(file)
  if (!validName(name) || /[\\/:*?"<>|\x00-\x1f]|[. ]$/.test(name) ||
      /^(?:con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])(?:\..*)?$/i.test(name)) {
    throw new Error('文件名不适用于 Windows，请单独下载并另存为')
  }
  return name
}

async function localDirectory(dir) {
  const info = await fs.lstat(dir)
  if (!info.isDirectory() || info.isSymbolicLink() || path.relative(await fs.realpath(dir),path.resolve(dir))) {
    throw new Error('本地目录已变化或包含链接，请重新选择')
  }
}
async function walkLocal(roots,verify) {
  if (!Array.isArray(roots) || !roots.length || roots.length>MAX_ITEMS) throw new Error('请选择 1–1000 个项目')
  const items=[], skipped=[]
  let count=0
  async function visit(local,root,depth) {
    if (++count>MAX_ITEMS || depth>MAX_DEPTH) throw new Error('目录过大，请分批选择，最多 1000 项、32 层')
    if (count%32===1) await verify()
    if (!path.isAbsolute(local) || !validName(path.basename(local))) throw new Error('本地路径无效')
    const stat=await fs.lstat(local)
    if (stat.isSymbolicLink() || (!stat.isDirectory() && !stat.isFile())) {
      skipped.push(local+' · 未跟随链接或特殊文件')
      return
    }
    const directory=stat.isDirectory()
    await localDirectory(path.dirname(local))
    const version=await sourceVersion(local)
    items.push({ local,root,directory,version,size:directory?0:stat.size })
    if (directory) {
      await localDirectory(local)
      for (const name of await fs.readdir(local)) await visit(path.join(local,name),root,depth+1)
    }
  }
  for (const root of roots) await visit(root,root,0)
  return {items,skipped}
}
async function available(sftp,upload,target) {
  try {
    if (upload) await call(sftp,'lstat',target)
    else await fs.lstat(target)
    return false
  } catch (e) {
    if (e.code===2 || e.code==='ENOENT') return true
    throw e
  }
}

// Only native dialogs, the preload File bridge, or a validated local pane may
// supply absolute local paths. Renderer selections carry no arbitrary path grants.
class FileBatches {
  constructor(workbench,dialogs,parent) {
    this.wb=workbench
    this.dialogs=dialogs
    this.parent=parent
  }
  async prepare(id, request, localSelection) {
    const {upload, paths, directory} = request
    if (typeof upload!=='boolean') throw new Error('无效的传输方向')
    const session=this.wb.get(id,'files'), {sftp}=session
    const verify=()=>this.wb.verifyTarget(id)
    await verify()
    let destination, tree
    if (upload) {
      requireUploadSupport(sftp)
      destination=itemPath(directory,true)
      if (await call(sftp,'realpath',destination)!==destination) throw new Error('目标目录已变化')
      let sources=localSelection
      if (!sources) {
        const choice=await this.dialogs.showOpenDialog(this.parent(),{
          title:'上传文件夹到 '+session.server.name+' · '+destination, properties:['openDirectory']
        })
        if (choice.canceled) return null
        sources=choice.filePaths
      }
      tree=await walkLocal(sources,verify)
    } else {
      if (localSelection) destination=localSelection[0]
      else {
        const choice=await this.dialogs.showOpenDialog(this.parent(),{title:'选择下载目标目录',properties:['openDirectory']})
        if (choice.canceled) return null
        destination=choice.filePaths[0]
      }
      await localDirectory(destination)
      tree=await walkRemote(sftp,paths,verify)
    }
    if (!tree.items.length) throw new Error(tree.skipped[0] || '没有可传输的项目')
    const localNames=new Set(), used=new Set(), roots=new Map(), conflicts=[]
    const sourceFS=upload ? path : posix, destFS=upload ? posix : path
    for (const item of tree.items) {
      const source=upload ? item.local : item.remote
      if (!roots.has(item.root)) {
        const name=upload ? path.basename(item.root) : downloadName(item.root)
        let target=destFS.join(destination,name)
        const original=target, ext=item.directory?'':destFS.extname(name)
        const key=target=>upload?target:target.toLowerCase()
        let n=1
        while (used.has(key(target)) || !(await available(sftp,upload,target))) {
          if (++n>100) throw new Error('自动改名次数超过上限，请选择其他目标')
          target=destFS.join(destination,name.slice(0,name.length-ext.length)+' ('+n+')'+ext)
        }
        used.add(key(target))
        roots.set(item.root,{target,original})
        if (target!==original) conflicts.push({from:item.root,original,target})
      }
      const {target,original}=roots.get(item.root)
      const relative=sourceFS.relative(item.root,source)
      const names=relative ? relative.split(sourceFS.sep) : []
      if (!upload) names.forEach(downloadName)
      const result=destFS.join(target,...names)
      const key=upload?result:result.toLowerCase()
      if (localNames.has(key)) throw new Error('目录内存在同名项目，请分别传输')
      localNames.add(key)
      if (upload) item.remote=itemPath(result)
      else item.local=result
      item.conflict=target!==original
      item.tree=true
      item.overwrite=false
    }
    await verify()
    const token=randomUUID()
    session.batchPlan={token,upload,items:tree.items,skipped:tree.skipped,expires:Date.now()+120000}
    const entries=tree.items.map(item=>({from:upload?item.local:item.remote,to:upload?item.remote:item.local,
      directory:item.directory,size:item.size,conflict:item.conflict}))
    return {token,upload,destination,entries,conflicts,skipped:tree.skipped,
      bytes:entries.reduce((n,row)=>n+row.size,0),folders:entries.filter(row=>row.directory).length}
  }
  take(id,token,upload,policy) {
    const session=this.wb.get(id,'files'), plan=session.batchPlan
    if (!token || !plan || plan.token!==token || plan.upload!==upload || plan.expires<=Date.now() || !['skip','rename'].includes(policy))
      throw new Error('传输预览已失效，请重新选择')
    session.batchPlan=undefined
    const items=plan.items.filter(row=>policy==='rename' || !row.conflict)
    if (!items.length) throw new Error('所有目标均重名，已跳过，未传输文件')
    const warnings=[...plan.skipped]
    if (items.length!==plan.items.length) warnings.push('按你的选择跳过了 '+(plan.items.length-items.length)+' 个重名目录或项目')
    return {items,warnings}
  }
}

async function transferTreeItem(wb,id,item,upload,options) {
  const {sftp,server}=wb.get(id,'files')
  const {local,remote,directory,version,stamp}=item
  await wb.verifyTarget(id)
  await localDirectory(path.dirname(local))
  if (upload) {
    await checkParent(sftp,remote)
    if ((await fs.lstat(local)).isSymbolicLink() || await sourceVersion(local)!==version)
      throw new Error('本地源项目已变化，请重新选择')
  } else await ensureSource(sftp,remote,stamp)
  options.signal?.throwIfAborted()
  if (!directory) return wb.transfer(id,remote,local,upload,{...options,remoteStamp:stamp})
  if (upload) {
    await ensureAbsent(sftp,remote)
    await wb.verifyTarget(id)
    options.signal?.throwIfAborted()
    await call(sftp,'mkdir',remote,{mode:0o700})
    wb.invalidateFiles(id)
  } else await fs.mkdir(local,{mode:0o700})
  return {completed:true,warning:await wb.audit(upload?'上传目录':'下载目录',server,remote)}
}
module.exports={ FileBatches, downloadName, localDirectory, transferTreeItem, walkLocal }
