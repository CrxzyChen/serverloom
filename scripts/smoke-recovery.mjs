import { _electron as electron } from 'playwright'
import { mkdtemp, mkdir, readFile, writeFile } from 'node:fs/promises'
import { resolve, join } from 'node:path'
import assert from 'node:assert/strict'
await mkdir('artifacts',{recursive:true})
const data=await mkdtemp(resolve('artifacts/recovery-'))
const file=join(data,'servers.json')
async function boot(args,fn) {
  const app=await electron.launch({args:['.',...args],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
  try {
    const page=await app.firstWindow(), errors=[]
    page.on('pageerror',e=>errors.push(e.message))
    page.setDefaultTimeout(11000)
    const actual=await app.evaluate(({app})=>app.getPath('userData'))
    assert.equal(resolve(actual),data)
    await fn(app,page,name=>page.getByRole('button',{name,exact:true}))
    assert.deepEqual(errors,[])
  } catch(e) {
    console.error(data)
    await app.windows()[0]?.screenshot({path:join(data,'error.png')}).catch(()=>{})
    throw e
  } finally { await app.close() }
}
let name
await boot([],async(app,page,button)=>{
  await page.waitForFunction(async()=>!!(await window.servers.updateSnapshot()))
  await page.evaluate(()=>window.servers.saveServer({name:'开发节点',host:'dev.invalid',user:'test',authType:'sshAgent'}))
  await button('运行时设置').click()
  const output=join(data,'support.json')
  await app.evaluate(({dialog},path)=>{dialog.showSaveDialog=async()=>({canceled:false,filePath:path})},output)
  await button('预览诊断摘要').click()
  const summary=page.getByRole('dialog',{name:'本机诊断摘要'})
  const body=await summary.getByLabel('待导出的内容').textContent()
  assert.doesNotMatch(body,/dev\.invalid|开发节点|sshAgent/)
  assert.equal(JSON.parse(body).components.startup,'normal')
  await page.screenshot({path:join(data,'diagnostic.png')})
  await button('另存为 JSON').click()
  await summary.getByText('已保存到所选位置。').waitFor()
  assert.equal(await readFile(output,'utf8'),body)
  await button('关闭摘要').click()
  await button('立即备份').click()
  await page.getByText('已在本机加密保存台账').waitFor()
  name=await page.evaluate(async()=>(await window.servers.backups()).snapshots[0].name)
  assert.ok(name.startsWith('manual-'))
  assert.doesNotMatch(await readFile(join(data,'update-backups',name),'utf8'),/dev\.invalid/)
  await button('预览恢复').click()
  await button('进入恢复模式').scrollIntoViewIfNeeded()
  await page.screenshot({path:join(data,'backups.png')})
  await app.evaluate(({dialog})=>{dialog.showMessageBox=async()=>({response:0})})
  await button('进入恢复模式').click()
  await button('返回备份列表').click()
  await assert.rejects(page.evaluate(()=>window.servers.restoreBackup({confirmed:true})),/No handler registered/)
})
// Only the isolated fixture is corrupted. No system user-data path is read.
await writeFile(file,'{broken')
await boot([],async(app,page,button)=>{
  await page.getByRole('heading',{name:'本机恢复模式'}).waitFor()
  await page.getByText(/原始文件尚未更改/).waitFor()
  await button('预览诊断摘要').click()
  const info=JSON.parse(await page.getByLabel('待导出的内容').textContent())
  assert.equal(info.components.startup,'recovery')
  assert.equal(info.components.ledger,'unavailable')
  await button('关闭摘要').click()
  await assert.rejects(page.evaluate(()=>window.servers.load()),/No handler registered/)
  await button('预览恢复').click()
  await page.getByText(/开发节点/).waitFor()
  assert.ok(await button('确认恢复台账').isDisabled())
  await app.evaluate(({BrowserWindow})=>{
    const win=BrowserWindow.getAllWindows()[0];win.setSize(720,760);win.webContents.setZoomFactor(1.25)
  })
  await page.getByRole('checkbox').focus()
  await page.keyboard.press('Space')
  assert.equal(await button('确认恢复台账').isEnabled(),true)
  assert.equal(await page.locator('.backup-center').evaluate(e=>e.scrollWidth<=e.clientWidth+1),true)
  await button('确认恢复台账').scrollIntoViewIfNeeded()
  await app.evaluate(async({BrowserWindow},path)=>{
    const image=await BrowserWindow.getAllWindows()[0].webContents.capturePage()
    process.getBuiltinModule('fs').writeFileSync(path,image.toPNG())
  },join(data,'emergency.png'))
  await button('确认恢复台账').click()
  await button('重新启动 ServerLoom').waitFor()
  const restored=JSON.parse(await readFile(file,'utf8'))
  assert.equal(restored.scheduler.paused,true)
  assert.equal(restored.servers[0].name,'开发节点')
})
await boot(['--serverloom-recovery','--serverloom-snapshot='+name],async(app,page,button)=>{
  await button('确认恢复台账').waitFor()
  assert.equal(await page.getByRole('checkbox').isChecked(),false)
})
await boot([],async(app,page)=>{
  await page.locator('.server-row').filter({hasText:'开发节点'}).waitFor()
  const state=await page.evaluate(()=>window.servers.schedulerSnapshot())
  assert.equal(state.paused,true)
  assert.equal(state.runs.length,0)
})
console.log('PASS backup, protected OS storage, damaged startup, isolated restore, relaunch and manual recovery · '+data)
