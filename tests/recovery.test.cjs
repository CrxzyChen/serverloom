const test = require('node:test')
const assert = require('node:assert/strict')
const { mkdtemp, writeFile, readFile, mkdir } = require('node:fs/promises')
const {tmpdir}=require('node:os')
const {join}=require('node:path')
const { BackupCenter, validateLedger, historicalState, seal }=require('../electron/backup-center.cjs')
const { Store }=require('../electron/store.cjs')
const { Scheduler }=require('../electron/scheduler.cjs')
const { InspectionWatch }=require('../electron/inspection-watch.cjs')
const {version}=require('../package.json')

const vault={isEncryptionAvailable:()=>true,encryptString:s=>Buffer.from(s),decryptString:b=>b.toString()}
const start=Date.parse('2026-12-10T08:00:00Z')
const sample=()=>({servers:[{id:'alpha',name:'Alpha test',host:'example.invalid',authType:'sshAgent',port:22,user:'tester'}],
  groups:[],history:[],scheduler:{paused:false,updateResume:['manual']},
  schedules:[{id:'one',name:'Due',enabled:true,serverIds:['alpha'],rule:{type:'interval',minutes:1,at:new Date(start).toISOString()},nextRunAt:new Date(start).toISOString(),missedPolicy:'once'}],
  runs:['queued','running','waiting','completed'].map((status,i)=>({id:i?'test'+i:'manual',status,source:'manual'})),
  inspectionWatch:{plans:[{id:'p',revision:'v',name:'main',enabled:true,intervalMinutes:1,nextAt:1,targets:[{id:'alpha',rules:{}}]}],version:1,sequence:0,readThrough:0,events:[]}})
async function fixture() {
  const root=await mkdtemp(join(tmpdir(),'sl-recovery-')), file=join(root,'servers.json')
  const center=new BackupCenter(file,version,vault,()=>start)
  return {center,root,file}
}

test('encrypted snapshots exclude credentials, command text and queue markers from the preview',async()=>{
  const {center,root}=await fixture()
  const data=sample()
  data.history.push({detail:'synthetic-private-data'})
  data.servers[0].authType='privateKey'
  data.servers[0].privateKeyPath=join(root,'fixture-missing')
  const name=await center.create(data)
  const raw=await readFile(join(center.dir,name),'utf8')
  assert.doesNotMatch(raw,/example\.invalid|Alpha test|synthetic-private-data/)
  const decoded=await center.decode(name)
  assert.equal(decoded.data.scheduler.updateResume,undefined)
  assert.deepEqual(data.scheduler.updateResume,['manual'])
  const preview=await center.preview(name)
  assert.equal(preview.missing.keys,1)
  assert.equal(preview.pending,3)
  assert.doesNotMatch(JSON.stringify(preview),/synthetic-private-data|example\.invalid|fixture-missing/)
  assert.equal((await center.list()).snapshots.length,1)
  await assert.rejects(center.preview('../servers.json'),/无效/)
})
test('legacy restore archives current bytes and suppresses resume, catch-up and inspections across two boots',async()=>{
  const {center,file}=await fixture()
  const legacy='before-0.11.0-alpha.10-1797306751367.json'
  await mkdir(center.dir)
  await writeFile(join(center.dir,legacy),JSON.stringify(sample()))
  assert.match(await center.preflight(),/缺失/)
  await writeFile(file,JSON.stringify({servers:[],history:[{title:'original'}]}))
  const preview=await center.preview(legacy)
  await assert.rejects(center.restore(legacy,'not-previewed'),/已变化/)
  assert.equal(JSON.parse(await readFile(file)).history[0].title,'original')
  await center.restore(legacy,preview.token)
  const original=(await center.list()).snapshots.find(s=>s.kind==='previous')
  assert.equal((await center.decode(original.name)).data.history[0].title,'original')
  assert.equal(await center.preflight(),'')
  for(let boot=0;boot<2;boot++) {
    const store=new Store(file),calls=[]
    const scheduler=new Scheduler(store,async r=>calls.push(r.id))
    const watch=new InspectionWatch(store,{blocked:()=>false},{automatic:false})
    await watch.init()
    await scheduler.init()
    const state=await store.read()
    assert.deepEqual(state.runs.map(r=>r.status),['interrupted','interrupted','interrupted','completed'])
    assert.deepEqual(state.scheduler,{paused:true})
    assert.equal(state.schedules[0].enabled,false)
    assert.equal(watch.snapshot().stats.invalid,1)
    assert.equal(watch.snapshot().stats.enabled,0)
    await scheduler.pause(false)
    await assert.rejects(scheduler.enable('one',true),/重新保存/)
    await assert.rejects(scheduler.runNow('one'),/重新保存/)
    await scheduler.tick()
    assert.deepEqual(calls,[])
    await scheduler.pause(true)
    await scheduler.shutdown()
    watch.shutdown()
  }
})
test('encrypted snapshots fail closed for modified contents, swapped slots, wrong OS account and future releases',async()=>{
  const {center,file}=await fixture()
  const name=await center.create(sample())
  const original=await readFile(join(center.dir,name))
  const bad=JSON.parse(original)
  bad.meta.at++
  await writeFile(join(center.dir,name),JSON.stringify(bad))
  await assert.rejects(center.preview(name))
  await writeFile(join(center.dir,'daily-3.slbk'),original)
  await assert.rejects(center.preview('daily-3.slbk'))
  await writeFile(join(center.dir,name),seal(Buffer.from(JSON.stringify(sample())),name,'99.0.0',start,vault))
  await assert.rejects(center.preview(name),/新版本/)
  await writeFile(join(center.dir,name),original)
  const locked=new BackupCenter(file,version,{isEncryptionAvailable:()=>false})
  assert.equal((await locked.list()).snapshots.every(s=>s.unreadable),true)
  await assert.rejects(locked.create(sample()),/系统加密/)
})
test('bad startup data survives a failed recovery and is retained before a successful recovery',async()=>{
  const {center,file}=await fixture()
  assert.equal(await center.preflight(),'')
  const name=await center.create(sample())
  await writeFile(file,'{corrupt')
  assert.match(await center.preflight(),/无法读取/)
  const preview=await center.preview(name)
  const write=center.write
  center.write=async()=>{throw new Error('Disk full')}
  await assert.rejects(center.restore(name,preview.token),/Disk full/)
  assert.equal(await readFile(file,'utf8'),'{corrupt')
  center.write=write
  await center.restore(name,preview.token)
  assert.ok((await center.list()).snapshots.some(s=>s.name.startsWith('previous-')&&s.unreadable))
  assert.equal(await center.preflight(),'')
})
test('daily backups rotate seven encrypted slots without losing manual backups',async()=>{
  const {center}=await fixture()
  const name=await center.create(sample())
  for(let day=0;day<10;day++){
    center.clock=()=>start+day*86400000
    await center.create(sample(),'daily')
    assert.equal(await center.create(sample(),'daily'),undefined)
  }
  const {snapshots}=await center.list()
  assert.equal(snapshots.length,8)
  assert.ok(snapshots.some(s=>s.name===name))
  assert.equal(snapshots.some(s=>s.unreadable),false)
})
test('schema and attachment binding are validated before recovery',()=>{
  const data=sample()
  for(const patch of [{servers:[null]},{servers:[...data.servers,...data.servers]},{history:null},{scheduler:[]},{schemaVersion:8},{inspectionWatch:{plans:null}},{attachments:{x:{id:'x',conversationId:'chat',path:join(tmpdir(),'external.txt')}}}]) {
    assert.throws(()=>validateLedger({...data,...patch},tmpdir()),/台账/)
  }
  assert.equal(historicalState(data,'clock').scheduler.updateResume,undefined)
  assert.ok(data.scheduler.updateResume)
})
