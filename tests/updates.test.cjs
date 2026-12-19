const test = require('node:test')
const assert = require('node:assert/strict')
const { EventEmitter } = require('node:events')
const { Updates, eligible } = require('../electron/updates.cjs')
const { manifest, release } = require('./update-fixtures.cjs')
function setup(extra = {}) {
  const updater = new EventEmitter()
  updater.checkForUpdates = async () => ({isUpdateAvailable:true,updateInfo:{...manifest('0.10.0-alpha.3'),releaseNotes:'Update'}})
  updater.downloadUpdate = async () => { updater.emit('download-progress',{percent:75}) }
  let saved = {}, installs = 0, suspended = false
  const service = new Updates({ version:'0.10.0-alpha.2', installed:true, updater,
    store:{read:async()=>saved, update:async fn=>fn(saved)}, emit:()=>{},
    activity:()=>({tasks:0,operations:0,sessions:2}), confirm:async()=>true,
    verify:async()=>{}, suspend:()=>{suspended=true}, resume:async()=>{suspended=false}, install:async()=>{installs++}, ...extra })
  return {service,updater,get installs(){return installs},get suspended(){return suspended}}
}
test('channels compare semver and never downgrade', () => {
  assert.equal(eligible('0.10.0-alpha.10','0.10.0-alpha.2','alpha'),true)
  assert.equal(eligible('0.10.0-alpha.3','0.10.0-alpha.2','stable'),false)
  assert.equal(eligible('0.10.0','0.10.0-alpha.2','stable'),true)
  assert.equal(eligible('0.9.0','0.10.0-alpha.2','stable'),false)
  assert.equal(eligible('../../payload','0.10.0','alpha'),false)
})
test('a provider failure on Stable is not mistaken for an empty release channel', async () => {
  const {service,updater}=setup()
  try {
    await service.settings({channel:'stable',autoCheck:false})
    updater.checkForUpdates=async()=>{throw Object.assign(Error('unavailable'),{code:'ERR_UPDATER_INVALID_RELEASE_FEED'})}
    const result=await service.check()
    assert.equal(result.phase,'error')
    assert.equal(result.available,null)
  } finally {service.dispose()}
})
test('explicit installation waits for tasks, transfers and unsaved file edits', async () => {
  let activity={tasks:1,operations:1,sessions:2,fileEditorDirty:true}
  const f=setup({activity:()=>activity}), u=f.service
  try {
    await u.check();assert.equal(u.state.phase,'available');assert.equal(f.suspended,false)
    await u.download();assert.equal(u.state.phase,'ready');assert.equal(f.installs,0)
    assert.equal(f.updater.autoInstallOnAppQuit,false);assert.equal(f.updater.allowDowngrade,false)
    await u.requestInstall();assert.equal(u.state.phase,'waiting');assert.equal(u.blockNew,true)
    activity.tasks=0;await u.tryInstall();assert.equal(f.installs,0)
    activity.operations=0;await u.tryInstall();assert.equal(f.installs,0)
    activity.fileEditorDirty=false;await Promise.all([u.tryInstall(),u.tryInstall()]);assert.equal(f.installs,1)
  } finally {u.dispose()}
})
test('canceling installation confirmation does not suspend; cancel waiting restores work', async () => {
  const declined=setup({confirm:async()=>false});await declined.service.check();await declined.service.download();await declined.service.requestInstall();assert.equal(declined.suspended,false)
  const f=setup({activity:()=>({tasks:1,operations:0,sessions:0})}),u=f.service
  try {await u.check();await u.download();await u.requestInstall();await u.cancel();assert.equal(u.state.phase,'ready');assert.equal(f.suspended,false);assert.equal(u.blockNew,false)}finally{u.dispose()}
})
test('download and install failures remain recoverable without exposing error details', async () => {
  const f=setup({install:async()=>{throw Error('private local path')}}),u=f.service
  f.updater.downloadUpdate=async()=>{throw Error('private token')}
  await u.check();await u.download();assert.equal(u.state.phase,'error');assert.doesNotMatch(u.state.error,/private/)
  f.updater.downloadUpdate=async()=>{};await u.download();await u.requestInstall()
  assert.equal(u.state.phase,'ready');assert.equal(u.blockNew,false);assert.equal(f.suspended,false);u.dispose()
})
test('portable check excludes drafts and prereleases on stable; newer stable is chosen numerically', async () => {
  const f=setup({installed:false,fetch:async()=>Response.json([
    release('0.11.0-alpha.1'),{...release('0.12.0'),draft:true},release('0.10.0','Stable'), release('0.9.0')
  ])}),u=f.service
  await u.settings({channel:'stable',autoCheck:false});await u.check();assert.equal(u.state.available.version,'0.10.0')
  await assert.rejects(()=>u.download(),/安装版/);assert.equal(f.installs,0)
})
test('overlapping checks and settings cannot change an in-flight provider', async () => {
  const f=setup();let finish
  f.updater.checkForUpdates=()=>new Promise(resolve=>{finish=resolve})
  const first=f.service.check();await f.service.check();await assert.rejects(()=>f.service.settings({channel:'stable',autoCheck:true}),/当前更新/)
  finish({isUpdateAvailable:true,updateInfo:manifest('0.10.0-alpha.3')});await first
  f.service.dispose()
})

test('provider eligibility overrides a higher version during staged rollout', async () => {
  const {service,updater}=setup()
  updater.checkForUpdates=async()=>({isUpdateAvailable:false,updateInfo:manifest('1.0.0')})
  assert.equal((await service.check()).phase,'current')
  await assert.rejects(()=>service.download(),/请先检查/)
})

test('portable checks only offer matching, uploaded Windows assets and expose public digests', async () => {
  const wrong=release('1.1.0')
  wrong.assets[0].browser_download_url='https://example.com/elsewhere.zip'
  const pending=release('1.2.0')
  pending.assets[0].state='open'
  const {service}=setup({installed:false,fetch:async(url,options)=>{
    assert.equal(options.redirect,'error')
    assert.equal(options.credentials,'omit')
    return Response.json([wrong,pending,{...release('2.0.0'),assets:[]},release('0.10.0'),release('0.11.0')])
  }})
  const {available}=await service.check()
  assert.equal(available.version,'0.11.0')
  assert.equal(available.assets[0].sha256,'a'.repeat(64))
  assert.equal(available.assets[0].name,'NodeTern-0.11.0-x64.zip')
  assert.equal(available.url,'https://github.com/CrxzyChen/serverloom/releases/tag/v0.11.0')
})

test('installed checks fail closed on an ambiguous, inconsistent or redirected manifest', async () => {
  const {service,updater}=setup()
  const ok=manifest('1.0.0')
  for (const patch of [{tag:'v1.1.0'}, {packages:{x64:{}}}, {path:'other.exe'}, {sha512:'bad'},
    {files:[...ok.files,...ok.files]}, {files:[{...ok.files[0],size:0}]},
    {files:[{...ok.files[0],url:'https://example.com/setup.exe'}]}]) {
    updater.checkForUpdates=async()=>({isUpdateAvailable:true,updateInfo:{...ok,...patch}})
    assert.equal((await service.check()).phase,'error')
    assert.equal(service.state.available,null)
  }
})

test('cancel holds the download slot until settlement, ignores late success and retries with a fresh token',async()=>{
  const f=setup(), u=f.service
  await u.check()
  let settle,oldToken
  f.updater.downloadUpdate=token=>new Promise(resolve=>{settle=resolve;oldToken=token})
  const pending=u.download()
  f.updater.emit('download-progress',{percent:42,transferred:7})
  assert.equal(u.state.transferred,7)
  await u.cancel()
  assert.equal(oldToken.cancelled,true)
  assert.equal(u.state.phase,'canceling')
  await assert.rejects(()=>u.download())
  await assert.rejects(()=>u.settings({channel:'stable',autoCheck:false}))
  settle()
  assert.equal((await pending).phase,'available')
  f.updater.emit('download-progress',{percent:95,transferred:50})
  assert.equal(u.state.progress,0)
  f.updater.downloadUpdate=async token=>{assert.notEqual(token,oldToken);assert.equal(token.cancelled,false)}
  assert.equal((await u.download()).phase,'ready')
  assert.equal((await u.cancel()).phase,'available')
  await u.requestInstall()
  assert.equal(f.installs,0)
  assert.equal((await u.settings({channel:'stable',autoCheck:false})).available,null)
  assert.equal(u.state.checkedAt,null)
})

test('cancel while verifying prevents ready even when the hash settles successfully',async()=>{
  let resolve,signal
  const {service}=setup({verify:(_path,_asset,s)=>new Promise(done=>{resolve=done;signal=s})})
  await service.check()
  const download=service.download()
  await new Promise(setImmediate)
  await service.cancel()
  assert.equal(signal.aborted,true)
  resolve()
  assert.equal((await download).phase,'available')
})

test('pending settings save cannot be overtaken by automatic checks and failed writes restore prior state',async()=>{
  let fail
  const {service}=setup({store:{update:()=>new Promise((_,reject)=>{fail=reject})}})
  await service.check()
  const save=service.settings({channel:'stable',autoCheck:false})
  service.automatic()
  assert.equal((await service.check()).phase,'saving')
  fail(Error('sensitive path'))
  await assert.rejects(()=>save,/未能保存/)
  assert.equal(service.state.phase,'available')
  assert.equal(service.state.channel,'alpha')
})

test('a changed installer after backup releases the scheduler without invoking installation',async()=>{
  const order=[]
  const f=setup({prepare:async()=>order.push('snapshot'),verify:async()=>{
    order.push('hash')
    if(order.length>1) throw Error('private cache path')
  }})
  const u=f.service
  await u.check();await u.download();await u.requestInstall()
  assert.deepEqual(order,['hash','snapshot','hash'])
  assert.equal(f.installs,0)
  assert.equal(f.suspended,false)
  assert.equal(u.blockNew,false)
  assert.equal(u.state.phase,'error')
  assert.equal(u.state.available,null)
  assert.doesNotMatch(u.state.error,/private/)
  assert.equal((await u.check()).phase,'available')
  u.dispose()
})

test('canceling a wait cannot race a new install while resume is pending',async()=>{
  let finish
  const f=setup({activity:()=>({tasks:1}),resume:()=>new Promise(resolve=>{finish=resolve})})
  const u=f.service
  await u.check();await u.download();await u.requestInstall()
  const cancel=u.cancel()
  assert.equal(u.state.phase,'resuming')
  await u.tryInstall();await u.requestInstall()
  assert.equal(f.installs,0)
  finish();await cancel
  assert.equal(u.state.phase,'ready')
  u.dispose()
})

test('a new edit during verification prevents the handoff and releases the queue',async()=>{
  let dirty = false
  const f = setup({ activity: () => ({ fileEditorDirty: dirty }), prepare: async () => { dirty = true } })
  const u = f.service
  await u.check(); await u.download(); await u.requestInstall()
  assert.equal(f.installs, 0)
  assert.equal(u.state.phase, 'ready')
  assert.equal(f.suspended, false)
  assert.match(u.state.error, /编辑/)
  u.dispose()
})

test('ordinary quit while preparing a backup cannot invoke installation',async()=>{
  let done
  const f = setup({ prepare: () => new Promise(resolve => { done = resolve }) })
  const u = f.service
  await u.check(); await u.download()
  const pending = u.requestInstall()
  await new Promise(setImmediate)
  u.dispose()
  done(); await pending
  assert.equal(f.installs, 0)
  assert.ok(!u.handingOff)
})

test('portable review uses only the main picker and emits no local paths or hashes on failure',async()=>{
  const data = release('0.11.0')
  const snapshots = []
  let choice
  const {service} = setup({ installed:false, fetch:async()=>Response.json([data]),
    pickFile:async()=>choice, emit:state=>snapshots.push(state) })
  await assert.rejects(()=>service.verifyFile())
  await service.check()
  await service.verifyFile('ignored.zip')
  assert.equal(service.state.error, '')
  assert.equal(service.state.verified, '')
  choice = require('node:path').join(__dirname, 'private-download-name.zip')
  await service.verifyFile()
  assert.match(service.state.error,/读取/)
  assert.doesNotMatch(JSON.stringify(snapshots),/private-download-name/)
  assert.equal(service.state.phase,'available')
  data.assets[0].digest = null
  await service.check()
  await assert.rejects(()=>service.verifyFile())
})

test('portable hashing is cancelable and checks bytes even when the size is unchanged',async()=>{
  const { mkdtemp, writeFile } = require('node:fs/promises')
  const { join } = require('node:path')
  const { createHash } = require('node:crypto')
  const dir = await mkdtemp(join(require('node:os').tmpdir(), 'nodetern-verify-'))
  const path = join(dir, 'download (1).zip')
  const bytes = Buffer.alloc(256 * 1024, 23)
  await writeFile(path, bytes)
  const data = release('0.11.0'), asset = data.assets[0]
  asset.size = bytes.length
  asset.digest = 'sha256:' + createHash('sha256').update(bytes).digest('hex')
  let cancel = true
  const {service} = setup({
    installed:false, fetch:async()=>Response.json([data]), pickFile:async()=>path,
    emit:state=>{if(cancel && state.phase==='verifying' && state.progress>0) void service.cancel()}
  })
  await service.check()
  await service.verifyFile()
  assert.equal(service.state.verified, '')
  assert.equal(service.state.error, '')
  cancel = false
  assert.equal((await service.verifyFile()).verified,asset.name)
  bytes[0]++
  await writeFile(path, bytes)
  const result = await service.verifyFile()
  assert.equal(result.verified, '')
  assert.match(result.error,/不符/)
  await service.settings({channel:'stable',autoCheck:false})
  assert.equal(service.state.verified,'')
})

test('unavailable, malformed and oversized portable indexes do not report up to date',async()=>{
  for (const response of [new Response('[]',{status:429}), Response.json([{}]),
    new Response('[]',{headers:{'content-length':'5000000'}}),new Response(' '.repeat(4 * 1024 * 1024)+'[]')]) {
    const {service}=setup({installed:false,fetch:async()=>response})
    assert.equal((await service.check()).phase,'error')
    assert.equal(service.state.checkedAt,null)
  }
})
