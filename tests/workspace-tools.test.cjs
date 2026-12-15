const { test } = require('node:test')
const assert = require('node:assert/strict')

test('terminal startup isolates simultaneous sessions and keeps control events under byte pressure', async () => {
  const { openingBuffer } = await import('../src/lib/terminal-events.mjs')
  const early = openingBuffer('mine', 10)
  for (let i=0; i<3000; i++) early.push({ type:'data', id:'other', requestId:'another', data:'noise' })
  early.push({ type:'data', id:'s', requestId:'mine', data:'欢迎$ ' })
  assert.deepEqual(early.take('s'), { data:'欢迎$ ', truncated:false, error:'', closed:false })
  early.push({ type:'error', id:'s', requestId:'mine', message:'offline' })
  early.push({ type:'closed', id:'s', requestId:'mine' })
  early.push({ type:'data', id:'s', requestId:'mine', data:'提示符' })
  assert.deepEqual(early.take('s'), { data:'提示符', truncated:true, error:'offline', closed:true })
})

test('directory drafts quote metacharacters, never include a submit key, and reject terminal escapes', async () => {
  const { cdDraft, fileDestination } = await import('../src/lib/file-workspace.mjs')
  assert.equal(cdDraft("/tmp/a'b c"), "cd -- '/tmp/a'\\''b c'")
  for (const bad of ['../path', '/bad\r', '/bad\n', '/e\x1b', '/a\x03']) assert.throws(() => cdDraft(bad))
  assert.equal(fileDestination('/etc','notes',false),'/etc/notes')
  assert.equal(fileDestination('/etc','/tmp/notes',true),'/tmp/notes')
  for (const name of ['', '.', '..', '../file', 'a/b', '/root', '/bad\n']) assert.throws(() => fileDestination('/etc',name,false))
})

test('conflict region handles insertions, line endings and large pastes without an unbounded diff', async () => {
  const { changedRegion } = await import('../src/lib/file-workspace.mjs')
  const added = changedRegion('first\nnew\nlast', 'first\nlast')
  assert.equal(added.start,2)
  assert.deepEqual(added.local.lines,['new'])
  assert.equal(added.remote.count,0)
  assert.equal(changedRegion('a\r\nb','a\nb').endingsOnly,true)
  assert.equal(changedRegion('x\n'.repeat(50000),'').local.lines.length,80)
})

const { connectionCheck, describe } = require('../electron/connection-check.cjs')
const { FileJobs, downloadName } = require('../electron/file-jobs.cjs')
const { Workbench } = require('../electron/workbench.cjs')
const { connectionVersion } = require('../electron/store.cjs')

test('system probe and each SSH subsystem use distinct checks, pin the server and release slots', async () => {
  const server = {id:'a',host:'a.invalid',authType:'sshAgent'}, version = connectionVersion(server)
  const wb = new Workbench({read:async()=>({servers:[server]})},()=>{})
  const checks = []
  const basic = async () => {
    assert.equal(wb.available, 11)
    checks.push('basic')
    return {status:'passed'}
  }
  wb.connect = async (slot, id, cols, rows, quiet, expected, options) => {
    assert.ok(quiet && options.probe)
    assert.equal(expected, version)
    checks.push(slot.kind)
    if (slot.kind === 'files') throw new Error('subsystem denied')
    return {id:slot.id}
  }
  const run = kind => connectionCheck(wb,'a',version,kind,new AbortController().signal,basic)
  assert.equal((await run('basic')).status,'passed')
  assert.equal((await run('ssh')).status,'passed')
  assert.match((await run('files')).message,/SFTP/)
  assert.deepEqual(checks,['basic','ssh','files'])
  assert.equal(wb.available,12)
  assert.match(describe(new Error('Authentication failed'),'ssh','sshAgent'),/Agent/)
  assert.match(describe(new Error('Host key verification failed'),'ssh'),/指纹/)
  server.host='changed.invalid'
  await assert.rejects(run('ssh'),/配置已变化/)
})

test('download names cannot escape the directory, alias a device or open an alternate stream', () => {
  assert.equal(downloadName('/var/log/app.log'),'app.log')
  for (const path of ['/etc/a\\b','/x:y','/nul.txt','/LPT1','/bad.','/bad?file','/directory/..']) assert.throws(()=>downloadName(path))
})

test('batch transfers report partial success and retry only failed items on the original session', async () => {
  const events = [], calls = []
  const wb = new Workbench({},()=>{})
  wb.sessions.set('s',{kind:'files'})
  wb.transfer = async (id,path,local,upload,{progress}) => {
    calls.push([path,local])
    progress(10,20)
    if (calls.length===2) throw new Error('temporary')
    return {completed:true,warning:calls.length===1?'未保存记录':''}
  }
  const dialogs = { showOpenDialog:async()=>({filePaths:['a','b','c']}) }
  const jobs = new FileJobs(wb,dialogs,()=>null,e=>events.push(e.params))
  const value = {id:'s',path:'/original',upload:true}
  const result = await jobs.start(value)
  assert.equal(result.count,2)
  assert.equal(result.errors.length,1)
  assert.equal(result.warnings.length,1)
  assert.deepEqual(result.results.map(item=>item.state),['warning','failed','completed'])
  assert.deepEqual(result.results.map(item=>item.path),['/original/a','/original/b','/original/c'])
  assert.equal(events[1].path,'/original/b')
  assert.equal(events[1].bytes,10)
  const retry = { ...value, path:'/moved', retry:result.retry }
  assert.equal((await jobs.start(retry)).completed,true)
  assert.deepEqual(calls.map(c=>c[0]),['/original/a','/original/b','/original/c','/original/b'])
  await assert.rejects(jobs.start(retry),/失效/)
  assert.equal(jobs.busy,false)
})

test('a cancelled transfer drains before its tab closes, without touching another session', async () => {
  const wb = new Workbench({},()=>{})
  for (const id of ['s','other']) wb.sessions.set(id,{kind:'files'})
  let writes=0, started
  const ready = new Promise(resolve => { started=resolve })
  wb.transfer = async (_,path,local,upload,{signal}) => {
    writes++
    started()
    await new Promise((_,reject)=>signal.addEventListener('abort',()=>reject(signal.reason),{once:true}))
  }
  const jobs = new FileJobs(wb,{showOpenDialog:async()=>({filePaths:['a','b']})},()=>null,()=>{})
  const task = jobs.start({id:'s',upload:true,path:'/etc'})
  await ready
  assert.equal(jobs.busy,true)
  await jobs.close('s')
  assert.equal((await task).canceled,true)
  assert.equal(writes,1)
  assert.equal(jobs.busy,false)
  assert.equal(wb.sessions.size,1)
  assert.ok(wb.sessions.has('other'))
  await jobs.write('other',async()=>assert.rejects(jobs.close('other'),/正在写入/))
  assert.equal(jobs.busy,false)
})
