const { basename, join, posix } = require('node:path')
const { randomUUID } = require('node:crypto')
const { localVersion, sourceVersion, requireUploadSupport } = require('./file-transfer.cjs')
const { remotePath } = require('./workbench.cjs')

const { FileBatches, downloadName, transferTreeItem } = require('./file-batch.cjs')

class FileJobs {
  constructor(workbench, dialogs, parent, emit, { cancelGraceMs = 3000 } = {}) {
    this.cancelGraceMs = cancelGraceMs
    this.workbench = workbench
    this.batches = new FileBatches(workbench,dialogs,parent)
    this.dialogs = dialogs
    this.parent = parent
    this.emit = emit
    this.active = new Map()
    this.retries = new Map()
    this.writes = new Set()
  }
  get busy() { return this.active.size + this.writes.size > 0 }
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
  async select(value) {
    const { id, upload, retry } = value
    if (retry) {
      const previous = this.retries.get(id)
      if (!previous || previous.token !== retry || previous.upload !== upload || Date.now() >= previous.expires) throw new Error('重试已失效，请重新选择文件')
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
      return [{ local, remote, overwrite: true, version: await localVersion(local) }]
    }
    const names = paths.map(downloadName)
    if (new Set(names.map(name => name.toLowerCase())).size !== names.length) throw new Error('所选文件在 Windows 上重名，请分别下载')
    const choice = await this.dialogs.showOpenDialog(this.parent(), { title: '选择保存目录，已有文件将跳过', properties: ['openDirectory'] })
    if (choice.canceled) return []
    return paths.map((remote, i) => ({ local: join(choice.filePaths[0], names[i]), remote, overwrite: false }))
  }
  start(value) {
    const { id, upload } = value
    this.workbench.get(id, 'files')
    if (typeof upload !== 'boolean') throw new Error('无效的传输方向')
    if (this.active.has(id) || this.writes.has(id)) throw new Error('此标签有文件操作进行中')
    const controller = new AbortController()
    const job = { controller }
    this.active.set(id, job)
    job.done = this.run(value, job).finally(() => {
      clearTimeout(job.timeout)
      this.active.delete(id)
    })
    return job.done
  }
  async run(value, job) {
    const { id, upload } = value
    const { signal } = job.controller
    if (upload) requireUploadSupport(this.workbench.get(id, 'files').sftp)
    const batch = value.batch ? this.batches.take(id,value.batch,upload,value.policy) : null
    const items = batch ? batch.items : await this.select(value)
    if (!items.length) return { canceled: true, count: 0, total: 0 }
    if (items.length > 1000) throw new Error('每次最多选择 1000 个文件')
    this.retries.delete(id)
    const errors = [], warnings = batch?.warnings || [], failed = [], failedParents = []
    const results = items.map(item => ({ path: item.remote, state: 'pending' }))
    let count = 0
    for (const [index, item] of items.entries()) {
      if (signal.aborted) { failed.push(...items.slice(index)); break }
      const started = Date.now()
      let last = 0
      const progress = (bytes, size) => {
        const now = Date.now()
        if (last && bytes !== size && now - last < 120) return
        last = now
        this.emit({ method: 'workbench/transfer', params: {
          id, path: item.remote, index: index + 1, total: items.length, bytes, size,
          speed: Math.round(bytes * 1000 / Math.max(100, now - started))
        } })
      }
      try {
        job.transferring = true
        if (failedParents.some(path=>item.remote.startsWith(path+'/'))) throw new Error('上级目录未创建，已跳过')
        const options = { progress, signal, version: item.version, overwrite: item.overwrite }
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
    const retry = failed.length && this.workbench.sessions.has(id) ? randomUUID() : null
    if (failed.length && !retry) warnings.push('连接已断开，重连后请重新选择未完成的文件。')
    if (retry) this.retries.set(id, { token: retry, items: failed, upload, expires: Date.now() + 600000 })
    return { completed: count === items.length, canceled: signal.aborted && count < items.length, total: items.length, count, errors, warnings, retry, results }
  }
  async cancel(id) {
    const job = this.active.get(id)
    if (!job) return
    if (!job.controller.signal.aborted) {
      job.controller.abort(new Error('已取消传输'))
      // Normally let in-flight chunks finish and retire the staging file.
      // A silent peer must not keep the app stuck in "cancelling" forever.
      if (job.transferring) job.timeout = setTimeout(() => {
        if (this.active.get(id) === job && job.transferring) this.workbench.close(id)
      }, this.cancelGraceMs)
    }
    await job.done.catch(() => {})
  }
  cancelAll() { return Promise.all([...this.active.keys()].map(id => this.cancel(id))) }
  async close(id) {
    if (this.writes.has(id)) throw new Error('正在写入文件，请稍后再关闭')
    await this.cancel(id)
    this.retries.delete(id)
    this.workbench.close(id)
  }
}
module.exports = { FileJobs, downloadName }
