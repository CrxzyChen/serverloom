const { test }=require('node:test')
const assert=require('node:assert/strict')
const fs=require('node:fs/promises')
const { resolve,join }=require('node:path')
const { Workbench }=require('../electron/workbench.cjs')
const { FileJobs }=require('../electron/file-jobs.cjs')
const { SftpFixture }=require('./fixtures/sftp.cjs')
const { connectionVersion,checkConnectionVersion }=require('../electron/store.cjs')

async function scenario(upload) {
  const server={id:'host',name:'lab',host:'test.invalid',port:22,user:'user'}
  const version=connectionVersion(server)
  const wb=new Workbench({read:async()=>({servers:[server]}),record:async()=>{}},()=>{})
  const files=new Map(),positions=[]
  function connect(id) {
    const sftp=new SftpFixture()
    sftp.files=files
    wb.sessions.set(id,{id,kind:'files',sftp,server,version})
    return sftp
  }
  const sftp=connect('first')
  wb.open=async(id,kind,c,r,q,v)=>{
    checkConnectionVersion(server,v)
    const s=connect('next')
    s.onWrite=(h,p)=>positions.push(p)
    s.onRead=(h,p)=>{if(!upload)positions.push(p)}
    return {id:'next',server:{...server,connectionVersion:v}}
  }
  const bytes=Buffer.alloc(802443)
  for(let i=0;i<bytes.length;i++)bytes[i]=i%253
  await fs.mkdir('artifacts',{recursive:true})
  const root=await fs.mkdtemp(resolve('artifacts/transfer-resume-'))
  const file=join(root,'payload')
  if(upload)await fs.writeFile(file,bytes)
  else sftp.put('/data/payload',bytes)
  const dialogs={showSaveDialog:async()=>({filePath:file}),showOpenDialog:async()=>({filePaths:[file]})}
  const jobs=new FileJobs(wb,dialogs,()=>null,()=>{})
  const begin=()=>jobs.start({id:'first',upload,path:upload?'/data':'/data/payload'})
  const drop=()=>{
    const stop=(handle,pos)=>{if(pos>=262144)wb.close('first')}
    if(upload)sftp.onWrite=stop
    else sftp.onRead=stop
  }
  const result=async()=>upload?sftp.at('/data/payload').data:fs.readFile(file)
  return {wb,jobs,bytes,begin,drop,root,file,result,server,files,positions,sftp}
}

for(const upload of [true,false]) {
  const label=upload?'upload':'download'
  test(label+' resumes a disconnected partial file at a verified offset and produces the exact bytes',{timeout:5000},async()=>{
    const {drop,begin,jobs,result,bytes,positions,wb}=await scenario(upload)
    drop()
    const partial=await begin()
    assert.equal(partial.count,0)
    const [row]=jobs.center.snapshot().items
    assert.equal(row.state,'failed')
    assert.equal(row.checkpoint,262144)
    assert.equal(row.canRetry,true)
    await jobs.center.control(row.key,'retry')
    const [done,previous]=jobs.center.snapshot().items
    assert.equal(done.state,'completed',JSON.stringify(done.errors))
    assert.equal(previous.canRetry,false)
    assert.ok(Math.min(...positions)>=(upload?262144:262144-16384))
    assert.deepEqual(await result(),bytes)
    assert.equal(wb.sessions.size,0)
    await assert.rejects(jobs.center.control(row.key,'retry'),/失效/)
  })
  test(label+' refuses mismatched identities and tampered partials',async()=>{
    const {drop,begin,jobs,root,files,server}=await scenario(upload)
    drop()
    await begin()
    const [row]=jobs.center.snapshot().items
    server.host='other.invalid'
    await assert.rejects(jobs.center.control(row.key,'retry'),/变化/)
    server.host='test.invalid'
    if(upload)files.get([...files.keys()].find(p=>p.endsWith('.part'))).data[0]=99
    else {
      const local=join(root,(await fs.readdir(root)).find(p=>p.endsWith('.part')))
      await fs.writeFile(local,'changed')
    }
    await jobs.center.control(row.key,'retry')
    const [attempt]=jobs.center.snapshot().items
    assert.equal(attempt.state,'failed')
    assert.match(attempt.errors.join(''),/断点/)
    if(upload)assert.ok(!files.has('/data/payload'))
    else assert.ok(!(await fs.readdir(root)).includes('payload'))
  })
}

test('a paused transfer can detach, close its tab, and complete in the background', {timeout:5000},async()=>{
  const {jobs,begin,sftp,wb,result,bytes}=await scenario(true)
  let paused
  const atPause=new Promise(resolve=>{paused=resolve})
  sftp.onWrite=()=>{
    sftp.onWrite=null
    const [row]=jobs.center.snapshot().items
    jobs.center.control(row.key,'pause').then(()=>paused(row.key))
  }
  const task=begin()
  const key=await atPause
  assert.equal(jobs.center.snapshot().items[0].state,'paused')
  assert.equal(jobs.detach('first'),true)
  await jobs.close('first')
  assert.ok(wb.sessions.has('first'))
  assert.equal(jobs.busy,true)
  await jobs.center.control(key,'resume')
  assert.equal((await task).completed,true)
  assert.equal(wb.sessions.size,0)
  assert.deepEqual(await result(),bytes)
})

test('cancelling while paused unblocks all workers and leaves the destination untouched',{timeout:5000},async()=>{
  const {jobs,begin,sftp,files}=await scenario(true)
  let paused
  const atPause=new Promise(resolve=>{paused=resolve})
  sftp.onWrite=()=>{
    sftp.onWrite=null
    const [row]=jobs.center.snapshot().items
    jobs.center.control(row.key,'pause').then(()=>paused(row.key))
  }
  const task=begin()
  const key=await atPause
  await jobs.center.control(key,'cancel')
  assert.equal((await task).canceled,true)
  assert.equal(files.size,0)
  assert.equal(jobs.busy,false)
})

test('selective retries use single-use choices, leave unselected jobs available and never replay successes',async()=>{
  const {jobs,sftp,root}=await scenario(false)
  const paths=['/data/one','/data/two','/data/three']
  jobs.dialogs.showOpenDialog=async()=>({filePaths:[root]})
  for(const path of paths)sftp.put(path,path)
  const read=sftp.read.bind(sftp)
  sftp.read=(handle,...args)=>{
    if(handle.path!==paths[0])return args.at(-1)(new Error('disconnect simulated'))
    read(handle,...args)
  }
  const first=await jobs.start({id:'first',paths,upload:false})
  assert.equal(first.count,1)
  const [row]=jobs.center.snapshot().items
  const [a,b]=jobs.center.choices(row.key)
  assert.deepEqual([a.path,b.path],paths.slice(1))
  for(const invalid of [[],[a.id,a.id],['/data/not-authorized'],[0]]) {
    await assert.rejects(jobs.center.control(row.key,'retry',invalid),/请选择|重新选择/)
  }
  await jobs.center.control(row.key,'retry',[b.id])
  assert.deepEqual(jobs.center.choices(row.key),[a])
  assert.equal(await fs.readFile(join(root,'three'),'utf8'),paths[2])
  assert.ok(!(await fs.readdir(root)).includes('two'))
  await assert.rejects(jobs.start({id:'first',upload:false,retry:first.retry}),/失效/)
  await assert.rejects(jobs.center.control(row.key,'retry',[b.id]),/重新选择/)
  await jobs.center.control(row.key,'retry')
  assert.equal(await fs.readFile(join(root,'two'),'utf8'),paths[1])
  assert.equal(jobs.center.snapshot().items.filter(item=>item.canRetry).length,0)
  assert.equal(jobs.center.snapshot().items.filter(item=>item.state==='completed').length,2)
})

test('reconnecting is cancellable from the queue and app exit, with no transfer started or stale replay',async()=>{
  const {jobs,drop,begin,wb}=await scenario(false)
  drop()
  await begin()
  const [row]=jobs.center.snapshot().items
  wb.open=async(id,kind,c,r,q,v,{signal})=>new Promise((resolve,reject)=>{
    signal.addEventListener('abort',()=>reject(signal.reason),{once:true})
  })
  for(const cancel of [()=>jobs.center.control(row.key,'cancel'),()=>jobs.cancelAll()]) {
    const pending=jobs.center.control(row.key,'retry')
    assert.equal(jobs.busy,true)
    assert.equal(jobs.center.snapshot().items[0].reopening,true)
    await assert.rejects(jobs.center.control(row.key,'retry'),/失效/)
    await cancel()
    await pending
    assert.equal(jobs.busy,false)
    assert.equal(jobs.center.snapshot().items.length,1)
    assert.equal(jobs.center.snapshot().items[0].canRetry,true)
  }
  jobs.center.rows[0].expires=1
  await assert.rejects(jobs.center.control(row.key,'retry'),/失效/)
  assert.equal(jobs.center.snapshot().items[0].canRetry,false)
})

test('a missing upload capability on reconnect does not consume the verified checkpoint',async()=>{
  const {jobs,drop,begin,wb,result,bytes}=await scenario(true)
  drop()
  await begin()
  const [row]=jobs.center.snapshot().items
  const connect=wb.open
  wb.open=async(...args)=>{
    const session=await connect(...args)
    wb.get(session.id).sftp._extensions={}
    return session
  }
  await assert.rejects(jobs.center.control(row.key,'retry'),/不支持/)
  assert.equal(wb.sessions.size,0)
  assert.equal(jobs.center.snapshot().items[0].canRetry,true)
  wb.open=connect
  await jobs.center.control(row.key,'retry')
  assert.deepEqual(await result(),bytes)
})

test('pending downloads keep original source metadata across a reconnect even before their first block',async()=>{
  const {jobs,root,sftp,drop,bytes}=await scenario(false)
  sftp.put('/data/queued','first')
  jobs.dialogs.showOpenDialog=async()=>({filePaths:[root]})
  drop()
  await jobs.start({id:'first',upload:false,paths:['/data/payload','/data/queued']})
  const [first]=jobs.center.snapshot().items
  assert.equal(first.retryCount,2)
  sftp.put('/data/queued','changed while offline')
  await jobs.center.control(first.key,'retry')
  const [next]=jobs.center.snapshot().items
  assert.equal(next.count,1)
  assert.match(next.errors.join(''),/确认后已变化/)
  assert.deepEqual(await fs.readFile(join(root,'payload')),bytes)
  await assert.rejects(fs.stat(join(root,'queued')),{code:'ENOENT'})
})

test('inventory edits stop a paused background job, keep unrelated edits running and expire the old grants',async()=>{
  const {jobs,server,begin,sftp,files}=await scenario(true)
  let paused
  const ready=new Promise(resolve=>{paused=resolve})
  sftp.onWrite=()=>{
    sftp.onWrite=undefined
    const [row]=jobs.center.snapshot().items
    jobs.center.control(row.key,'pause').then(()=>paused(row.key))
  }
  const task=begin()
  const key=await ready
  jobs.detach('first')
  jobs.inventoryChanged([{...server,name:'renamed',notes:'okay'}])
  assert.equal(jobs.center.snapshot().items[0].state,'paused')
  jobs.inventoryChanged([{...server,host:'other.invalid'}])
  const result=await task
  assert.equal(result.canceled,true)
  assert.match(result.warnings.join(''),/连接配置已变化/)
  assert.equal(jobs.center.snapshot().items[0].canRetry,false)
  await assert.rejects(jobs.center.control(key,'retry'),/失效/)
  assert.equal(files.size,0)

  const second=await scenario(false)
  second.drop()
  await second.begin()
  assert.equal(second.jobs.center.snapshot().items[0].canRetry,true)
  second.jobs.inventoryChanged([])
  second.jobs.inventoryChanged([second.server])
  assert.equal(second.jobs.center.snapshot().items[0].canRetry,false)
})

test('queue progress is incremental and does not retransmit prior paths or privileged job details',async()=>{
  const {jobs,begin}=await scenario(true)
  const changes=[]
  jobs.center.notify=message=>changes.push(message)
  await begin()
  const progress=changes.filter(msg=>msg.progress)
  assert.ok(progress.length>=2)
  for (const msg of progress) {
    assert.equal(msg.items,undefined)
    assert.ok(msg.progress.key)
    assert.doesNotMatch(JSON.stringify(msg),/retryItems|localVersion|stage|local|token|version/)
  }
  assert.ok(changes.every((msg,i)=>!i || msg.revision===changes[i-1].revision+1))
  assert.equal(changes.at(-1).items[0].state,'completed')
})

for (const upload of [true,false]) test((upload?'upload':'download')+' review is read-only, reports the partial file and binds the original host',async()=>{
  const {wb,jobs,begin,drop,server}=await scenario(upload)
  drop()
  await begin()
  const [entry]=jobs.center.snapshot().reviews
  assert.equal(entry.kind,upload?'upload':'download')
  assert.match(entry.stage,/\.part$/)
  const result=await wb.reviews.recheck(entry.id)
  assert.equal(result.target.state,'absent')
  assert.equal(result.source.state,'unchanged')
  assert.ok(result.stage.size>=262144)
  assert.equal(result.retrySafe,true)
  assert.equal(wb.sessions.size,0)
  server.authorizationId='replaced'
  await assert.rejects(wb.reviews.recheck(entry.id),/已变化/)
  await assert.rejects(wb.reviews.recheck('/etc/file'),/失效/)
})

test('a lost upload acknowledgement cannot be blindly retried or treated as a success',async()=>{
  const {wb,jobs,begin,sftp,result,bytes}=await scenario(true)
  const commit=sftp.ext_openssh_hardlink.bind(sftp)
  sftp.ext_openssh_hardlink=(stage,remote,cb)=>commit(stage,remote,()=>cb(Error('reply lost')))
  const interrupted=await begin()
  assert.equal(interrupted.count,0)
  const [entry]=jobs.center.snapshot().reviews
  const [row]=jobs.center.snapshot().items
  assert.ok(row.needsReview)
  await assert.rejects(jobs.center.control(row.key,'retry'),/核对结果/)
  await assert.rejects(jobs.start({id:'first',upload:true,retry:interrupted.retry}),/核对结果/)
  const check=await wb.reviews.recheck(entry.id)
  assert.equal(check.target.state,'matches')
  assert.equal(check.stage.state,'absent')
  assert.equal(check.retrySafe,false)
  assert.deepEqual(await result(),bytes)
  await assert.rejects(jobs.center.control(row.key,'retry'),/核对结果/)
  sftp.put('/data/payload','other')
  assert.equal((await wb.reviews.recheck(entry.id)).target.state,'differs')
  assert.doesNotMatch(JSON.stringify(jobs.center.snapshot().reviews),/digest|expected|sourceVersion|authorizationId/)
})
test('unconfirmed upload that did not commit can be explicitly retried only after a safe check',async()=>{
  const {wb,jobs,begin,sftp,result,bytes}=await scenario(true)
  sftp.ext_openssh_hardlink=(stage,remote,cb)=>cb(Error('reply lost'))
  await begin()
  const [entry]=jobs.center.snapshot().reviews
  const [row]=jobs.center.snapshot().items
  assert.ok((await wb.reviews.recheck(entry.id)).retrySafe)
  await jobs.center.control(row.key,'retry')
  assert.deepEqual(await result(),bytes)
})
