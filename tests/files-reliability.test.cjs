const { test } = require('node:test')
const assert = require('node:assert/strict')
const { Workbench } = require('../electron/workbench.cjs')
const { FileJobs } = require('../electron/file-jobs.cjs')
const { SftpFixture } = require('./fixtures/sftp.cjs')
const { call, setDeadline } = require('../electron/file-transfer.cjs')

function workspace() {
  const wb = new Workbench({ record:async()=>{} },()=>{})
  const sftp = new SftpFixture()
  wb.sessions.set('f',{kind:'files',server:{name:'fixture',id:'demo'},sftp})
  return {wb,sftp}
}
test('normal fragmented text round trips; premature EOF cannot grant an edit revision or commit', async()=>{
  const {wb,sftp}=workspace()
  const path='/etc/config', text='port=10\nmode=staging\n'
  sftp.put(path,text)
  sftp.readLimit=4
  const preview=await wb.preview('f',path)
  assert.equal(preview.text,text)
  const read=sftp.read
  sftp.read=function(h,b,o,n,pos,cb){
    if(pos>=8)return cb(null,0)
    return read.call(this,h,b,o,n,pos,cb)
  }
  for(let i=0;i<3;i++){
    const partial=await wb.preview('f',path)
    assert.equal(partial.revision,null)
    assert.equal(partial.truncated,true)
    assert.match(partial.editReason,/不完整/)
  }
  await assert.rejects(wb.save('f',path,'port=11\n',preview.revision),/不完整/)
  assert.equal(sftp.at(path).data.toString(),text)
  assert.equal(sftp.handles.size,0)
  assert.equal(sftp.operations.includes('replace'),false)
})

test('an edit is refused if a read races a length or metadata change, including a zero-byte advertised file',async()=>{
  const {wb,sftp}=workspace()
  const item=sftp.put('/config','actual contents')
  sftp.onRead=()=>{item.mtime++}
  assert.equal((await wb.preview('f','/config')).revision,null)
  sftp.onRead=null
  const original=sftp.fstat.bind(sftp)
  sftp.fstat=(h,cb)=>original(h,(e,attr)=>cb(e,{...attr,size:0}))
  assert.equal((await wb.preview('f','/config')).revision,null)
})

test('one bounded directory snapshot serves pages, skips bad names and invalidates on writes',async()=>{
  const {wb,sftp}=workspace()
  for(let i=0;i<10000;i++)sftp.put('/logs/a'+i,'')
  sftp.put('/logs/bad\nentry','')
  let revision
  for(let offset=0;offset<10000;offset+=500){
    const page=await wb.list('f','/logs',{limit:500,offset,revision})
    assert.equal(page.entries.length,500)
    assert.equal(page.skipped,1)
    revision=page.revision
  }
  assert.equal(sftp.operations.filter(op=>op==='readdir').length,1)
  await wb.changeFile('f','file','/logs/another')
  await assert.rejects(wb.list('f','/logs',{limit:500,offset:500,revision}),/变化/)
  const fresh=await wb.list('f','/logs',{limit:500})
  assert.equal(fresh.total,10001)
  await assert.rejects(wb.list('f','/logs',{limit:500,offset:500,revision:fresh.revision,search:'a1'}),/变化/)
})

test('interrupted writes finish without closing other tabs and never replay', {timeout:2500},async()=>{
  const {wb,sftp}=workspace()
  wb.sessions.set('other',{kind:'ssh'})
  const jobs=new FileJobs(wb,{},()=>{},()=>{})
  sftp.put('/config','base')
  const {revision}=await wb.preview('f','/config')
  let writing
  const ready=new Promise(resolve=>{writing=resolve})
  sftp.write=()=>writing()
  const saved=jobs.write('f',()=>wb.save('f','/config','new',revision))
  await ready
  const done=assert.rejects(saved,/核实|核对/)
  jobs.abortWrite('f')
  await done
  assert.equal(jobs.busy,false)
  assert.equal(sftp.at('/config').data.toString(),'base')
  assert.ok(wb.sessions.has('other'))
})

test('an unresponsive SFTP request times out, releases other calls and ignores a late reply',async()=>{
  const {wb,sftp}=workspace()
  let timeouts=0,late
  setDeadline(sftp,()=>{ timeouts++; wb.close('f') },15)
  sftp.stat=(_,cb)=>{late=cb}
  await Promise.all([assert.rejects(call(sftp,'stat','/a'),/超时/),assert.rejects(call(sftp,'stat','/b'),/关闭/)])
  late(null,{})
  assert.equal(timeouts,1)
  assert.equal(wb.sessions.size,0)
  await assert.rejects(call(sftp,'stat','/c'),/关闭/)
})

test('unsupported hardlink upload is rejected once before the system picker',async()=>{
  const {wb,sftp}=workspace()
  sftp._extensions={}
  let picks=0
  const jobs=new FileJobs(wb,{showOpenDialog:async()=>{picks++;return {canceled:true}}},()=>{},()=>{})
  await assert.rejects(jobs.start({id:'f',path:'/etc',upload:true}),/硬链接扩展/)
  assert.equal(picks,0)
  assert.equal(jobs.busy,false)
})

test('an acknowledged but corrupted stage of the right length is rejected before replacement',async()=>{
  const {wb,sftp}=workspace()
  sftp.put('/config','old')
  const {revision}=await wb.preview('f','/config')
  sftp.onRead=(handle)=>{if(handle.path.endsWith('.tmp'))handle.item.data[0]=65}
  await assert.rejects(wb.save('f','/config','new',revision),/暂存内容与草稿不一致/)
  assert.equal(sftp.at('/config').data.toString(),'old')
  assert.ok(!sftp.operations.includes('replace'))
  assert.equal(sftp.handles.size,0)
})
