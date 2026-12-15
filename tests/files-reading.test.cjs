const {test} = require('node:test')
const assert = require('node:assert/strict')
const { Workbench } = require('../electron/workbench.cjs')
const { backups } = require('../electron/file-backups.cjs')
const { readLog, PAGE } = require('../electron/file-log.cjs')
const { managedName } = require('../electron/file-tree.cjs')
const { connectionVersion } = require('../electron/store.cjs')
const { SftpFixture } = require('./fixtures/sftp.cjs')

const path='/srv/example.conf'
function fixture(text) {
  const sftp=new SftpFixture()
  sftp.put('/srv','',0o700,true)
  sftp.put(path,text,0o640)
  const server={id:'one',user:'user',host:'one.invalid',port:22,name:'one',authType:'sshAgent'}
  const data={servers:[{...server}]},audit=[]
  const wb=new Workbench({read:async()=>data,update:async fn=>fn(data),record:async info=>audit.push(info)},()=>{})
  const session={id:'files',server,version:connectionVersion(server),kind:'files',sftp}
  wb.sessions.set('files',session)
  return {wb,data,session,sftp,audit, save:async text=>wb.save('files',path,text,(await wb.preview('files',path)).revision,true),
    backups:key=>backups(wb,'files',path,key),
    log:(mode,cursor)=>readLog(wb,'files',path,mode,cursor)}
}

test('verified backups preserve bytes, private permissions and identity without storing content in the index',async()=>{
  const text='\ufeff服务器=示例\r\n'
  const f=fixture(text)
  const {backup}=await f.save('after\n')
  const [record]=await f.backups()
  assert.equal(backup,record.backup)
  assert.ok(managedName(backup.split('/').at(-1)))
  assert.equal(f.sftp.at(backup).data.toString(),text)
  assert.equal(f.sftp.at(backup).mode,0o600)
  assert.doesNotMatch(JSON.stringify([f.data,f.audit]),/服务器=示例/)
  assert.equal((await f.backups(record.key)).text,text.slice(1))
  assert.equal(f.sftp.at(path).data.toString(),'\ufeffafter\n')
  await assert.rejects(backups(f.wb,'files','/srv/other',record.key),/不属于/)
  await assert.rejects(f.wb.save('files',backup,'test','0'.repeat(64)),/专用入口/)
  f.sftp.at(backup).data.fill(0)
  await assert.rejects(f.backups(record.key),/已变化/)
  f.data.servers[0].host='elsewhere.invalid'
  await assert.rejects(f.backups(record.key),/连接配置已变化/)
  Object.assign(f.session,{server:f.data.servers[0],version:connectionVersion(f.data.servers[0])})
  assert.deepEqual(await f.backups(),[])
  assert.equal(f.sftp.handles.size,0)
  assert.equal(managedName('.serverloom-backup-business.bak'),false)
  assert.equal(managedName('.serverloom-trash-notes'),false)
})

test('an unsafe backup mode, incomplete copy or index failure never replaces the source',async()=>{
  for (const mode of ['permissions','short','index']) {
    const f=fixture('original')
    if (mode==='permissions') f.sftp.forcedMode=0o644
    if (mode==='short') f.sftp.onRead=handle=>{if (handle.path.endsWith('.bak')) handle.item.data=Buffer.from('short')}
    if (mode==='index') f.wb.store.update=async()=>{throw Error('disk full')}
    await assert.rejects(f.save('after'),/未替换原文件，备份失败/)
    assert.equal(f.sftp.at(path).data.toString(),'original')
    if (mode==='permissions') assert.ok(!f.sftp.operations.includes('write'))
    assert.equal(f.sftp.handles.size,0)
    assert.equal(f.sftp.operations.includes('replace'),false)
    assert.deepEqual(await f.backups(),[])
  }
})

test('log pages round-trip UTF-8 and CRLF in both directions with short DATA packets',async()=>{
  const text=('12😀服务器\r\n').repeat(25163)+'end'
  const f=fixture(text)
  f.sftp.readLimit=577
  for (const forward of [true,false]) {
    let page=await f.log(forward?'head':'tail')
    let seen=''
    for (let i=0;i<20;i++) {
      const {cursor}=page
      assert.ok(cursor.end-cursor.start<=PAGE)
      assert.equal(Buffer.byteLength(page.text),cursor.end-cursor.start)
      assert.doesNotMatch(page.text,/�|\r$|^\n/)
      seen=forward ? seen+page.text : page.text+seen
      if (forward ? cursor.end===cursor.size : !cursor.start) break
      page=await f.log(forward?'after':'before',cursor)
      assert.equal(forward?page.cursor.start:page.cursor.end,forward?cursor.end:cursor.start)
    }
    assert.equal(seen,text)
  }
  assert.equal(f.sftp.handles.size,0)
})

test('following a log handles an incomplete Unicode write, rotation, truncation and skipped windows',async()=>{
  const f=fixture(Buffer.concat([Buffer.from('abc'),Buffer.from('你').subarray(0,2)]))
  let page=await f.log('tail')
  assert.equal(page.text,'abc')
  assert.equal(page.pending,true)
  assert.equal((await f.log('follow',page.cursor)).unchanged,true)
  f.sftp.put(path,'abc你好')
  page=await f.log('follow',page.cursor)
  assert.equal(page.text,'abc你好')
  assert.equal(page.reset,false)
  f.sftp.put(path,'abc你好'+'X'.repeat(PAGE+1))
  page=await f.log('follow',page.cursor)
  assert.equal(page.skipped,true)
  assert.equal(page.text.length,PAGE)
  f.sftp.put(path,'Y'.repeat(page.cursor.size))
  page=await f.log('follow',page.cursor)
  assert.equal(page.reset,true)
  f.sftp.put(path,'')
  page=await f.log('follow',page.cursor)
  assert.equal(page.reset,true)
  assert.equal(page.text,'')
  assert.equal(f.sftp.handles.size,0)
})

test('log view rejects unstable files, binary data, links, invalid paths and untrusted offsets',async()=>{
  const f=fixture('abc')
  await assert.rejects(f.log('after',{start:0,end:-1,size:50}),/位置无效/)
  await assert.rejects(f.log('other'),/读取方式无效/)
  await assert.rejects(readLog(f.wb,'files','/srv/../test','head'),/有效的绝对路径/)
  for (const bytes of [Buffer.from('a\0b'),Buffer.from([0xff,0xfe])]) {
    f.sftp.put(path,bytes)
    await assert.rejects(f.log('tail'),/UTF-8/)
  }
  f.sftp.put(path,'abcdef')
  f.sftp.onRead=handle=>{handle.item.data=Buffer.from('x')}
  await assert.rejects(f.log('head'),/已截断/)
  f.sftp.lstat=(_,done)=>done(null,{isSymbolicLink:()=>true,isFile:()=>false})
  await assert.rejects(f.log('tail'),/不跟随链接/)
  assert.equal(f.sftp.handles.size,0)
})
