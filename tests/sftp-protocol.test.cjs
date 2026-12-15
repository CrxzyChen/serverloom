const { test } = require('node:test')
const assert = require('node:assert/strict')
const { once } = require('node:events')
const fs = require('node:fs/promises')
const { resolve, join } = require('node:path')
const { SFTP, OPEN_MODE, STATUS_CODE: code } = require('ssh2/lib/protocol/SFTP.js')
const { Workbench } = require('../electron/workbench.cjs')

// Use the installed SFTP codec on both ends of a memory-only channel. In
// particular, verify the *encoded* create permissions and split reads/writes.
async function pair(files = new Map()) {
  const endpoint = (send, server) => new SFTP({
    _protocol: { channelData: (_, chunk) => queueMicrotask(() => send(chunk)) }
  }, { outgoing: { state: 'open', id: 1, packetSize: 8192, window: 16 * 1024 * 1024 } }, { server })
  const client = endpoint(chunk => remote.push(chunk), false)
  const remote = endpoint(chunk => client.push(chunk), true)
  const ready = once(client, 'ready')
  client._init()
  await ready
  const opens = []
  const stat = (id, name) => {
    const file = files.get(name.toString())
    if (file) remote.attrs(id, { size: file.data.length, mode: 0o100000 | file.mode, atime: 1000, mtime: 1000, uid: 42, gid: 42 })
    else remote.status(id, code.NO_SUCH_FILE)
  }
  remote.on('LSTAT', stat)
  remote.on('FSTAT', stat)
  remote.on('REALPATH', (id, path) => remote.name(id,[{filename:path,longname:path,attrs:{}}]))
  remote.on('FSETSTAT', (id,handle,attrs) => {
    const file=files.get(handle.toString())
    if (!file || attrs.mode===undefined) return remote.status(id,code.FAILURE)
    file.mode=attrs.mode & 0o7777
    remote.status(id,code.OK)
  })
  remote.on('RENAME',(id,from,to)=>{
    if (!files.has(from)) return remote.status(id,code.NO_SUCH_FILE)
    files.set(to,files.get(from))
    files.delete(from)
    remote.status(id,code.OK)
  })
  remote.on('OPEN', (id, path, flags, attrs) => {
    opens.push({ path, flags, mode: attrs.mode })
    if (flags & OPEN_MODE.CREAT) {
      if (files.has(path)) return remote.status(id, code.FAILURE)
      files.set(path, { mode: attrs.mode, data: Buffer.alloc(0) })
    }
    if (!files.has(path)) return remote.status(id, code.NO_SUCH_FILE)
    remote.handle(id, Buffer.from(path))
  })
  remote.on('CLOSE', id => remote.status(id, code.OK))
  remote.on('WRITE', (id, handle, offset, bytes) => {
    const file = files.get(handle.toString())
    if (offset + bytes.length > file.data.length) {
      const bigger = Buffer.alloc(offset + bytes.length)
      file.data.copy(bigger)
      file.data = bigger
    }
    bytes.copy(file.data, offset)
    remote.status(id, code.OK)
  })
  remote.on('READ', (id, handle, offset, size) => {
    const file = files.get(handle.toString())
    // Include successful short reads in addition to codec-level fragmentation.
    const length = offset % 2 === 0 ? Math.min(9501, size) : size
    if (offset >= file.data.length) return remote.status(id, code.EOF)
    remote.data(id, file.data.subarray(offset, offset + length))
  })
  remote.on('REMOVE', (id, name) => remote.status(id, files.delete(name) ? code.OK : code.NO_SUCH_FILE))
  remote.on('EXTENDED', (id, name, payload) => {
    if (name !== 'hardlink@openssh.com') return remote.status(id, code.OP_UNSUPPORTED)
    const first = payload.readUInt32BE(0)
    const source = payload.subarray(4, 4 + first).toString()
    const target = payload.subarray(8 + first).toString()
    if (!files.has(source) || files.has(target)) return remote.status(id, code.FAILURE)
    files.set(target, files.get(source))
    remote.status(id, code.OK)
  })
  const manager = new Workbench({ record: async () => {} }, () => {})
  manager.sessions.set('fixture', { kind: 'files', server: { name: 'local' }, sftp: client })
  return { manager, client, files, opens }
}

test('ssh2 SFTP v3 encodes private exclusive staging, hard-link commit and byte-exact fragmented downloads', async () => {
  const { manager, client, files, opens } = await pair()
  await fs.mkdir('artifacts', { recursive: true })
  const root = await fs.mkdtemp(resolve('artifacts/sftp-protocol-'))
  const source = join(root, 'source'), destination = join(root, 'received')
  const bytes = Buffer.alloc(450017)
  for (let i = 0; i < bytes.length; i++) bytes[i] = i * 31 % 251
  await fs.writeFile(source, bytes)
  const path = '/中文 文件'
  const upload = () => manager.transfer('fixture', path, source, true)
  // The ssh2 server starts with no advertised extensions.
  await assert.rejects(upload(), /硬链接扩展/)
  assert.equal(files.size, 0)
  assert.equal(opens.length, 0, 'missing extension must prevent even a staging write')
  client._extensions['hardlink@openssh.com'] = '1'
  await upload()
  assert.equal(files.size, 1)
  assert.ok(files.get(path).data.equals(bytes))
  assert.equal(opens.length, 1)
  for (const open of opens) {
    assert.match(open.path, /^\/\.serverloom-[\da-f-]+\.part$/)
    assert.equal(open.mode, 0o600)
    assert.ok(open.flags & OPEN_MODE.EXCL)
  }
  const progress = []
  await manager.transfer('fixture', path, destination, false, { progress: n => progress.push(n) })
  assert.ok((await fs.readFile(destination)).equals(bytes))
  assert.equal(progress[0], 0)
  assert.equal(progress.at(-1), bytes.length)
  assert.ok(progress.length > 10 && progress.every((n, i) => !i || n > progress[i - 1]))
})

test('real SFTP codecs preserve BOM, private backup bytes and complete UTF-8 log pages',{timeout:4000},async()=>{
  const {readLog}=require('../electron/file-log.cjs')
  const {backups}=require('../electron/file-backups.cjs')
  const {manager,files,opens}=await pair()
  const data={},path='/srv/service.ini'
  manager.store.update=async fn=>fn(data)
  manager.store.read=async()=>data
  const bytes=Buffer.from('\uFEFF'+'服务=运行中\r\n'.repeat(10877))
  files.set(path,{data:bytes,mode:0o640})
  const text=await manager.preview('fixture',path)
  assert.ok(text.revision)
  const tail=await readLog(manager,'fixture',path,'tail')
  assert.ok(tail.cursor.start>0)
  assert.ok(tail.text.endsWith('服务=运行中\r\n'))
  const page=await readLog(manager,'fixture',path,'before',tail.cursor)
  assert.equal(page.cursor.end,tail.cursor.start)
  assert.equal(page.text+tail.text,bytes.subarray(page.cursor.start).toString())
  const {backup}=await manager.save('fixture',path,'服务=检查中\r\n',text.revision,true)
  assert.equal(files.get(path).mode,0o640)
  assert.equal(files.get(path).data.toString(),'\uFEFF服务=检查中\r\n')
  assert.equal(files.get(backup).mode,0o600)
  assert.deepEqual(files.get(backup).data,bytes)
  assert.ok(opens.find(o=>o.path===backup && o.flags & OPEN_MODE.EXCL))
  const [record]=await backups(manager,'fixture',path)
  assert.equal((await backups(manager,'fixture',path,record.key)).text,text.text)
})

for(const upload of [true,false]) {
  test('SFTP codec checkpoint after a real channel boundary · '+(upload?'upload':'download'),{timeout:6000},async()=>{
    const {manager,client,files}=await pair()
    const path='/srv/片段.bin'
    client._extensions['hardlink@openssh.com']='1'
    await fs.mkdir('artifacts',{recursive:true})
    const root=await fs.mkdtemp(resolve('artifacts/sftp-protocol-resume-'))
    const bytes=Buffer.alloc(793129)
    for(let i=0;i<bytes.length;i++)bytes[i]=(i*17)%253
    const local=join(root,'test.bin')
    if (upload) await fs.writeFile(local,bytes)
    else files.set(path,{mode:0o600,data:bytes})
    const point={}
    await assert.rejects(manager.transfer('fixture',path,local,upload,{
      point,disconnected:()=>!manager.sessions.has('fixture'),
      progress:done=>{if(done>=262144)manager.close('fixture')}
    }),/保留断点/)
    assert.equal(point.offset,262144)
    const fresh=await pair(files)
    fresh.client._extensions['hardlink@openssh.com']='1'
    const progress=[]
    await fresh.manager.transfer('fixture',path,local,upload,{point,progress:done=>progress.push(done)})
    assert.equal(progress[0],262144)
    assert.equal(progress.at(-1),bytes.length)
    assert.deepEqual(upload?files.get(path).data:await fs.readFile(local),bytes)
    assert.equal(files.size,1)
  })
}
