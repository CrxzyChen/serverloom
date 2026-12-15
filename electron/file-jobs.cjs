const { basename, join, posix } = require('node:path')
const { randomUUID } = require('node:crypto')
const { call, localVersion, sourceVersion, requireUploadSupport } = require('./file-transfer.cjs')
const { connectionVersion } = require('./store.cjs')
const { remoteStamp } = require('./file-tree.cjs')
const { remotePath } = require('./workbench.cjs')
const { TransferCenter } = require('./transfer-center.cjs')

const { FileBatches, downloadName, transferTreeItem } = require('./file-batch.cjs')

class FileJobs {
  constructor(workbench, dialogs, parent, emit, { cancelGraceMs = 3000, onQueue } = {}) {
    this.cancelGraceMs = cancelGraceMs
    this.workbench = workbench
    this.batches = new FileBatches(workbench,dialogs,parent)
    this.dialogs = dialogs
    this.parent = parent
    this.emit = emit
    this.active = new Map()
    this.retries = new Map()
    this.writes = new Set()
    this.center = new TransferCenter(this,onQueue)
    if(workbench.reviews) workbench.reviews.onChange=()=>this.center.publish()
  }
  get busy() { return this.active.size + this.writes.size + this.center.connecting.size > 0 }
  async write(id, fn) {
    if (this.active.has(id) || this.writes.has(id)) throw new Error('此标签有文件操作进行中')
    this.writes.add(id)
    try { return await fn() }
    catch (e) {
      if (!this.workbench.sessions.has(id)) throw new Error('写入结果尚未确认，请重新连接核对。' + e.message)
      throw e
    } finally { this.writes.delete(id) }
  }
  abortWrite(id) {
    if (!this.writes.has(id)) return false
    this.workbench.close(id)
    return true
  }
  inventoryChanged(servers) {
    const current=(serverId,version)=>{
      const target=servers.find(s=>s.id===serverId)
      return !version || (target && connectionVersion(target)===version)
    }
    this.center.invalidate(current)
    for (const job of this.active.values()) {
      if (current(job.session.server?.id,job.session.version)) continue
      job.revoked=true
      void this.cancel(job.id)
    }
  }
  async bindDownloads(id,items,signal) {
    const {sftp}=this.workbench.get(id,'files')
    // Bind even queued, not-yet-started downloads to their original source.
    // Stat small groups so a large selection cannot flood the SSH channel.
    for (let i=0;i<items.length;i+=8) {
      signal?.throwIfAborted()
      if (i%64===0) await this.workbench.verifyTarget(id)
      await Promise.all(items.slice(i,i+8).map(async item=>{
        const attrs=await call(sftp,'lstat',item.remote)
        if (!attrs.isFile() || attrs.isSymbolicLink()) throw new Error('请选择普通文件下载，不跟随链接 · '+item.remote)
        item.stamp=remoteStamp(attrs)
        item.size=attrs.size
      }))
    }
    return items
  }
  async select(value,signal) {
    const { id, upload, retry } = value
    if (retry) {
      const previous = this.retries.get(id)
      if (this.center.rows.some(row=>row.retryToken===retry && row.reopening)) throw new Error('传输中心正在重试这些文件')
      if (!previous || previous.token !== retry || previous.upload !== upload || Date.now() >= previous.expires) throw new Error('重试已失效，请重新选择文件')
      this.center.requireReviewed(previous.items)
      return previous.items
    }
    if (upload) {
      const directory = remotePath(value.path)
      const choice = await this.dialogs.showOpenDialog(this.parent(), {
          title: '上传到 ' + (this.workbench.get(id, 'files').server?.name || '') + ' · ' + directory, properties: ['openFile', 'multiSelections']
      })
      if (choice.canceled) return []
      if (choice.filePaths.length > 1000) throw new Error('每次最多选择 1000 个文件')
      // Bind queued and retried items to the selected source, even if the
      // path is later replaced while another file is transferring.
      return Promise.all(choice.filePaths.map(async local => ({
        local, remote: remotePath(posix.join(directory, basename(local))),
        version: await sourceVersion(local).catch(() => null)
      })))
    }
    const paths = (value.paths || [value.path]).map(remotePath)
    if (!paths.length || paths.length > 1000) throw new Error('请选择 1–1000 个文件')
    if (paths.length === 1) {
      const remote = paths[0]
      let name
      try { name = downloadName(remote) } catch { name = 'download' }
      const choice = await this.dialogs.showSaveDialog(this.parent(), { title: '另存为 · ' + posix.basename(remote), defaultPath: name })
      if (choice.canceled) return []
      const local = choice.filePath
      return this.bindDownloads(id,[{ local, remote, overwrite:true,version:await localVersion(local) }],signal)
    }
    const names = paths.map(downloadName)
    if (new Set(names.map(name => name.toLowerCase())).size !== names.length) throw new Error('所选文件在 Windows 上重名，请分别下载')
    const choice = await this.dialogs.showOpenDialog(this.parent(), { title: '选择保存目录，已有文件将跳过', properties: ['openDirectory'] })
    if (choice.canceled) return []
    const items=paths.map((remote, i) => ({ local: join(choice.filePaths[0], names[i]), remote, overwrite: false }))
    return this.bindDownloads(id,items,signal)
  }
  start(value, resumedItems) {
    const { id, upload } = value
    const session = this.workbench.get(id, 'files')
    if (typeof upload !== 'boolean') throw new Error('无效的传输方向')
    if (this.active.has(id) || this.writes.has(id)) throw new Error('此标签有文件操作进行中')
    const controller = new AbortController()
    const job = { id, controller, session, upload, retry:value.retry, detached:!!resumedItems }
    session.wakeTransfer = () => this.center.wake(job)
    this.active.set(id, job)
    job.done = this.run(value, job, resumedItems).finally(() => {
      clearTimeout(job.timeout)
      delete session.wakeTransfer
      this.active.delete(id)
      if (job.detached) {
        this.retries.delete(id)
        this.workbench.close(id)
      }
    })
    return job.done
  }
  detach(id) {
    const job=this.active.get(id)
    if (!job?.row || job.controller.signal.aborted || job.detached) return false
    job.detached=true
    this.center.progress(job,{detached:true})
    return true
  }
  async run(value, job, resumedItems) {
    const { id, upload } = value
    const { signal } = job.controller
    if (upload) requireUploadSupport(this.workbench.get(id, 'files').sftp)
    const batch = value.batch ? this.batches.take(id,value.batch,upload,value.policy) : null
    const items = resumedItems || (batch ? batch.items : await this.select(value,signal))
    if (!items.length) return { canceled: true, count: 0, total: 0 }
    if (items.length > 1000) throw new Error('每次最多选择 1000 个文件')
    this.center.consume(value.retry)
    this.retries.delete(id)
    this.center.begin(job,items)
    const errors = [], warnings = batch?.warnings || [], failed = [], failedParents = []
    const results = items.map(item => ({ path: item.remote, state: 'pending' }))
    let count = 0
    for (const [index, item] of items.entries()) {
      if (job.pause) await this.center.wait(job)
      if (signal.aborted) { failed.push(...items.slice(index)); break }
      const started = Date.now()
      let last = 0
      const progress = (bytes, size) => {
        const now = Date.now()
        if (last && bytes !== size && now - last < 120) return
        last = now
        const info = { id, key:job.row.key, path:item.remote, index:index+1, total:items.length, bytes, size,
          speed:Math.round(Math.max(0,bytes-startOffset)*1000/Math.max(100,now-started)) }
        this.emit({method:'workbench/transfer',params:info})
        this.center.progress(job,{...info,count})
      }
      const startOffset = item.point?.stage ? item.point.offset : 0
      try {
        job.transferring = true
        if (!item.point?.stage) item.point={}
        if (item.directory) progress(0,0)
        if (failedParents.some(path=>item.remote.startsWith(path+'/'))) throw new Error('上级目录未创建，已跳过')
        const options = { progress, signal, version: item.version, overwrite: item.overwrite, point:item.point, remoteStamp:item.stamp,
          wait:()=>this.center.wait(job), disconnected:()=>!this.workbench.sessions.has(id) }
        const result = item.tree ? await transferTreeItem(this.workbench,id,item,upload,options)
          : await this.workbench.transfer(id, item.remote, item.local, upload, options)
        count++
        results[index].state = result.warning ? 'warning' : 'completed'
        if (result.warning) warnings.push(item.remote + ' · ' + result.warning)
      } catch (error) {
        if (item.directory) failedParents.push(item.remote)
        failed.push(item)
        results[index].state = signal.aborted ? 'cancelled' : 'failed'
        if (error !== signal.reason) errors.push(item.remote + ' · ' + error.message)
        if (!this.workbench.sessions.has(id)) { failed.push(...items.slice(index + 1)); break }
      } finally { job.transferring = false }
    }
    const retry = failed.length && !job.revoked && this.workbench.sessions.has(id) ? randomUUID() : null
    if (failed.length && job.revoked) warnings.push('连接配置已变化，传输已停止，请重新核对服务器和文件。')
    else if (failed.length && !retry) warnings.push(job.session.version?'连接已断开，10 分钟内可在传输中心核对后重试。':'连接已断开，重连后请重新选择未完成的文件。')
    if (retry) this.retries.set(id, { token: retry, items: failed, upload, expires: Date.now() + 600000 })
    const result={ key:job.row.key, completed: count === items.length, canceled: signal.aborted && count < items.length, total: items.length, count, errors, warnings, retry, results }
    this.center.finish(job,result,job.revoked?[]:failed)
    return result
  }
  async cancel(id) {
    const job = this.active.get(id)
    if (!job) return
    if (!job.controller.signal.aborted) {
      job.controller.abort(new Error('已取消传输'))
      this.center.wake(job)
      this.center.progress(job,{state:'cancelling'})
      // Normally let in-flight chunks finish and retire the staging file.
      // A silent peer must not keep the app stuck in "cancelling" forever.
      if (job.transferring) job.timeout = setTimeout(() => {
        if (this.active.get(id) === job && job.transferring) this.workbench.close(id)
      }, this.cancelGraceMs)
    }
    await job.done.catch(() => {})
  }
  cancelAll() {
    this.center.abortConnections()
    return Promise.all([...this.active.keys()].map(id => this.cancel(id)))
  }
  async close(id) {
    if (this.writes.has(id)) throw new Error('正在写入文件，请稍后再关闭')
    const job=this.active.get(id)
    if (job?.detached) return
    if (job && !this.workbench.sessions.has(id)) {
      this.center.wake(job)
      await job.done.catch(()=>{})
    } else await this.cancel(id)
    this.retries.delete(id)
    this.workbench.close(id)
  }
}
module.exports = { FileJobs, downloadName }
