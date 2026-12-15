import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp, writeFile, readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts', { recursive:true })
const data = await mkdtemp(resolve('artifacts/file-workflow-'))
const uploads = [resolve(data,'01-upload'),resolve(data,'02-upload')]
await writeFile(uploads[0],'one')
await writeFile(uploads[1],'two')
const app = await electron.launch({ args:['.'], env:{...process.env, SERVERS_TEST_DATA:data, SERVERS_DEV:'0'} })
try {
  const page = await app.firstWindow(), errors = []
  page.setDefaultTimeout(9000)
  page.on('pageerror',e=>errors.push(e.message))
  await app.evaluate(({BrowserWindow,dialog,clipboard,Notification},{data,uploads})=>{
    Notification.isSupported = () => false
    const require = process.getBuiltinModule('module').createRequire(process.cwd() + '/package.json')
    const { Workbench } = require('./electron/workbench.cjs')
    const { SftpFixture } = require('./tests/fixtures/sftp.cjs')
    const { forRenderer, checkConnectionVersion } = require('./electron/store.cjs')
    const window = BrowserWindow.getAllWindows()[0]
    window.setSize(1490,930)
    const sftp = new SftpFixture()
    sftp.put('/etc','',0o700,true)
    sftp.put('/etc/logs','',0o700,true)
    sftp.put('/etc/alpha.conf','first\nunchanged')
    sftp.put('/etc/bravo.conf','second')
    sftp.put('/etc/.hidden','hidden')
    for (let i=0;i<506;i++) sftp.put('/etc/zz-'+String(i).padStart(3,'0'),String(i))
    const fixture = global.filesTest = {sftp, connections:[], clipboard:[], inputs:[], choices:[]}
    clipboard.writeText = value=>fixture.clipboard.push(value)
    dialog.showOpenDialog = async (_, options)=>({canceled:false,filePaths:options.properties.includes('openDirectory')?[data]:uploads})
    dialog.showSaveDialog = async (_, options)=>{fixture.choices.push(options.defaultPath);return {canceled:false,filePath:require('node:path').join(data,'saved-copy')}}
    dialog.showMessageBoxSync = (_,options)=>{fixture.message=options.message;return 0}
    Workbench.prototype.open = async function(serverId,kind,cols,rows,quiet,version,options={}) {
      const stored=(await this.store.read()).servers.find(s=>s.id===serverId)
      checkConnectionVersion(stored,version)
      const server=forRenderer(stored), id=kind+'-'+(fixture.connections.length+1)
      fixture.connections.push(id)
      const stream={ setWindow(){}, close(){}, write(text){fixture.inputs.push([id,text])} }
      const channel = new SftpFixture()
      channel.files = sftp.files
      fixture.jump = path => this.emit({method:'workbench/openPanel',params:{kind,server,path}})
      if (kind === 'files') fixture.sftp = channel
      this.sessions.set(id,{kind,server,version,stream,sftp:kind==='files'?channel:undefined,client:{end(){},destroy(){}}})
      const send = params=>this.emit({method:'workbench/event',params})
      if (kind==='ssh') {
        for(let i=0;i<550;i++) send({type:'data',id:'noise',requestId:'unrelated',data:'noise'})
        send({type:'data',id,requestId:options.requestId,data:'welcome '+id+'\r\n中文日志 one\r\n中文日志 two\r\n$ '})
      } else fixture.drop=()=>send({type:'closed',id})
      return {id,server,home:'/etc'}
    }
  },{data,uploads})
  await page.evaluate(()=>window.servers.saveServer({name:'Files test',host:'demo.example.invalid',port:2222,user:'dev',authType:'sshAgent'}))
  await page.reload()
  const button = name=>page.getByRole('button',{name,exact:true})
  const pane=page.locator('.files-pane:visible')
  const file = name=>pane.getByRole('button',{name,exact:true})
  const dialog = page.getByRole('dialog')
  const address = pane.getByLabel('服务器目录',{exact:true})
  const search = pane.getByLabel('查找文件名')
  const text = path=>app.evaluate((_,path)=>global.filesTest.sftp.at(path).data.toString(),path)
  const screenshot = name=>page.screenshot({path:resolve(data,name+'.png'),scale:'css'})
  await page.locator('.server-row').filter({hasText:'Files test'}).click()
  await button('分项诊断').click()
  await page.getByRole('dialog',{name:'SSH 连接诊断'}).waitFor()
  await dialog.getByRole('button',{name:'关闭',exact:true}).click()
  await page.locator('.workspace-actions').getByRole('button',{name:/文件管理器/}).click()
  await file('alpha.conf').waitFor()
  assert.ok(await pane.locator('.crumbs').evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  await screenshot('directory')
  await address.fill('/tmp/missing')
  assert.equal(await file('上传').isEnabled(),false)
  await address.press('Enter')
  await pane.getByRole('alert').filter({hasText:'找不到'}).waitFor()
  for (const label of ['新建文件','新建目录','上传','在终端打开']) assert.ok(await file(label).isDisabled())
  await file('返回原目录').click()
  assert.equal(await address.inputValue(),'/etc')
  for (let pass=0;pass<2;pass++) {
    await app.evaluate(()=>global.filesTest.jump('/etc/logs'))
    await page.waitForFunction(()=>document.querySelector('[aria-label="服务器目录"]').value==='/etc/logs')
    await file('上级目录').click()
    await file('alpha.conf').waitFor()
  }
  await pane.getByRole('button',{name:/继续加载/}).click()
  await file('zz-505').waitFor()
  await file('添加常用目录').click()
  await search.fill('ZZ-505')
  await search.press('Enter')
  await pane.getByText(/匹配“ZZ-505”/).waitFor()
  assert.equal(await pane.locator('tbody tr').count(),1)
  await search.fill('')
  await search.press('Enter')
  await file('alpha.conf').click()
  await pane.locator('.file-preview').waitFor()
  await pane.locator('tbody tr').filter({hasText:'bravo.conf'}).locator('td').nth(2).click()
  assert.equal(await pane.locator('.file-preview').count(),0)
  await file('复制路径').click()
  assert.equal(await app.evaluate(()=>global.filesTest.clipboard.at(-1)),'/etc/bravo.conf')
  await file('下载').click()
  await pane.getByText(/下载完成/).waitFor()
  assert.equal(await readFile(resolve(data,'saved-copy'),'utf8'),'second')
  assert.deepEqual(await app.evaluate(()=>global.filesTest.choices),['bravo.conf'])
  await file('alpha.conf').click()
  await pane.locator('.file-preview').waitFor()
  await app.evaluate(()=>{
    const fixture=global.filesTest, sftp=fixture.sftp, read=sftp.read
    sftp.read = function(...args) {
      sftp.read=read
      fixture.release=()=>{read.apply(sftp,args);fixture.release=null}
    }
  })
  await file('下载').click()
  await pane.getByLabel('当前文件进度').waitFor()
  await screenshot('transfer')
  assert.match(await app.evaluate(({app})=>{app.quit();return global.filesTest.message}),/正在传输/)
  page.once('dialog',d=>d.dismiss())
  await page.getByRole('button',{name:/关闭 文件管理器/}).click()
  await file('取消传输').click()
  await app.evaluate(()=>global.filesTest.release())
  await pane.getByText(/下载已取消 · 成功 0/).waitFor()
  assert.equal(await readFile(resolve(data,'saved-copy'),'utf8'),'second')
  await file('重试未完成项').click()
  await pane.getByText(/下载完成/).waitFor()
  assert.equal(await readFile(resolve(data,'saved-copy'),'utf8'),'first\nunchanged')
  await pane.getByLabel('勾选 alpha.conf').check()
  await pane.getByLabel('勾选 bravo.conf').check()
  await file('复制路径 · 2').click()
  assert.equal(await app.evaluate(()=>global.filesTest.clipboard.at(-1)),'/etc/alpha.conf\n/etc/bravo.conf')
  await pane.locator('tbody tr').filter({hasText:'bravo.conf'}).locator('td').nth(2).click()
  assert.equal(await pane.locator('tbody input:checked').count(),0)
  await pane.getByLabel('勾选 alpha.conf').check()
  await pane.getByLabel('勾选 bravo.conf').check()
  await file('下载 2 项').click()
  await pane.getByText(/下载完成 · 成功 2/).waitFor()
  assert.equal(await readFile(resolve(data,'alpha.conf'),'utf8'),'first\nunchanged')
  await file('取消勾选').click()
  await file('上传').click()
  await pane.getByText(/上传完成 · 成功 2/).waitFor()
  await pane.getByText(/逐项结果/).click()
  assert.match(await pane.locator('.outcomes').innerText(),/已完成[\s\S]*\/etc\/02-upload/)
  await file('关闭传输结果').click()
  assert.equal(await text('/etc/02-upload'),'two')
  await file('01-upload').waitFor()
  async function change(label,name){
    await file(label).click()
    await dialog.getByRole('textbox').fill(name)
    await dialog.getByRole('button',{name:'确认',exact:true}).click()
    await dialog.waitFor({state:'hidden'})
  }
  await change('新建目录','drafts')
  await change('新建文件','notes')
  await pane.locator('tbody tr').filter({hasText:'notes'}).locator('td').nth(2).click()
  await change('重命名或移动','/etc/drafts/new.conf')
  assert.equal(await text('/etc/drafts/new.conf'),'')
  await address.fill('/etc/drafts/new.conf')
  await address.press('Enter')
  await file('编辑').waitFor()
  assert.equal(await address.inputValue(),'/etc/drafts')
  await pane.getByLabel('常用目录',{exact:true}).selectOption('/etc')
  await file('alpha.conf').click()
  await file('编辑').click()
  const editor=pane.locator('.file-editor-input')
  await editor.fill('local changes\nunchanged')
  await app.evaluate(()=>{global.filesTest.sftp.put('/etc/alpha.conf','remote changes\nunchanged');global.filesTest.drop()})
  await pane.getByRole('alert').filter({hasText:'连接已断开'}).waitFor()
  assert.equal(await editor.isEditable(),false)
  assert.ok(await file('保存').isDisabled())
  await file('重新连接').click()
  await pane.getByLabel('文件版本冲突').waitFor()
  assert.equal(await editor.inputValue(),'local changes\nunchanged')
  assert.equal(await text('/etc/alpha.conf'),'remote changes\nunchanged')
  await screenshot('conflict')
  page.once('dialog',d=>d.accept())
  await file('保留草稿并更新基准').click()
  await editor.press('Control+s')
  await pane.getByText('已保存',{exact:true}).waitFor()
  assert.equal(await text('/etc/alpha.conf'),'local changes\nunchanged')
  await file('退出编辑').click()

  const composer = page.getByRole('textbox',{name:'发送给 Codex 的任务',exact:true})
  await composer.fill('保留当前草稿')
  await file('交给 Copilot').click()
  assert.equal(await dialog.getByLabel('包含已预览的文件内容').isChecked(),false)
  await dialog.getByRole('button',{name:'取消',exact:true}).click()
  assert.equal(await composer.inputValue(),'保留当前草稿')
  await file('交给 Copilot').click()
  await dialog.getByRole('button',{name:'创建草稿'}).click()
  await page.waitForFunction(()=>document.querySelector('textarea[aria-label="发送给 Codex 的任务"]')?.value.includes('/etc/alpha.conf'))
  assert.doesNotMatch(await composer.inputValue(),/local changes/)
  await page.waitForFunction(()=>JSON.parse(localStorage.getItem('servers-workbench')||'{}').sessions?.some(s=>s.draft==='保留当前草稿'))
  await screenshot('draft')
  await file('交给 Copilot').click()
  await dialog.getByLabel('包含已预览的文件内容').check()
  await dialog.getByRole('button',{name:'创建草稿'}).click()
  await page.waitForFunction(()=>JSON.parse(localStorage.getItem('servers-workbench')||'{}').sessions?.[0]?.draft.includes('local changes'))
  assert.match(await composer.inputValue(),/local changes\nunchanged/)
  assert.equal((await page.evaluate(()=>window.servers.schedulerSnapshot())).runs.length,0)
  // Capture all thread and turn requests before exercising the actual IPC queue.
  await app.evaluate(()=>{
    const require = process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
    const {Runtime} = require('./electron/runtime.cjs')
    const original = Runtime.prototype.request
    const fixture = global.filesTest
    fixture.turns = []
    Runtime.prototype.request = async function(method, params) {
      if (method.startsWith('thread/')) {
        fixture.instructions = params.developerInstructions
        return { thread:{ id:'file-thread' } }
      }
      if (method.startsWith('turn/')) {
        if (method!=='turn/start') throw new Error('Unexpected fixture turn')
        fixture.turns.push(params)
        this.currentTurn = { threadId:params.threadId, turnId:'file-turn' }
        try { await this.toolHandler({...this.currentTurn,tool:'servers_list',arguments:{}},new AbortController().signal) }
        catch(e) { fixture.denied = e.message }
        this.currentTurn = null
        this.emit('event',{method:'turn/completed',params:{threadId:params.threadId,turn:{id:'file-turn',status:'completed'}}})
        return {turn:{id:'file-turn'}}
      }
      return original.call(this,method,params)
    }
  })
  const submit = async stale=>{
    const {runId} = await page.evaluate(async stale=>{
      const {sessions:[s]} = JSON.parse(localStorage.getItem('servers-workbench'))
      const {settings,settingsVersion} = await window.servers.copilotSnapshot(s.id,true)
      return window.servers.send({conversationId:s.id,settings,settingsVersion,text:s.draft,serverId:s.serverId,fileVersion:stale?'stale':s.fileVersion})
    },stale)
    return page.evaluate(async id=>{
      const until = Date.now()+9000
      while(Date.now()<until) {
        const run=(await window.servers.schedulerSnapshot()).runs.find(r=>r.id===id)
        if (['failed','completed','interrupted'].includes(run?.status)) return run
        await new Promise(resolve=>setTimeout(resolve,30))
      }
      throw new Error('File analysis run did not settle')
    },runId)
  }
  assert.match((await submit(true)).error,/连接配置已变化/)
  assert.equal((await submit(false)).status,'completed')
  const probe=await app.evaluate(()=>({turns:global.filesTest.turns,denied:global.filesTest.denied,instructions:global.filesTest.instructions}))
  assert.equal(probe.turns.length,1)
  assert.equal(probe.turns[0].input[0].text,await composer.inputValue())
  assert.deepEqual(probe.turns[0].environments,[])
  assert.deepEqual(probe.turns[0].sandboxPolicy,{type:'readOnly',networkAccess:false})
  assert.doesNotMatch(probe.instructions,/demo\.example\.invalid/)
  assert.match(probe.denied,/文件只读分析/)
  await file('在终端打开').click()
  const terminal = page.locator('.terminal-pane:visible')
  const output = terminal.locator('.xterm-rows')
  const inputs = ()=>app.evaluate(()=>global.filesTest.inputs)
  await output.filter({hasText:'welcome ssh-3'}).waitFor()
  assert.deepEqual(await inputs(),[['ssh-3',"cd -- '/etc'"]])
  await page.keyboard.press('Control+Shift+f')
  const box = terminal.getByLabel('查找关键字')
  await box.fill('中文日志')
  await terminal.getByRole('status').filter({hasText:/[12] \/ 2/}).waitFor()
  await box.press('Enter')
  await screenshot('search')
  await box.press('Escape')
  assert.equal(await box.count(),0)
  await button('新建终端').click()
  await output.filter({hasText:'welcome ssh-4'}).waitFor()
  assert.equal(await page.getByRole('tab',{name:/SSH 终端/}).count(),2)
  await page.keyboard.type('z')
  await page.getByRole('tab',{name:/SSH 终端 ·/}).click()
  await terminal.getByRole('button',{name:'重新连接'}).click()
  await output.filter({hasText:'welcome ssh-5'}).waitFor()
  assert.match(await output.innerText(),/welcome ssh-3[\s\S]*重新连接/)
  assert.deepEqual(await inputs(),[['ssh-3',"cd -- '/etc'"],['ssh-4','z']])
  await page.getByRole('tab',{name:/文件管理器/}).click()
  for(const name of ['收起 Copilot','收起功能侧栏']) if(await button(name).isVisible()) await button(name).click()
  await app.evaluate(({BrowserWindow})=>{ const w=BrowserWindow.getAllWindows()[0];w.setSize(900,710);w.webContents.setZoomFactor(1.5) })
  await page.waitForFunction(()=>innerWidth<=700)
  await app.evaluate(async ({BrowserWindow},path)=>{
    const image=await BrowserWindow.getAllWindows()[0].webContents.capturePage()
    process.getBuiltinModule('fs').writeFileSync(path,image.resize({width:780}).toPNG())
  },resolve(data,'compact.png'))
  assert.ok(await pane.locator('.crumbs').evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  assert.ok(await pane.evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  assert.deepEqual(errors,[])
  console.log('File management, draft recovery, file handoff, SSH search and isolated terminals passed in '+data)
} catch (error) {
  const page=app.windows()[0]
  if(page) {
    page.on('dialog',d=>d.accept().catch(()=>{}))
    await page.screenshot({path:resolve(data,'failure.png'),scale:'css'}).catch(()=>{})
    console.error((await page.locator('body').innerText().catch(()=>'' )).slice(-540))
  }
  console.error(data,error)
  process.exitCode=1
} finally {
  await app.evaluate(({dialog})=>{dialog.showMessageBoxSync=()=>1;global.filesTest?.release?.()}).catch(()=>{})
  await app.close()
}
