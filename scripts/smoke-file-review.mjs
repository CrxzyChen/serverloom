import {fileDesktop} from './fixtures/file-desktop.mjs'
import assert from 'node:assert/strict'

await fileDesktop('file-review',async({app,page,file,button,dialog,pane,layout,remote,snap})=>{
  page.on('dialog',d=>d.accept().catch(()=>{}))
  await file('app.conf').click()
  await file('编辑').click()
  const text='saved on server\n'
  await pane.locator('.file-editor-input').fill(text)
  await app.evaluate(()=>{
    const fs=global.fileScenario.active
    const apply=fs.ext_openssh_rename.bind(fs)
    fs.ext_openssh_rename=(from,to,cb)=>apply(from,to,()=>cb(new Error('missing response')))
  })
  await file('保存').click()
  await pane.getByText(/传输中心只读核对保存结果/).filter({visible:true}).waitFor()
  await file('保存').click()
  await pane.getByText(/上次保存结果尚未核对/).filter({visible:true}).waitFor()
  await file('核对保存结果').click()
  await dialog.getByRole('button',{name:'只读核对结果'}).click()
  await dialog.getByText(/目标与本次内容相同/).waitFor()
  assert.equal(await remote('/srv/app.conf'),text)
  await layout('dialog[open]','.review')
  await snap('verified')
  await dialog.getByRole('button',{name:'关闭传输中心'}).click()
  await file('退出编辑').click()
})
