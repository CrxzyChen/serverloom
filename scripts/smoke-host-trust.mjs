import {_electron as electron} from 'playwright'
import {mkdir,mkdtemp,writeFile,readFile} from 'node:fs/promises'
import {resolve} from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts',{recursive:true})
const data=await mkdtemp(resolve('artifacts/host-trust-'))
const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
try{
  const page=await app.firstWindow(),errors=[]
  page.on('pageerror',e=>errors.push(e.message))
  page.setDefaultTimeout(8000)
  const expected=await app.evaluate(({BrowserWindow,Notification})=>{
    Notification.isSupported=()=>false
    const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
    const {HostTrust,publicKey}=require('./electron/host-trust.cjs')
    const {fingerprint}=require('./electron/migration.cjs')
    const {Workbench}=require('./electron/workbench.cjs')
    const {SftpFixture}=require('./tests/fixtures/sftp.cjs')
    const key=n=>publicKey(Buffer.concat([Buffer.from('0000000b7373682d6564323535313900000020','hex'),Buffer.alloc(32,n)]))
    HostTrust.prototype.exchange=async()=>key(1)
    HostTrust.prototype.records=async()=>({configured:[key(2)],keys:[key(2)],stamp:'fixture'})
    Workbench.prototype.open=async function(serverId,kind,cols,rows,quiet,version){
      const stored=(await this.store.read()).servers.find(s=>s.id===serverId)
      const sftp=new SftpFixture()
      sftp.put('/srv','',0o700,true)
      sftp.put('/srv/demo','hello')
      this.sessions.set('fixture',{id:'fixture',kind,server:stored,version,sftp})
      return {id:'fixture',server:{...stored,connectionVersion:version},home:'/srv',uploadSupported:false}
    }
    BrowserWindow.getAllWindows()[0].setSize(1240,820)
    return fingerprint(key(1))
  })
  const snap=async name=>writeFile(resolve(data,name+'.png'),await app.evaluate(async({BrowserWindow})=>
    (await BrowserWindow.getAllWindows()[0].webContents.capturePage()).resize({width:1240}).toPNG()))
  await page.evaluate(()=>window.servers.saveServer({name:'开发环境',host:'demo.example.invalid',port:2222,user:'dev',authType:'sshAgent'}))
  // The fixture bypasses the editor, which normally reloads the inventory.
  await page.reload()
  await page.locator('.server-row').filter({hasText:'开发环境'}).click()
  await page.getByRole('button',{name:'分项诊断'}).click()
  const dialog=page.getByRole('dialog',{name:'SSH 连接诊断'})
  await dialog.getByRole('button',{name:'核对主机指纹'}).click()
  await dialog.getByText(/指纹变化或原记录缺失/).waitFor()
  const confirm=dialog.getByRole('button',{name:'确认信任'})
  const input=dialog.getByLabel('可信来源的完整指纹')
  await input.fill('SHA256:example')
  assert.ok(await confirm.isDisabled())
  await input.fill(expected)
  assert.ok(await confirm.isDisabled())
  await dialog.getByRole('checkbox').check()
  assert.ok(await dialog.evaluate(el=>el.offsetWidth>=el.scrollWidth))
  await snap('rotate')
  await confirm.click()
  await dialog.waitFor({state:'hidden'})
  const server=JSON.parse(await readFile(resolve(data,'servers.json'),'utf8')).servers[0]
  assert.match(await readFile(server.knownHostsPath,'utf8'),/^\[demo\.example\.invalid\]:2222 ssh-ed25519 /)
  await page.locator('.workspace-actions').getByRole('button',{name:/文件管理器/}).click()
  await page.getByText(/SFTP 未提供硬链接扩展/).waitFor()
  assert.ok(await page.getByRole('button',{name:'上传',exact:true}).isDisabled())
  await page.getByRole('button',{name:'demo',exact:true}).click()
  assert.ok(await page.getByRole('button',{name:'下载',exact:true}).isEnabled())
  await page.evaluate(()=>new Promise(ok=>requestAnimationFrame(()=>requestAnimationFrame(()=>ok()))))
  await snap('limited')
  assert.deepEqual(errors,[])
  console.log('Host trust and limited SFTP checks passed',data)
}finally{await app.close()}
