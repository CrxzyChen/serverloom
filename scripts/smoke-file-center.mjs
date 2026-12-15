import { fileDesktop } from './fixtures/file-desktop.mjs'
import { join } from 'node:path'
import { readFile } from 'node:fs/promises'
import assert from 'node:assert/strict'

await fileDesktop('file-center',async({app,page,pane,button,file,dialog,remote,target,snap,layout})=>{
  const local=pane.getByRole('region',{name:'本地文件'})
  const openCenter=()=>button('传输中心').click()
  await file('本地与远端双栏').click()
  await button('选择本地目录').click()
  await local.getByText(/没有文件/).waitFor()
  await pane.getByLabel('勾选 app.conf',{exact:true}).check()
  await file('下载 1 项').click()
  await dialog.getByText(/1 个文件 · 0 个目录/).waitFor()
  await button('开始下载').click()
  await local.getByLabel('勾选本地 app.conf').waitFor()
  assert.equal(await readFile(join(target,'app.conf'),'utf8'),await remote('/srv/app.conf'))
  await file('关闭传输结果').click()
  await file('archive').click()
  await local.getByLabel('勾选本地 app.conf').check()
  await layout('.file-desk','.remote-pane','.local-list')
  await snap('split')
  await local.getByRole('button',{name:'上传所选 1'}).click()
  await button('开始上传').click()
  await pane.getByText(/上传完成 · 成功 1/).waitFor()
  assert.equal(await remote('/srv/archive/app.conf'),await remote('/srv/app.conf'))
  await file('关闭传输结果').click()
  await file('本地与远端双栏').click()
  // Fail two files on this channel. The fresh retry channel shares the same
  // fixture contents and must run only those items the operator chose.
  await app.evaluate(()=>{
    const sftp=global.fileScenario.active
    sftp.put('/srv/archive/red.txt','red')
    sftp.put('/srv/archive/blue.txt','blue')
    const original=sftp.read
    sftp.read=function(handle,...args) {
      if (handle.path.endsWith('.txt')) return args.at(-1)(new Error('read failed'))
      return original.call(this,handle,...args)
    }
  })
  await file('刷新目录').click()
  await pane.getByLabel('勾选 red.txt',{exact:true}).check()
  await pane.getByLabel('勾选 blue.txt',{exact:true}).check()
  await file('下载 2 项').click()
  await pane.getByText(/下载未全部完成/).waitFor()
  await openCenter()
  await dialog.getByRole('button',{name:'选择未完成项'}).click()
  await dialog.getByLabel('/srv/archive/red.txt').check()
  await snap('select-retry')
  await dialog.getByRole('button',{name:'重试所选 1 项'}).click()
  await dialog.locator('article').first().getByText('已完成',{exact:true}).waitFor()
  assert.equal(await readFile(join(target,'red.txt'),'utf8'),'red')
  await assert.rejects(readFile(join(target,'blue.txt')),{code:'ENOENT'})
  await dialog.getByRole('button',{name:'重试未完成项',exact:true}).click()
  await dialog.locator('article').first().filter({hasText:'blue.txt'}).getByText('已完成',{exact:true}).waitFor()
  assert.equal(await readFile(join(target,'blue.txt'),'utf8'),'blue')
  await button('关闭传输中心').click()
  await file('关闭传输结果').click()
  await file('新建文件标签').click()
  await page.getByRole('tab',{name:/文件管理器 2/}).waitFor()
  assert.equal(await pane.getByLabel('服务器目录',{exact:true}).inputValue(),'/srv/archive')
  await app.evaluate(()=>{
    const fixture=global.fileScenario,sftp=fixture.active
    sftp.put('/srv/archive/sample.bin',Buffer.alloc(819200,71))
    const read=sftp.read
    sftp.read=function(...args) {
      sftp.read=read
      fixture.release=()=>{read.apply(sftp,args);fixture.release=null}
    }
  })
  await file('刷新目录').click()
  await pane.getByLabel('勾选 sample.bin',{exact:true}).check()
  await file('下载 1 项').click()
  await file('转入后台').waitFor()
  await openCenter()
  await dialog.getByRole('button',{name:'暂停',exact:true}).click()
  await dialog.getByText('已暂停',{exact:true}).waitFor()
  await button('关闭传输中心').click()
  await file('转入后台').click()
  await pane.getByText(/已转入后台/).waitFor()
  await app.evaluate(()=>global.fileScenario.release())
  await page.getByRole('button',{name:/关闭 文件管理器 2/}).click()
  assert.equal(await page.getByRole('tab',{name:/文件管理器/}).count(),1)
  await openCenter()
  await dialog.getByText('已暂停',{exact:true}).waitFor()
  await layout('dialog[open]')
  await snap('paused')
  await dialog.getByRole('button',{name:'继续',exact:true}).click()
  await dialog.locator('article').filter({hasText:'sample.bin'}).getByText('已完成',{exact:true}).waitFor()
  assert.deepEqual(await readFile(join(target,'sample.bin')),Buffer.alloc(819200,71))
  await button('关闭传输中心').click()
  await file('本地与远端双栏').click()
  await app.evaluate(({BrowserWindow})=>{
    const win=BrowserWindow.getAllWindows()[0]
    win.setSize(940,740)
    win.webContents.setZoomFactor(1.5)
  })
  if(await button('收起 Copilot').isVisible()) await button('收起 Copilot').click()
  if(await button('收起功能侧栏').isVisible()) await button('收起功能侧栏').click()
  await pane.getByRole('navigation',{name:'双栏切换'}).waitFor()
  await local.waitFor()
  await pane.getByRole('button',{name:/远端 · /}).click()
  await pane.locator('.remote-pane').waitFor()
  await layout('.pane-switch','.file-desk','.remote-pane')
  await snap('compact')
  assert.ok(await pane.evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  await file('关闭双栏').click()
})
