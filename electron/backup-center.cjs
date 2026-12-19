const fs = require('node:fs/promises')
const { join, dirname, resolve } = require('node:path')
const { randomBytes, randomUUID, createHash, createCipheriv, createDecipheriv } = require('node:crypto')
const { valid, gt } = require('semver')
const { validateServer, replaceFile } = require('./store.cjs')

const DAY = 86400000
const MAX_BYTES = 128 * 1024 * 1024
const currentFormat = 1
const legacy = /^before-([0-9A-Za-z.-]+)-(\d{13})\.json$/
const encrypted = /^(manual|daily|upgrade|previous)-([0-9a-f-]{36}|[0-6])\.slbk$/
const digest = bytes => createHash('sha256').update(bytes).digest('hex')
const object = value => value && typeof value === 'object' && !Array.isArray(value)
const invalid = () => { throw new Error('台账结构损坏或版本不兼容') }

function validateLedger(data, directory) {
  if (!object(data) || !Array.isArray(data.servers) || !Array.isArray(data.history) ||
      (data.schemaVersion !== undefined && data.schemaVersion !== currentFormat)) invalid()
  for (const key of ['groups','schedules','runs','fileTrash','fileBackups','audit']) {
    if (data[key] !== undefined && (!Array.isArray(data[key]) || data[key].some(v => !object(v)))) invalid()
  }
  for (const key of ['scheduler','inspectionWatch','attachments','chatThreads','copilotSessions','updates','desktop']) {
    if (data[key] !== undefined && !object(data[key])) invalid()
  }
  const ids = new Set()
  for (const server of data.servers) {
    if (!server?.id || ids.has(server.id)) invalid()
    try { validateServer(server) } catch { invalid() }
    ids.add(server.id)
  }
  if (data.history.some(e => !object(e)) || data.groups?.some(g => !g.id || typeof g.name !== 'string') ||
      data.runs?.some(r => !r.id || typeof r.status !== 'string') ||
      data.schedules?.some(t => !t.id || !Array.isArray(t.serverIds) || !object(t.rule) || typeof t.name !== 'string')) invalid()
  for (const record of [...(data.runs||[]),...(data.schedules||[]),...data.history]) {
    if (record.targets!==undefined && (!Array.isArray(record.targets) || record.targets.some(t=>!t?.id))) invalid()
    if (record.serverIds!==undefined && (!Array.isArray(record.serverIds) || record.serverIds.some(id=>typeof id!=='string'))) invalid()
  }
  if (data.scheduler?.updateResume && !Array.isArray(data.scheduler.updateResume)) invalid()
  if (data.serviceFollows!==undefined && (!Array.isArray(data.serviceFollows) || data.serviceFollows.length>256 ||
      data.serviceFollows.some(group=>!group?.target?.id || typeof group.target.version!=='string' ||
        typeof group.target.authorizationId!=='string' || !Number.isInteger(group.count) || group.count<1 ||
        group.count>32 || typeof group.sealed!=='string' || !group.sealed || group.sealed.length>2000000) ||
      data.serviceFollows.reduce((n,group)=>n+group.count,0)>256 ||
      new Set(data.serviceFollows.map(group=>group.target.id)).size!==data.serviceFollows.length)) invalid()
  const watch = data.inspectionWatch
  if (watch?.actions !== undefined && (!Array.isArray(watch.actions) || watch.actions.some(row =>
    !object(row) || typeof row.key !== 'string' || row.key.length > 2048 || typeof row.id !== 'string' ||
    !Number.isSafeInteger(row.at) || (row.sealed !== undefined && (typeof row.sealed !== 'string' || row.sealed.length > 16384)) ||
    (row.stage ? !['open','working','review'].includes(row.stage) :
      !['clear','high','between','missing','unknown','repeated'].includes(row.verdict))))) invalid()
  if (watch && (!Array.isArray(watch.plans) || !Array.isArray(watch.events) ||
    !Number.isSafeInteger(watch.sequence) || !Number.isSafeInteger(watch.version) ||
    watch.plans.some(p => !p?.id || !Array.isArray(p.targets) ||
      (p.silences!=null && (!Array.isArray(p.silences) || p.silences.some(w=>!object(w)||!Number.isSafeInteger(w.start)||!Number.isSafeInteger(w.end)))) ||
      p.targets.some(t => !t?.id || !object(t.rules) || Object.values(t.rules).some(r => !object(r)))) ||
    watch.events.some(e => !object(e) || (e.samples!=null && (!Array.isArray(e.samples) || e.samples.some(p=>!object(p))))))) invalid()
  for (const [id, a] of Object.entries(data.attachments || {})) {
    if (!object(a) || a.id !== id || !/^[a-z0-9-]{1,64}$/i.test(id) ||
        !/^[a-z0-9-]{1,64}$/i.test(a.conversationId) || typeof a.path !== 'string' ||
        !['.txt','.jpg','.png','.gif','.webp'].some(ext => resolve(a.path) === resolve(directory, 'attachments', a.conversationId, id+ext))) invalid()
  }
  return data
}

// Never reuse the narrow exception granted to queued work during a live upgrade.
// A historical snapshot cannot prove a command has not run since it was taken.
function historicalState(snapshot, at) {
  const data = structuredClone(snapshot)
  data.schemaVersion = currentFormat
  data.scheduler = { paused: true }
  // A backup never grants unattended access to an old service selection.
  for (const group of data.serviceFollows || []) group.restored = true
  for (const run of data.runs || []) if (['running','queued','waiting'].includes(run.status)) {
    Object.assign(run, { status: 'interrupted', endedAt: at, error: '从历史备份恢复，结果待核对。任务不会自动执行。' })
  }
  for (const t of data.schedules || []) {
    t.enabled = false
    t.nextRunAt = null
    t.needsReview = true
  }
  for (const plan of data.inspectionWatch?.plans || []) {
    plan.enabled = false
    delete plan.silences
    plan.revision = randomUUID()
    for (const target of plan.targets) {
      target.invalid = true
      target.rules = {}
      delete target.last
    }
  }
  for (const s of data.servers) {
    Object.assign(s, validateServer(s))
    delete s.lastConnection
    delete s.lastHardware
  }
  data.history.unshift({ id: randomUUID(), at, kind: 'recovery', title: '从本机备份恢复', detail: '调度已暂停。请核对服务器、巡检和任务，再分别启用。' })
  data.history = data.history.slice(0,500)
  return data
}

async function exists(file) {
  try { return (await fs.stat(file)).isFile() } catch { return false }
}

async function atomic(file, bytes) {
  const temp = file + '.' + randomUUID() + '.tmp'
  const fd = await fs.open(temp, 'wx', 0o600)
  try { await fd.writeFile(bytes); await fd.sync() } finally { await fd.close() }
  await replaceFile(temp, file)
}

// Encrypt large data with a per-snapshot key. Only the small key goes through
// the OS key store. Bind metadata to the ciphertext, including the slot name.
function seal(bytes, name, version, at, vault) {
  if (!vault.isEncryptionAvailable()) throw new Error('系统加密不可用，未写入备份')
  const key = randomBytes(32), iv = randomBytes(12)
  const meta = { format:currentFormat, name, version, at, iv:iv.toString('base64'),
    key:vault.encryptString(key.toString('base64')).toString('base64') }
  const cipher = createCipheriv('aes-256-gcm',key,iv)
  cipher.setAAD(Buffer.from(JSON.stringify(meta)))
  const content = Buffer.concat([cipher.update(bytes),cipher.final()]).toString('base64')
  return Buffer.from(JSON.stringify({ meta, content, tag:cipher.getAuthTag().toString('base64') }))
}
function unseal(raw, name, vault) {
  const { meta, content, tag } = JSON.parse(raw)
  if (meta?.format !== currentFormat || meta.name !== name || !Number.isSafeInteger(meta.at) ||
      !valid(meta.version) || !vault.isEncryptionAvailable()) invalid()
  const key = Buffer.from(vault.decryptString(Buffer.from(meta.key,'base64')), 'base64')
  const cipher = createDecipheriv('aes-256-gcm',key,Buffer.from(meta.iv,'base64'))
  cipher.setAAD(Buffer.from(JSON.stringify(meta)))
  const auth = Buffer.from(tag,'base64')
  if (auth.length !== 16) invalid()
  cipher.setAuthTag(auth)
  return { meta, bytes:Buffer.concat([cipher.update(Buffer.from(content,'base64')),cipher.final()]) }
}

class BackupCenter {
  constructor(file, version, vault, clock=Date.now) {
    this.file = file
    this.root = dirname(file)
    this.dir = join(this.root, 'update-backups')
    this.version = version
    this.vault = vault
    this.clock = clock
    this.queue = Promise.resolve()
    this.error = ''
  }
  exclusive(fn) {
    const job = this.queue.then(fn)
    this.queue = job.catch(()=>{})
    return job
  }
  async names() {
    try {
      const entries = await fs.readdir(this.dir,{withFileTypes:true})
      return entries.filter(e => e.isFile() && (encrypted.test(e.name) || legacy.test(e.name))).map(e => e.name)
    } catch (e) { if (e.code === 'ENOENT') return []; throw e }
  }
  async preflight() {
    try {
      const info = await fs.lstat(this.file)
      if (!info.isFile() || info.size > MAX_BYTES) invalid()
      validateLedger(JSON.parse(await fs.readFile(this.file,'utf8')),this.root)
    } catch (e) {
      if (e.code === 'ENOENT' && !(await this.names()).length) return ''
      return e.code === 'ENOENT' ? '本机台账缺失，已找到历史备份。' : '本机台账无法读取或未通过完整性检查。原始文件尚未更改。'
    }
    return ''
  }
  async write(name, bytes) {
    if (bytes.length > MAX_BYTES) throw new Error('台账超过备份大小限制，未替换原文件')
    await fs.mkdir(this.dir, {recursive:true,mode:0o700})
    const raw = seal(bytes,name,this.version,this.clock(),this.vault)
    if (!unseal(raw,name,this.vault).bytes.equals(bytes)) invalid()
    const path = join(this.dir,name)
    await atomic(path,raw)
    if (!(await fs.readFile(path)).equals(raw)) throw new Error('备份回读校验失败')
    return name
  }
  create(data, kind='manual') {
    return this.exclusive(async () => {
      if (!['manual','daily','upgrade'].includes(kind)) invalid()
      const copy = structuredClone(validateLedger(data,this.root))
      if (copy.scheduler) delete copy.scheduler.updateResume
      const slot = kind === 'daily' ? Math.floor(this.clock()/DAY)%7 : randomUUID()
      const name = kind+'-'+slot+'.slbk'
      if (kind === 'daily') {
        if (!copy.servers.length && !copy.history.length && !copy.schedules?.length && !copy.runs?.length) return
        const prior = await this.decode(name).catch(()=>null)
        if (prior && Math.floor(prior.at/DAY) === Math.floor(this.clock()/DAY)) return
      }
      const saved = await this.write(name,Buffer.from(JSON.stringify(copy)))
      this.error = ''
      return saved
    })
  }
  async decode(name) {
    const old = legacy.exec(name), current = encrypted.exec(name)
    if (!old && !current) throw new Error('无效的备份编号')
    const path = join(this.dir,name)
    const info = await fs.lstat(path)
    if (!info.isFile() || info.size > MAX_BYTES*1.4) invalid()
    const raw = await fs.readFile(path)
    const {meta,bytes} = old ? {meta:{version:old[1],at:Number(old[2])},bytes:raw} : unseal(raw,name,this.vault)
    if (!valid(meta.version) || gt(meta.version,this.version)) throw new Error('请使用兼容的新版本恢复此备份')
    const data = validateLedger(JSON.parse(bytes),this.root)
    return { name, token:digest(raw), version:meta.version, at:meta.at, data,
      kind:old ? 'legacy' : current[1], servers:data.servers.length, tasks:data.schedules?.length || 0,
      plans:data.inspectionWatch?.plans.length || 0, pending:(data.runs || []).filter(r => ['running','waiting','queued'].includes(r.status)).length }
  }
  async list() {
    const snapshots=[]
    for (const name of await this.names()) {
      try {
        const {data,token,...summary} = await this.decode(name)
        snapshots.push(summary)
      } catch (e) {
        snapshots.push({name, unreadable:true, problem:e.message?.startsWith('请使用兼容') ? e.message : '文件损坏、格式不兼容或当前账户无法解密'})
      }
    }
    return { snapshots:snapshots.sort((a,b)=>(b.at||0)-(a.at||0)), error:this.error }
  }
  async preview(name) {
    const { data, ...summary } = await this.decode(name)
    const missing = { keys:0, hosts:0, attachments:0 }
    const servers=[]
    for (const s of data.servers) {
      const key = !!s.privateKeyPath && !await exists(s.privateKeyPath)
      const host = !!s.knownHostsPath && !await exists(s.knownHostsPath)
      if (key) missing.keys++
      if (host) missing.hosts++
      servers.push({ name:s.name, status:key?'需重新绑定私钥':host?'需核对指纹文件':s.configStatus==='draft'?'待补全':'需核对连接' })
    }
    for (const a of Object.values(data.attachments || {})) if (!await exists(a.path)) missing.attachments++
    return {...summary,missing,inventory:servers,tasksList:(data.schedules||[]).map(t=>t.name),
      planNames:(data.inspectionWatch?.plans||[]).map(p=>p.name),
      authFile:await exists(join(this.root,'codex','auth.json')),
      conversations:Object.keys(data.chatThreads||{}).length}
  }
  restore(name,token) {
    return this.exclusive(async () => {
      if (this.restored) throw new Error('已经恢复，请重新启动应用')
      const snapshot = await this.decode(name)
      if (snapshot.token !== token) throw new Error('预览后备份已变化，请重新核对')
      const data = historicalState(snapshot.data,new Date(this.clock()).toISOString())
      validateLedger(data,this.root)
      const readCurrent = async () => {
        try {
          const info = await fs.lstat(this.file)
          if (!info.isFile() || info.size > MAX_BYTES) invalid()
          return await fs.readFile(this.file)
        } catch(e) { if(e.code === 'ENOENT') return null; throw e }
      }
      const current = await readCurrent()
      if (current) await this.write('previous-'+randomUUID()+'.slbk',current)
      const unchanged = await readCurrent()
      if (current ? !unchanged?.equals(current) : unchanged) throw new Error('本机台账已变更，已停止恢复')
      await fs.mkdir(this.root,{recursive:true})
      const serialized = Buffer.from(JSON.stringify(data,null,2))
      if (serialized.length>MAX_BYTES) throw new Error('台账超过本机恢复大小限制，请保留备份')
      await atomic(this.file,serialized)
      this.restored = true
      return true
    })
  }
}
module.exports = { BackupCenter, historicalState, validateLedger, seal, unseal }
