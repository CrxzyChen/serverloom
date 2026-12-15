const { posix } = require('node:path')
const { randomUUID } = require('node:crypto')
const { connectionVersion } = require('./store.cjs')
const { movedHistory } = require('./file-history.cjs')
const { call, copyBlocks, ensureAbsent, requireUploadSupport } = require('./file-transfer.cjs')
const { itemPath, checkSelection, checkParent, remoteStamp, ensureSource, walkRemote } = require('./file-tree.cjs')

const titles = { copy:'复制', move:'移动', trash:'移入回收站', restore:'还原', chmod:'修改权限' }
const binding = session => session.version ?? connectionVersion(session.server)
const recyclePath = (path,key) => posix.join(posix.dirname(path),'.serverloom-trash-'+key)
const asMode = mode => (mode & 0o7777).toString(8).padStart(3,'0')
const humanError = error => error.code === 3 ? '权限不足' : error.code === 2 ? '找不到源文件或目录' : error.message

// A copy has its own inode. The hardlink is only for an exclusive, race-safe
// commit of an independently written staging file in the destination directory.
async function copyRemote(sftp, from, to, stamp, verify, progress = () => {}) {
  requireUploadSupport(sftp)
  await ensureAbsent(sftp,to)
  const temp = posix.join(posix.dirname(to),'.serverloom-'+randomUUID()+'.part')
  const source = await call(sftp,'open',from,'r')
  let owned = false, committed = false, problem
  try {
    try {
      const before = await call(sftp,'fstat',source)
      if (!before.isFile() || remoteStamp(before) !== stamp) throw new Error('源文件已变化，请重试')
      const destination = await call(sftp,'open',temp,'wx',0o600)
      owned = true
      try {
        const check = async size => {
          const stat = await call(sftp,'fstat',destination)
          if (!stat.isFile() || (stat.mode & 0o7777) !== 0o600 || stat.size !== size)
            throw new Error('无法确认副本的长度或私有权限')
        }
        await check(0)
        await copyBlocks(before.size,
          (buf,n,pos)=>call(sftp,'read',source,buf,0,n,pos),
          (buf,n,pos)=>call(sftp,'write',destination,buf,0,n,pos),undefined,progress)
        await check(before.size)
        if (remoteStamp(await call(sftp,'fstat',source)) !== stamp) throw new Error('复制期间源文件已变化')
      } finally { await call(sftp,'close',destination) }
    } finally { await call(sftp,'close',source) }
    await ensureSource(sftp,from,stamp)
    await checkParent(sftp,to)
    await verify()
    await call(sftp,'ext_openssh_hardlink',temp,to)
    committed = true
  } catch (e) { problem = e }
  if (owned) {
    try { await call(sftp,'unlink',temp) }
    catch {
      const warning = '请核对暂存文件 ' + temp
      if (committed) return warning
      throw new Error(humanError(problem) + '。' + warning)
    }
  }
  if (problem) throw problem
  return ''
}

class FileActions {
  constructor(workbench) { this.wb = workbench }
  async trash(id) {
    await this.wb.verifyTarget(id)
    const session = this.wb.get(id,'files')
    const data = await this.wb.store.read()
    return (data.fileTrash || []).filter(row=>row.version === binding(session) && row.serverId === session.server.id)
  }
  async properties(id,path) {
    itemPath(path)
    await this.wb.verifyTarget(id)
    const {sftp} = this.wb.get(id,'files')
    const attrs = await call(sftp,'lstat',path)
    const link = attrs.isSymbolicLink()
    const target = link ? await call(sftp,'readlink',path).catch(()=> '无法读取链接目标') : ''
    return {path, mode:asMode(attrs.mode), uid:attrs.uid, gid:attrs.gid, modified:attrs.mtime*1000, size:attrs.size,
      target, link, directory:attrs.isDirectory(), editable:!link && (attrs.isDirectory() || attrs.isFile()) && Number.isInteger(attrs.mode),
      stamp:remoteStamp(attrs)}
  }
  async prepare(id,{kind,paths,directory,mode,keys,stamp}) {
    if (!Object.hasOwn(titles,kind)) throw new Error('未知文件操作')
    await this.wb.verifyTarget(id)
    const session = this.wb.get(id,'files'), { sftp } = session
    const verify = () => this.wb.verifyTarget(id)
    let items = [], skipped = []
    if (kind === 'restore') {
      if (!Array.isArray(keys) || !keys.length || keys.length > 1000 || new Set(keys).size !== keys.length) throw new Error('请选择回收项')
      const records = await this.trash(id)
      for (const key of keys) {
        const record = records.find(row => row.key === key)
        if (!record || !/^[0-9a-f-]{36}$/.test(key)) throw new Error('回收记录无效或不属于此连接')
        const to = itemPath(record.original)
        const from = recyclePath(to,key)
        if (from !== record.path) throw new Error('回收路径与记录不匹配')
        await ensureSource(sftp,from,record.stamp)
        await ensureAbsent(sftp,to)
        items.push({from,to,key,stamp:record.stamp,directory:record.directory})
      }
    } else {
      paths = checkSelection(paths)
      const destinations = new Map()
      if (kind === 'copy' || kind === 'move') {
        const dir = itemPath(directory,true)
        if (await call(sftp,'realpath',dir) !== dir) throw new Error('请打开规范的目标目录')
        const dest = await call(sftp,'lstat',dir)
        if (!dest.isDirectory() || dest.isSymbolicLink()) throw new Error('目标必须是普通目录')
        const targets = new Set()
        for (const source of paths) {
          const name = posix.basename(source)
          let target = itemPath(posix.join(dir,name))
          if (kind==='copy' && target===source) {
            const ext = (await call(sftp,'lstat',source)).isDirectory() ? '' : posix.extname(name)
            const stem = name.slice(0,name.length-ext.length)
            for (let n=1;n<=100;n++) {
              target=itemPath(posix.join(dir,stem+' 副本'+(n===1?'':' '+n)+ext))
              if (targets.has(target)) continue
              try { await ensureAbsent(sftp,target); break }
              catch (e) { if (!e.message.startsWith('EEXIST')) throw e }
            }
          }
          if (source === target || dir.startsWith(source + '/') || dir === source || targets.has(target))
            throw new Error('不能使用同一路径、重复目标或复制到自身子目录')
          await ensureAbsent(sftp,target)
          targets.add(target)
          destinations.set(source,target)
        }
      }
      if (kind === 'copy') {
        const tree = await walkRemote(sftp,paths,verify)
        skipped = tree.skipped
        if (tree.items.some(row=>!row.directory)) requireUploadSupport(sftp)
        items = tree.items.map(row=>({
          from:row.remote, to:itemPath(posix.join(destinations.get(row.root),posix.relative(row.root,row.remote))),
          stamp:row.stamp, directory:row.directory, size:row.size
        }))
      } else {
        if (kind === 'chmod' && (paths.length !== 1 || typeof mode !== 'string' || !/^[0-7]{3}$/.test(mode))) throw new Error('请输入三位八进制权限')
        for (const from of paths) {
          await checkParent(sftp,from)
          const attrs = await call(sftp,'lstat',from)
          const row = { from, stamp:remoteStamp(attrs), directory:attrs.isDirectory() }
          if (kind === 'chmod') {
            if (attrs.isSymbolicLink() || (!attrs.isDirectory() && !attrs.isFile()) || !Number.isInteger(attrs.mode))
              throw new Error('仅支持修改普通文件和目录的权限')
            if (stamp !== row.stamp) throw new Error('属性已变化，请重新查看')
            row.previous = asMode(attrs.mode)
            row.mode = asMode((attrs.mode & 0o7000) | parseInt(mode,8))
          } else if (kind === 'trash') {
            row.key = randomUUID()
            row.to = recyclePath(from,row.key)
            await ensureAbsent(sftp,row.to)
          } else row.to = posix.join(directory,posix.basename(from))
          items.push(row)
        }
      }
    }
    await verify()
    if (!items.length) throw new Error(skipped[0] || '没有可操作的项目')
    const token = randomUUID()
    session.filePlan = {token,kind,items,skipped,expires:Date.now()+120000}
    return {token,kind,items:items.map(({from,to,directory,previous,mode})=>({from,to,directory,previous,mode})),skipped}
  }
  async recordTrash(session,row) {
    const record = {key:row.key,version:binding(session),serverId:session.server.id,original:row.from,path:row.to,
      directory:row.directory,stamp:row.stamp,at:Date.now(),pending:true}
    await this.wb.store.update(data=>{
      data.fileTrash ||= []
      if (data.fileTrash.length >= 5000) throw new Error('回收记录已满，请先还原回收项')
      data.fileTrash.unshift(record)
    })
  }
  async finishRecord(key,remove) {
    await this.wb.store.update(data=>{
      const record = data.fileTrash?.find(r=>r.key===key)
      if (!record) return
      if (remove) data.fileTrash = data.fileTrash.filter(r=>r.key!==key)
      else record.pending = false
    })
  }
  async apply(id,token) {
    const session = this.wb.get(id,'files'), {sftp} = session
    const plan = session.filePlan
    if (!plan || !token || token !== plan.token || Date.now() >= plan.expires) throw new Error('操作预览已失效，请重新选择')
    session.filePlan = undefined
    const {kind,items,skipped} = plan
    const verify = ()=>this.wb.verifyTarget(id)
    const errors = [], warnings = [...skipped], done = [], failedParents = []
    for (const [index,row] of items.entries()) {
      const {from,to,stamp,key} = row
      try {
        if (failedParents.some(p=>from.startsWith(p+'/'))) throw new Error('父目录未创建，已跳过')
        await verify()
        await ensureSource(sftp,from,stamp)
        if (to) {
          await checkParent(sftp,to)
          await ensureAbsent(sftp,to)
        }
        await verify()
        if (kind === 'copy') {
          if (row.directory) await call(sftp,'mkdir',to,{mode:0o700})
          else {
            const warning = await copyRemote(sftp,from,to,stamp,verify)
            if (warning) warnings.push(warning)
          }
        } else if (kind === 'chmod') {
          await call(sftp,'chmod',from,parseInt(row.mode,8))
          const attrs = await call(sftp,'lstat',from)
          if (asMode(attrs.mode) !== row.mode) throw new Error('权限未按预期生效，请重新查看属性')
        } else {
          if (kind === 'trash') {
            // Journal the exact sibling name before rename. An ambiguous reply can be reconciled after restart.
            await this.recordTrash(session,row)
            await verify()
            await ensureSource(sftp,from,stamp)
          }
          try { await call(sftp,'rename',from,to) }
          catch (error) {
            // Keep the journal for an ambiguous transport error. A definite refusal
            // with the original still present must not create a ghost recovery item.
            if (kind==='trash' && Number.isInteger(error.code)) {
              try {
                await ensureSource(sftp,from,stamp)
                await ensureAbsent(sftp,to)
                await this.finishRecord(key,true)
              } catch { /* Keep the recovery path until it can be verified. */ }
            }
            throw error
          }
          if (key) await this.finishRecord(key,kind==='restore').catch(()=>warnings.push('操作完成，回收记录更新失败，请核对 ' + to))
          if (kind==='move') {
            const warning=await movedHistory(this.wb.store,session,from,to)
            if (warning) warnings.push(warning)
          }
        }
        done.push(from)
        this.wb.invalidateFiles(id)
      } catch (error) {
        errors.push(from + ' · ' + humanError(error))
        if (row.directory) failedParents.push(from)
        if (!this.wb.sessions.has(id)) {
          errors.push('连接断开，请核对最后一项。还有 ' + (items.length-index-1) + ' 项未开始')
          break
        }
      }
    }
    if (done.length) {
      const warning = await this.wb.audit(titles[kind]+'文件',session.server,done.slice(0,5).join('、')+' · '+done.length+' 项')
      if (warning) warnings.push(warning)
    }
    return {done,total:items.length,errors,warnings}
  }
}
module.exports = { FileActions, copyRemote }
