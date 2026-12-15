import {fileDesktop} from './fixtures/file-desktop.mjs'
import assert from 'node:assert/strict'
import {readFile} from 'node:fs/promises'
import {join} from 'node:path'

await fileDesktop('file-drafts',async({app,page,pane,file,dialog,remote,snap,layout,data})=>{
  page.on('dialog',d=>d.accept().catch(()=>{}))
  const original=await remote('/srv/app.conf')
  const text='synthetic-private-draft=42\n'
  const editor=pane.locator('.file-editor-input')
  const begin=async()=>{
    await file('app.conf').click()
    await file('编辑').click()
    await editor.waitFor()
  }
  await begin()
  await editor.fill(text)
  assert.deepEqual(await page.evaluate(()=>window.servers.draftList()),[])
  await pane.getByLabel('本机加密草稿',{exact:true}).filter({visible:true}).check()
  await pane.getByText('本机已加密',{exact:true}).waitFor()
  assert.doesNotMatch(await readFile(join(data,'file-drafts.slbk'),'utf8'),/synthetic-private|app\.conf/)
  assert.doesNotMatch(await readFile(join(data,'servers.json'),'utf8'),/synthetic-private/)
  await app.evaluate(()=>{global.fileScenario.fs.put('/srv/app.conf','new revision\n')})
  await page.reload()
  await page.locator('.server-row').filter({hasText:'开发环境'}).click()
  await page.locator('.workspace-actions').getByRole('button',{name:/文件管理器/}).click()
  await begin()
  await file('恢复草稿 · 1').click()
  await dialog.getByText(/远端基准已变化/).waitFor()
  await layout('dialog[open]','.edit-tools')
  await snap('recover-draft')
  await file('载入本机草稿').click()
  assert.equal(await editor.inputValue(),text)
  assert.ok(await file('保存').isDisabled())
  assert.equal(await remote('/srv/app.conf'),'new revision\n')
  await snap('conflict')
  assert.notEqual(original,text)
  await page.getByRole('button',{name:'运行时设置',exact:true}).click()
  await page.getByRole('button',{name:'管理草稿 · 1'}).click()
  await dialog.getByRole('button',{name:'查看原文'}).click()
  assert.equal(await dialog.locator('textarea').inputValue(),text)
  await page.keyboard.press('Escape')
  assert.equal(await remote('/srv/app.conf'),'new revision\n')
})
