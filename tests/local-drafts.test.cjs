const test=require('node:test')
const assert=require('node:assert/strict')
const {mkdtemp,readFile}=require('node:fs/promises')
const {randomUUID}=require('node:crypto')
const {tmpdir}=require('node:os')
const {join}=require('node:path')
const {LocalDrafts}=require('../electron/local-drafts.cjs')
const {Store,pinTarget}=require('../electron/store.cjs')
const {version}=require('../package.json')
const vault={isEncryptionAvailable:()=>true,encryptString:s=>Buffer.from(s),decryptString:b=>b.toString()}
async function fixture(){
  const file=join(await mkdtemp(join(tmpdir(),'sl-draft-')),'servers.json')
  const store=new Store(file)
  const s=await store.saveServer({id:'a',name:'fixture',host:'dev.invalid'})
  const ref={...pinTarget(s),path:'/srv/config'}
  const draft={key:randomUUID(),ref,revision:'a'.repeat(64),text:'示例-正文'}
  return {store,s,ref,draft,local:new LocalDrafts(store,vault,version)}
}
test('encrypted drafts serialize parallel tabs independently and block stale removals',async()=>{
  const {store,ref,draft,local}=await fixture()
  const second={...draft,key:randomUUID(),text:'other content'}
  await Promise.all([local.save(draft),local.save(second)])
  assert.equal((await local.list(ref)).length,2)
  const recovered=new LocalDrafts(store,vault,version)
  assert.equal((await recovered.load(ref,draft.key)).text,draft.text)
  assert.doesNotMatch(await readFile(local.file,'utf8'),/正文|config|other content/)
  assert.doesNotMatch(await readFile(store.file,'utf8'),/正文|other content/)
  await assert.rejects(local.discard({key:draft.key,at:0}),/已更新/)
  await local.discard({key:draft.key})
  assert.deepEqual((await local.list(ref)).map(d=>d.key),[second.key])
})
test('a pinned draft never auto-attaches to a different path or an edited and reverted target',async()=>{
  const {store,s,ref,draft,local}=await fixture()
  await local.save(draft)
  await assert.rejects(local.load({...ref,path:'/srv/other'},draft.key),/变化/)
  await assert.rejects(local.save({...draft,text:'x'.repeat(262145)}),/256 KiB/)
  await store.saveServer({...s,port:2222})
  const again=await store.saveServer(s)
  await assert.rejects(local.load(ref,draft.key),/连接已更改/)
  assert.equal((await local.list({...pinTarget(again),path:ref.path})).length,0)
  assert.equal((await local.load(null,draft.key)).text,draft.text)
  const locked=new LocalDrafts(store,{isEncryptionAvailable:()=>false},version)
  await assert.rejects(locked.list(),/无法解密/)
})
