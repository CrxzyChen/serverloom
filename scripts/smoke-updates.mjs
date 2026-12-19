import {_electron as electron} from 'playwright'
import {mkdir,mkdtemp,readFile,writeFile} from 'node:fs/promises'
import {resolve} from 'node:path'
import assert from 'node:assert/strict'
import {inc} from 'semver'
const nextVersion=inc(JSON.parse(await readFile('package.json','utf8')).version,'minor')
await mkdir('artifacts',{recursive:true})
// Open settings before the runtime is ready. Only startup is held here, so the
// real IPC, renderer and persisted ledger must agree even on a slow machine.
async function verifyEarlySettings(initial, expected) {
 const profile = await mkdtemp(resolve('artifacts/update-startup-'))
 const ledger = resolve(profile, 'servers.json')
 await writeFile(ledger, JSON.stringify({ servers: [], groups: [], history: [], updates: initial }))
 await writeFile(resolve(profile, 'package.json'), JSON.stringify({
  name: 'update-startup-test', version: '0.11.0-beta.1', main: 'boot.cjs'
 }))
 await writeFile(resolve(profile, 'boot.cjs'), `
  const { resolve } = require('node:path')
  const { Runtime } = require(resolve('electron/runtime.cjs'))
  const boot = Runtime.prototype.boot
  Runtime.prototype.boot = async function () {
   await new Promise(done => { global.finishTestBoot = done })
   return boot.call(this)
  }
  require(resolve('electron/main.cjs'))
 `)
 const desktop = await electron.launch({ args: [profile], env: { ...process.env, SERVERS_TEST_DATA: profile, SERVERS_DEV: '0' } })
 try {
  const page = await desktop.firstWindow()
  page.setDefaultTimeout(10000)
  await page.getByRole('button', { name: '软件更新', exact: true }).click()
  const channel = page.getByLabel('更新通道', { exact: true })
  const automatic = page.getByLabel('自动检查更新', { exact: true })
  await page.locator('#software-updates select:enabled').waitFor()
  assert.equal(await channel.inputValue(), initial.channel)
  assert.equal(await automatic.isChecked(), initial.autoCheck)
  if (expected.channel !== initial.channel) await channel.selectOption(expected.channel)
  else await automatic.setChecked(expected.autoCheck)
  const saved = await page.evaluate(async wanted => {
   const deadline = Date.now() + 5000
   do {
    const { channel, autoCheck } = await window.servers.updateSnapshot()
    if (channel === wanted.channel && autoCheck === wanted.autoCheck) return { channel, autoCheck }
    await new Promise(done => setTimeout(done, 25))
   } while (Date.now() < deadline)
   throw new Error('Update preferences did not settle before runtime startup')
  }, expected)
  assert.deepEqual(saved, expected)
  assert.deepEqual(JSON.parse(await readFile(ledger, 'utf8')).updates, expected)
  await desktop.evaluate(() => global.finishTestBoot())
 } finally { await desktop.close() }
}
await verifyEarlySettings({ channel: 'alpha', autoCheck: false }, { channel: 'stable', autoCheck: false })
await verifyEarlySettings({ channel: 'stable', autoCheck: true }, { channel: 'stable', autoCheck: false })
console.log('PASS Beta cold start preserves both settings while the runtime is still starting')

const data=await mkdtemp(resolve('artifacts/update-ui-'))
const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
try {
 const page=await app.firstWindow(),errors=[];page.on('pageerror',e=>errors.push(e.message))
 await page.getByRole('heading',{name:'选择服务器，开始工作。'}).waitFor()
 await page.waitForFunction(async()=>!!(await window.servers.updateSnapshot()))
 await page.getByRole('button',{name:'软件更新',exact:true}).click()
 await page.getByRole('heading',{name:'关于与更新'}).waitFor()
 await page.getByLabel('自动检查更新',{exact:true}).uncheck()
 await page.getByLabel('更新通道',{exact:true}).selectOption('beta')
 await page.waitForFunction(async()=>(await window.servers.updateSnapshot()).channel==='beta')
 await page.getByText(/仅接收 Beta 和正式版/).waitFor()
 await page.getByLabel('更新通道',{exact:true}).selectOption('stable')
 await page.waitForFunction(async()=>(await window.servers.updateSnapshot()).channel==='stable')
 await page.reload();await page.getByRole('button',{name:'软件更新',exact:true}).click()
 assert.equal(await page.getByLabel('更新通道',{exact:true}).inputValue(),'stable')
 // Replace only release transport; real IPC, update state, settings persistence and rendering.
 await app.evaluate(()=>{
  const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
  const {Updates}=require('./electron/updates.cjs'),original=Updates.prototype.snapshot
  Updates.prototype.snapshot=function(){global.testUpdates=this;return original.call(this)}
 })
 await page.evaluate(()=>window.servers.updateSnapshot())
 await app.evaluate((_,version)=>{
  const {release}=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')('./tests/update-fixtures.cjs')
  global.testUpdates.fetch=async()=>Response.json([release(version,'## 更新内容\n\n- 改进任务恢复\n\n<script>throw Error("untrusted")</script>')])
 },nextVersion)
 await page.getByRole('button',{name:'检查更新',exact:true}).click()
 await page.getByText('新版本 '+nextVersion,{exact:true}).waitFor()
 await page.getByText('查看更新日志',{exact:true}).click()
 await page.getByRole('heading',{name:'更新内容',exact:true}).waitFor()
 await page.screenshot({path:'artifacts/update-settings.png'})
 await page.getByText('文件与校验值',{exact:true}).click()
 await page.getByText(/^a{64}$/).waitFor()
 await page.screenshot({path:'artifacts/update-checksums.png'})
 const example=resolve(data,'download (1).zip')
 await writeFile(example,'private fixture content')
 await app.evaluate(({dialog},file)=>{
  dialog.showOpenDialog=async()=>({canceled:false,filePaths:[file]})
 },example)
 await page.getByRole('button',{name:'核对下载文件',exact:true}).click()
 await page.getByText(/文件类型、大小或 SHA-256 与当前发布记录不符/).waitFor()
 await app.evaluate(()=>{
  const data='private fixture content',u=global.testUpdates
  u.state.available.assets[0].size=data.length
  u.state.available.assets[0].sha256=process.getBuiltinModule('node:crypto').createHash('sha256').update(data).digest('hex')
 })
 await page.getByRole('button',{name:'核对下载文件',exact:true}).click()
 await page.getByText(/文件大小和 SHA-256 一致/).waitFor()
 assert.ok(!JSON.stringify(await page.evaluate(()=>window.servers.updateSnapshot())).includes('download (1)'))
 await page.screenshot({path:'artifacts/update-verified.png'})
 await app.evaluate(()=>{
  const u=global.testUpdates, {manifest}=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')('./tests/update-fixtures.cjs')
  const {path:name,sha512}=manifest(u.state.available.version)
  u.set({installed:true,phase:'available',verified:'',available:{...u.state.available,assets:[{name,sha512,size:230686720}]}})
  u.verify=async()=>{}
  u.updater={downloadUpdate:async token=>{
   u.set({progress:48,transferred:110100480})
   await new Promise(r=>{global.finishDownload=r;token.onCancel(r)})
  }}
 })
 await page.getByRole('button',{name:'下载更新',exact:true}).click()
 await page.getByText('正在下载并校验 48%',{exact:true}).waitFor()
 await page.getByRole('button',{name:'取消下载',exact:true}).click()
 await page.getByRole('button',{name:'下载更新',exact:true}).click()
 await page.getByText('正在下载并校验 48%',{exact:true}).waitFor()
 await page.screenshot({path:'artifacts/update-downloading.png'})
 await app.evaluate(()=>global.finishDownload())
 await page.getByRole('button',{name:'稍后再说',exact:true}).click()
 assert.equal(await page.getByLabel('更新通道',{exact:true}).isEnabled(),true)
 await page.getByRole('button',{name:'下载更新',exact:true}).click()
 await page.getByText('正在下载并校验 48%',{exact:true}).waitFor()
 await app.evaluate(()=>global.finishDownload())
 await page.getByRole('button',{name:'重启并更新',exact:true}).waitFor()
 await app.evaluate(({dialog})=>{dialog.showMessageBox=async()=>({response:1});global.testUpdates.activity=()=>({tasks:1,operations:1,sessions:2})})
 await page.getByRole('button',{name:'重启并更新',exact:true}).click()
 await page.getByRole('button',{name:'取消等待',exact:true}).waitFor()
 const blocked=await page.evaluate(async()=>{try{await window.servers.send({conversationId:'blocked',text:'no dispatch'});return false}catch{return true}});assert.equal(blocked,true)
 const transferBlocked=await page.evaluate(async()=>{try{await window.servers.transferFile('x','/tmp/file',true);return false}catch(e){return e.message.includes('更新')}});assert.equal(transferBlocked,true)
 await page.screenshot({path:'artifacts/update-waiting.png'})
 await page.getByRole('button',{name:'取消等待',exact:true}).click()
 assert.equal(await app.evaluate(()=>global.testUpdates.blockNew),false)
 await app.evaluate(({BrowserWindow})=>{const w=BrowserWindow.getAllWindows()[0];w.setSize(960,720);w.webContents.setZoomFactor(1.25)})
 await page.waitForTimeout(400)
 await page.getByRole('button',{name:'软件更新',exact:true}).click()
 await page.waitForTimeout(200)
 assert.equal(await page.locator('.update-status span').isVisible(),false)
 const compact=await app.evaluate(async({BrowserWindow})=>(await BrowserWindow.getAllWindows()[0].webContents.capturePage()).toDataURL())
 await writeFile('artifacts/update-compact.png',Buffer.from(compact.split(',')[1],'base64'))
 assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false)
 await page.getByRole('button',{name:'稍后再说',exact:true}).click()
 await app.evaluate(()=>{global.testUpdates.set({installed:false,phase:'idle',available:null});global.testUpdates.fetch=async()=>{throw Error('offline')}})
 await page.getByRole('button',{name:'检查更新',exact:true}).click()
 await page.getByText('无法检查更新，请检查网络或稍后重试；发布源可能尚未就绪。',{exact:true}).waitFor()
 const rect=await page.getByRole('button',{name:'检查更新',exact:true}).boundingBox();assert.ok(rect.x+rect.width <= await page.evaluate(()=>innerWidth),'update action fits narrow viewport')
 assert.deepEqual(errors,[])
 console.log('PASS update preferences, Markdown, hashes, cancel/retry, defer, wait/cancel, blocked IPC, compact layout and error recovery')
} finally { await app.close() }
