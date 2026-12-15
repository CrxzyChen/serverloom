const fs = require('node:fs/promises')
const path = require('node:path')
const { randomUUID } = require('node:crypto')
const { localDirectory, downloadName } = require('./file-batch.cjs')
const { managedName } = require('./file-tree.cjs')

// The renderer receives an opaque listing token. It may request relative navigation
// through a displayed child, but cannot supply the path of a local file to upload.
async function identify(dir) {
  await localDirectory(dir)
  const stat=await fs.lstat(dir,{bigint:true})
  return [stat.dev,stat.ino,stat.birthtimeNs].join('/')
}
async function checked(session,token) {
  const state=session.localView
  if (!state || !token || state.token!==token || await identify(state.root)!==state.rootId ||
      await identify(state.dir)!==state.dirId) throw new Error('本地目录已变化，请重新选择')
  return state
}
function child(state,name) {
  if (!state.visible.has(name) || name!==downloadName(name) || managedName(name)) throw new Error('本地项目不在授权列表中')
  return path.join(state.dir,name)
}
class LocalFiles {
  constructor(jobs) {this.jobs=jobs}
  async list(id,{action,token,name}) {
    const {workbench:wb,dialogs,parent}=this.jobs
    await wb.verifyTarget(id)
    const session=wb.get(id,'files')
    let root,rootId,dir
    if (action==='choose') {
      const result=await dialogs.showOpenDialog(parent(),{title:'选择双栏可访问的本地目录',properties:['openDirectory']})
      if (result.canceled) return null
      root=dir=path.resolve(result.filePaths[0])
      rootId=await identify(root)
    } else {
      const view=await checked(session,token)
      root=view.root
      rootId=view.rootId
      if (action==='enter') dir=child(view,name)
      else if (action==='up') dir=view.root===view.dir?root:path.dirname(view.dir)
      else if (action==='refresh') dir=view.dir
      else throw new Error('未知本地导航请求')
    }
    const relative=path.relative(root,dir)
    if (path.isAbsolute(relative) || relative==='..' || relative.startsWith('..'+path.sep)) throw new Error('目录超出了所选范围')
    const dirId=await identify(dir)
    const visible=new Set(), entries=[]
    let skipped=0, truncated=false
    const stream=await fs.opendir(dir)
    for await (const file of stream) {
      if (entries.length>=5000) { truncated=true; break }
      try {
        if (file.isSymbolicLink() || managedName(file.name) || (!file.isDirectory() && !file.isFile())) {skipped++;continue}
        const name=downloadName(file.name)
        if (name!==file.name) {skipped++;continue}
        const info=await fs.lstat(path.join(dir,name))
        if (!info.isDirectory() && !info.isFile()) {skipped++;continue}
        visible.add(name)
        entries.push({name,directory:info.isDirectory(),size:info.size,modified:info.mtimeMs})
      } catch {skipped++}
    }
    if (await identify(dir)!==dirId) throw new Error('读取期间本地目录已变化')
    await wb.verifyTarget(id)
    const fresh=randomUUID()
    session.localView={root,rootId,dir,dirId,token:fresh,visible}
    entries.sort((a,b)=>Number(b.directory)-Number(a.directory)||a.name.localeCompare(b.name))
    return {token:fresh,dir,atRoot:dir===root,entries,skipped,truncated}
  }
  async plan(id,request) {
    const session=this.jobs.workbench.get(id,'files')
    const state=await checked(session,request.token)
    let paths=[state.dir]
    if (request.upload===true) {
      if (!Array.isArray(request.names) || !request.names.length || request.names.length>1000) throw new Error('请选择本地文件或目录')
      paths=request.names.map(name=>child(state,name))
    }
    return this.jobs.batches.prepare(id,request,paths)
  }
}
module.exports={LocalFiles}
