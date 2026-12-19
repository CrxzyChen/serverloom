const { prerelease } = require('semver')
const { eligible, installedArtifact, verifyInstaller, verifyPortableFile, portableRelease, RELEASES } = require('./update-artifacts.cjs')
const busyStates = new Set(['saving', 'checking', 'picking', 'verifying', 'downloading', 'canceling', 'ready', 'confirming', 'waiting', 'resuming', 'installing'])

function notes(value) {
  if (typeof value === 'string') return value.slice(0, 30000)
  if (Array.isArray(value)) return value.map(n => typeof n?.note === 'string' ? n.note : '').join('\n').slice(0, 30000)
  return ''
}

class Updates {
  constructor({ version, installed, updater, createUpdater, store, fetch, emit, activity, suspend, resume,
                prepare, install, confirm, pickFile, verify = verifyInstaller }) {
    Object.assign(this, { createUpdater, store, fetch, emit, activity, suspend, resume, prepare, install, confirm, pickFile, verify })
    const channel = prerelease(version)?.[0] === 'beta' ? 'beta' : prerelease(version) ? 'alpha' : 'stable'
    this.state = { version, installed, phase: 'idle', channel, autoCheck: true, available: null, progress: 0,
      transferred: 0, error: '', checkedAt: null, blockers: null, verified: '' }
    this.blockNew = false
    if (updater) this.useUpdater(updater)
  }
  useUpdater(updater) {
    this.updater = updater
    updater.logger = null
    updater.autoDownload = false
    updater.autoInstallOnAppQuit = false
    updater.disableWebInstaller = true
    updater.on('error', () => {}) // Also rejected by check/download. Never expose transport details.
    updater.on('download-progress', p => {
      if (updater !== this.updater || this.state.phase !== 'downloading' || !Number.isFinite(p.percent)) return
      this.set({ progress: Math.min(99, Math.max(0, Math.round(p.percent))),
        transferred: Number.isSafeInteger(p.transferred) && p.transferred > 0 ? p.transferred : 0 })
    })
  }
  snapshot() { return structuredClone(this.state) }
  set(value) { Object.assign(this.state, value); this.emit(this.snapshot()) }
  async init() {
    const preferences = (await this.store.read()).updates
    if (preferences) Object.assign(this.state, {
      channel: ['stable', 'beta', 'alpha'].includes(preferences.channel) ? preferences.channel : this.state.channel,
      autoCheck: preferences.autoCheck !== false
    })
    this.startTimer = setTimeout(() => this.automatic(), 30000); this.startTimer.unref?.()
    this.checkTimer = setInterval(() => this.automatic(), 6 * 3600000); this.checkTimer.unref?.()
    return this.snapshot()
  }
  automatic() {
    if (this.state.autoCheck && !busyStates.has(this.state.phase)) void this.check().catch(() => {})
  }
  async settings(value) {
    if (busyStates.has(this.state.phase)) throw new Error('请先完成或取消当前更新，再切换设置')
    if (!value || !['stable', 'beta', 'alpha'].includes(value.channel) || typeof value.autoCheck !== 'boolean') throw new Error('更新设置无效')
    const { channel, autoCheck } = value
    const previous = this.state.phase
    this.set({ phase: 'saving' })
    try {
      await this.store.update(d => { d.updates = { channel, autoCheck } })
    } catch {
      this.set({ phase: previous })
      throw new Error('未能保存更新设置，请重试')
    }
    if (channel === this.state.channel) this.set({ phase: previous, autoCheck })
    else this.set({ channel, autoCheck, available: null, phase: 'idle', error: '', verified: '', checkedAt: null, progress: 0, transferred: 0 })
    return this.snapshot()
  }
  async check() {
    if (busyStates.has(this.state.phase)) return this.snapshot()
    this.set({ phase: 'checking', error: '', verified: '', available: null, progress: 0, transferred: 0 })
    try {
      let info
      const { version, channel, installed } = this.state
      if (installed) {
        // A fresh instance also forces an on-disk cache check after a failed pre-install verification.
        if (this.createUpdater) this.useUpdater(this.createUpdater())
        this.updater.channel = channel === 'stable' ? 'latest' : channel
        this.updater.allowPrerelease = channel !== 'stable'
        this.updater.allowDowngrade = false // Setting channel enables downgrade implicitly.
        const result = await this.updater.checkForUpdates()
        if (!result?.updateInfo || typeof result.isUpdateAvailable !== 'boolean') throw Error('Missing update information')
        if (result.isUpdateAvailable) info = result.updateInfo
      } else info = await portableRelease(this.fetch, version, channel)
      let available = null
      if (info && eligible(info.version, version, channel)) {
        const assets = installed ? [installedArtifact(info)] : info.assets
        available = { version: info.version, notes: notes(info.releaseNotes), assets, url: RELEASES + '/tag/v' + info.version }
      }
      this.set({ phase: available ? 'available' : 'current', available, checkedAt: new Date().toISOString() })
    } catch (error) {
      if (error?.code === 'ERR_UPDATER_NO_PUBLISHED_VERSIONS' && ['beta', 'stable'].includes(this.state.channel)) {
        this.set({ phase: 'current', available: null, checkedAt: new Date().toISOString() })
      } else this.set({ phase: 'error', error: '无法检查更新，请检查网络或稍后重试；发布源可能尚未就绪。' })
    }
    return this.snapshot()
  }
  async verifyFile() {
    const { installed, available, phase } = this.state
    if (installed || phase !== 'available' || !available?.assets.some(a => a.sha256)) throw Error('请先检查便携版更新')
    this.set({ phase: 'picking', verified: '', error: '', progress: 0 })
    const controller = new AbortController()
    this.verification = controller
    let verified = '', error = ''
    try {
      const path = await this.pickFile()
      if (path && !controller.signal.aborted) {
        this.set({ phase: 'verifying' })
        verified = await verifyPortableFile(path, available.assets, controller.signal, progress => this.set({ progress })) || ''
        if (!verified) error = '文件类型、大小或 SHA-256 与当前发布记录不符，请核对版本或重新下载。'
      }
    } catch {
      error = '未能读取所选文件，请检查访问权限。'
    } finally {
      this.verification = null
      if (controller.signal.aborted) { error = ''; verified = '' }
      this.set({ phase: 'available', progress: 0, verified, error })
    }
    return this.snapshot()
  }
  async download() {
    if (!this.state.installed || !this.state.available || !['available', 'error'].includes(this.state.phase)) throw new Error('请先检查安装版更新')
    const token = new (require('electron-updater').CancellationToken)()
    const controller = new AbortController()
    this.stopDownload = () => { controller.abort(); token.cancel() }
    this.set({ phase: 'downloading', progress: 0, transferred: 0, error: '' })
    let downloaded = false
    try {
      await this.updater.downloadUpdate(token)
      downloaded = true
      controller.signal.throwIfAborted()
      await this.verify(this.updater.installerPath, this.state.available.assets[0], controller.signal)
      controller.signal.throwIfAborted()
      this.set({ phase: 'ready', progress: 100 })
    } catch {
      if (controller.signal.aborted) this.set({ phase: 'available', progress: 0, transferred: 0 })
      else if (downloaded) this.invalidCache()
      else this.set({ phase: 'error', error: '更新下载或校验失败，现有版本可继续使用。请重试下载。', progress: 0, transferred: 0 })
    } finally { this.stopDownload = null }
    return this.snapshot()
  }
  invalidCache() {
    this.set({ phase: 'error', available: null, progress: 0, transferred: 0, blockers: null,
      error: '安装包缺失或与发布清单不符，已停止更新。请重新检查更新。' })
  }
  async requestInstall() {
    if (this.state.phase !== 'ready') return this.snapshot()
    this.set({ phase: 'confirming', error: '' })
    try {
      if (!await this.confirm(this.activity()) || this.disposed) {
        this.set({ phase: 'ready' })
        return this.snapshot()
      }
      this.blockNew = true
      await this.suspend()
      this.set({ phase: 'waiting', blockers: this.activity() })
      this.waitTimer = setInterval(() => void this.tryInstall(), 1000); this.waitTimer.unref?.()
      await this.tryInstall()
    } catch {
      if (this.blockNew) await this.restore('未能准备更新，请重试。')
      else this.set({ phase: 'ready', error: '未能确认安装，请重试。' })
    }
    return this.snapshot()
  }
  async tryInstall() {
    if (this.state.phase !== 'waiting') return
    const blockers = this.activity()
    this.set({ blockers })
    if (blockers.tasks || blockers.operations || blockers.fileEditorDirty) return
    clearInterval(this.waitTimer)
    this.set({ phase: 'installing' })
    let verifying = false
    try {
      await this.prepare?.()
      verifying = true
      await this.verify(this.updater.installerPath, this.state.available.assets[0])
      verifying = false
      if (this.disposed) return
      // Edits can start while the backup or final hash is running.
      const latest = this.activity()
      if (latest.tasks || latest.operations || latest.fileEditorDirty) {
        await this.restore('出现新的任务、操作或未保存的编辑，请处理后重新确认安装。')
        return
      }
      this.handingOff = true
      await this.install(this.updater)
    } catch {
      this.handingOff = false
      if (!this.disposed) await this.restore('安装未启动，请重试或下载完整安装包。', verifying)
    }
  }
  async restore(error = '', invalid = false) {
    clearInterval(this.waitTimer)
    this.set({ phase: 'resuming', blockers: null })
    this.blockNew = false
    let warning = ''
    try { await this.resume() } catch { warning = '未能完整恢复任务调度，请核对任务队列。' }
    if (invalid) this.invalidCache()
    else this.set({ phase: 'ready', error })
    if (warning) this.set({ error: this.state.error + warning })
  }
  async cancel() {
    if (this.state.phase === 'verifying') {
      this.verification.abort()
    } else if (this.state.phase === 'downloading') {
      this.set({ phase: 'canceling' })
      this.stopDownload()
    } else if (this.state.phase === 'ready') {
      // Leave the updater's managed cache alone. No installer runs on ordinary quit.
      this.set({ phase: 'available', progress: 0, transferred: 0, error: '' })
    } else if (this.state.phase === 'waiting') await this.restore()
    else throw new Error('当前没有可取消的更新操作')
    return this.snapshot()
  }
  dispose() {
    this.disposed = true
    clearTimeout(this.startTimer); clearInterval(this.checkTimer); clearInterval(this.waitTimer)
    this.verification?.abort()
    this.stopDownload?.()
  }
}
module.exports = { Updates, eligible, RELEASES }
