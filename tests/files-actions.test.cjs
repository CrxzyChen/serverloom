const { test } = require('node:test')
const assert = require('node:assert/strict')
const { Workbench } = require('../electron/workbench.cjs')
const { FileActions } = require('../electron/file-actions.cjs')
const { SftpFixture } = require('./fixtures/sftp.cjs')
const { connectionVersion } = require('../electron/store.cjs')

function fixture() {
  const server={name:'demo',id:'s',host:'demo.invalid',user:'alice'}
  const data={servers:[server]}
  const sftp=new SftpFixture()
  for (const p of ['/','/a','/b','/a/sub'])sftp.put(p,'',0o700,true)
  sftp.put('/a/notes','sample')
  sftp.put('/a/sub/nested','nested data')
  const wb=new Workbench({read:async()=>data,update:async fn=>fn(data),record:async()=>{}},()=>{})
  wb.sessions.set('f',{kind:'files',server,version:connectionVersion(server),sftp})
  const actions=new FileActions(wb)
  const prepare=request=>actions.prepare('f',request)
  const apply=async request=>actions.apply('f',(await prepare(request)).token)
  return {wb,actions,sftp,data,apply,prepare}
}

test('copy uses independent data, preserves empty folders and refuses descendants, duplicates and late collisions',async()=>{
  const {actions,sftp,apply,prepare}=fixture()
  sftp.put('/a/sub/empty','',0o700,true)
  const request={kind:'copy',paths:['/a/notes','/a/sub'],directory:'/b'}
  await assert.rejects(prepare({...request,directory:'/a/sub'}),/自身|同一/)
  await assert.rejects(prepare({...request,paths:['/a','/a/notes']}),/子项/)
  const preview=await prepare(request)
  assert.equal(preview.items.length,4)
  const result=await actions.apply('f',preview.token)
  assert.deepEqual(result.errors,[])
  assert.equal(result.done.length,4)
  sftp.at('/a/notes').data[0]=0
  assert.equal(sftp.at('/b/notes').data.toString(),'sample')
  assert.equal(sftp.at('/b/sub/empty').directory,true)
  assert.equal(sftp.at('/b/sub/nested').data.toString(),'nested data')
  await assert.rejects(actions.apply('f',preview.token),/失效/)
  await assert.rejects(apply(request),/EEXIST/)
  sftp.put('/a/other','abc')
  const plan=await prepare({kind:'move',paths:['/a/other'],directory:'/b'})
  sftp.put('/b/other','new')
  const conflict=await actions.apply('f',plan.token)
  assert.equal(conflict.errors.length,1)
  assert.equal(sftp.at('/b/other').data.toString(),'new')
  assert.equal(sftp.at('/a/other').data.toString(),'abc')
})

test('trash renames, journals exact paths, restores on a fresh session, and never overwrites a new name',async()=>{
  const {wb,sftp,apply,prepare,actions,data}=fixture()
  const before=sftp.files.size
  const result=await apply({kind:'trash',paths:['/a/notes','/a/sub']})
  assert.equal(result.done.length,2)
  assert.equal(sftp.files.size,before)
  assert.equal(sftp.operations.includes('unlink'),false)
  const records=await actions.trash('f')
  assert.equal(records.length,2)
  assert.equal((await wb.list('f','/a')).entries.length,0)
  const dir=records.find(r=>r.directory)
  assert.equal(sftp.at(dir.path+'/nested').data.toString(),'nested data')
  assert.equal(dir.pending,false)
  const key=records.find(r=>!r.directory).key
  sftp.put('/a/notes','new')
  await assert.rejects(prepare({kind:'restore',keys:[key]}),/EEXIST/)
  assert.equal(sftp.at('/a/notes').data.toString(),'new')
  const fresh=new FileActions(wb)
  wb.sessions.set('fresh',{...wb.sessions.get('f')})
  const plan=await fresh.prepare('fresh',{kind:'restore',keys:[dir.key]})
  assert.deepEqual((await fresh.apply('fresh',plan.token)).errors,[])
  assert.equal(sftp.at('/a/sub/nested').data.toString(),'nested data')
  assert.equal(data.fileTrash.length,1)
  data.servers[0]={...data.servers[0],host:'other.invalid'}
  await assert.rejects(fresh.trash('fresh'),/变化/)
  await assert.rejects(prepare({kind:'trash',paths:['/a/notes']}),/变化/)
})

test('permissions bind displayed attrs, preserve special bits, block links and stale plans',async()=>{
  const {sftp,actions,apply,prepare}=fixture()
  sftp.at('/a/notes').mode=0o1644
  const prop=await actions.properties('f','/a/notes')
  assert.equal(prop.uid,1001)
  const request={kind:'chmod',paths:[prop.path],stamp:prop.stamp,mode:'640'}
  await assert.rejects(prepare({...request,mode:'188'}),/八进制/)
  await assert.rejects(prepare({...request,stamp:'stale'}),/变化/)
  const result=await apply(request)
  assert.deepEqual(result.errors,[])
  assert.equal(sftp.at(prop.path).mode,0o1640)
  const lstat=sftp.lstat.bind(sftp)
  sftp.lstat=(path,cb)=>lstat(path,(e,attrs)=>cb(e,{...attrs,isSymbolicLink:()=>true}))
  await assert.rejects(prepare(request),/普通文件/)
  await assert.rejects(prepare({kind:'copy',paths:[prop.path],directory:'/b'}),/普通目录|链接/)
})

test('same-directory paste creates numbered copies and a refused trash move does not leave a false entry',async()=>{
  const {apply,sftp,actions}=fixture()
  for(let n=0;n<2;n++) assert.equal((await apply({kind:'copy',paths:['/a/notes'],directory:'/a'})).done.length,1)
  assert.equal(sftp.at('/a/notes 副本').data.toString(),'sample')
  assert.equal(sftp.at('/a/notes 副本 2').data.toString(),'sample')
  sftp.rename=(from,to,cb)=>cb(Object.assign(new Error('Permission denied'),{code:3}))
  assert.equal((await apply({kind:'trash',paths:['/a/notes']})).errors.length,1)
  assert.equal((await actions.trash('f')).length,0)
  assert.equal(sftp.at('/a/notes').data.toString(),'sample')
})

test('moving multiple files requires the original connection and a fresh one-use preview',async()=>{
  const {apply,prepare,sftp,actions,wb}=fixture()
  for (const path of ['/','/a/../b','/a//notes','/a/notes\n','relative'])
    await assert.rejects(prepare({kind:'trash',paths:[path]}),/有效/)
  const request={kind:'move',paths:['/a/notes','/a/sub'],directory:'/b'}
  const plan=await prepare(request)
  wb.sessions.get('f').filePlan.expires=1
  await assert.rejects(actions.apply('f',plan.token),/失效/)
  const result=await apply(request)
  assert.deepEqual(result.errors,[])
  assert.equal(sftp.at('/b/notes').data.toString(),'sample')
  assert.equal(sftp.at('/b/sub/nested').data.toString(),'nested data')
})

test('directory moves keep recoverable hidden siblings reachable and file moves retain backup history',async()=>{
  const {backups}=require('../electron/file-backups.cjs')
  const {wb,actions,sftp,apply,data}=fixture()
  const latest=await wb.preview('f','/a/notes')
  await wb.save('f','/a/notes','current',latest.revision,true)
  const [backup]=await backups(wb,'f','/a/notes')
  data.fileBackups.push({...data.fileBackups[0],serverId:'another'})
  await apply({kind:'trash',paths:['/a/sub/nested']})
  const result=await apply({kind:'move',paths:['/a'],directory:'/b'})
  assert.deepEqual(result.errors,[])
  assert.deepEqual(result.warnings,[])
  const [recovery]=await actions.trash('f')
  assert.equal(recovery.original,'/b/a/sub/nested')
  assert.equal((await apply({kind:'restore',keys:[recovery.key]})).errors.length,0)
  assert.equal(sftp.at('/b/a/sub/nested').data.toString(),'nested data')
  assert.equal(data.fileBackups[1].path,'/a/notes')
  assert.equal((await backups(wb,'f','/b/a/notes',backup.key)).text,'sample')
  await wb.changeFile('f','move','/b/a/notes','/b/other.txt')
  assert.equal((await backups(wb,'f','/b/other.txt',backup.key)).text,'sample')
  assert.deepEqual(await backups(wb,'f','/b/a/notes'),[])
  assert.equal(sftp.at('/b/other.txt').data.toString(),'current')
})

test('a changed parent stops a write or a rename even if the names still resolve',async()=>{
  const {wb,sftp}=fixture()
  const latest=await wb.preview('f','/a/notes')
  const real=sftp.realpath.bind(sftp)
  sftp.onWrite=()=>{sftp.realpath=(p,cb)=>p==='/a'?cb(null,'/else'):real(p,cb)}
  await assert.rejects(wb.save('f','/a/notes','current',latest.revision),/父目录/)
  await assert.rejects(wb.changeFile('f','move','/a/notes','/b/other'),/父目录/)
  assert.equal(sftp.at('/a/notes').data.toString(),'sample')
  assert.ok(!sftp.files.has('/b/other'))
})
