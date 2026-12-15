const { join } = require('node:path')
const { BackupCenter } = require('./backup-center.cjs')

// Recovery uses a standalone process before initializing SSH, scheduling or AI.
// No caller can apply a snapshot to an active desktop session.
async function setupRecovery({ app, safeStorage, dialog, handle, store, dev, openWindow, blocked, prepareRestart }) {
  const backup = new BackupCenter(store.file,app.getVersion(),safeStorage)
  const recover = '--serverloom-recovery'
  const requested = process.argv.includes(recover)
  const reason = await backup.preflight().catch(()=>'无法读取本机数据目录，请检查可用空间和访问权限。')
  const isolated = requested || !!reason
  const selected = process.argv.find(arg=>arg.startsWith('--serverloom-snapshot='))?.split('=')[1]
  let restarting = false, busy = false
  function restart(args) {
    app.relaunch({args: [...(app.isPackaged ? [] : [app.getAppPath()]),...args]})
    restarting = true
    app.quit()
  }
  handle('backup:list',async () => ({...await backup.list(),isolated,reason,selected:isolated ? selected : null}))
  handle('backup:preview',name=>backup.preview(name))
  if (isolated) {
    handle('backup:restore',async value=>{
      if (busy || restarting || value?.confirmed !== true) throw new Error('请核对恢复内容')
      busy = true
      try {
        await backup.restore(value.name,value.token)
        return true
      } finally { busy=false }
    })
    handle('backup:return',async ()=>{
      if (busy || restarting) return
      if (await backup.preflight()) throw new Error('台账尚不可用，请选择有效的备份，或关闭窗口后检查本机文件')
      restart([])
    })
    const win = openWindow()
    win.on('close',e=>{ if (busy) e.preventDefault() })
    win.on('closed',()=>app.quit())
    if (dev) await win.loadURL('http://127.0.0.1:5173/#recovery')
    else await win.loadFile(join(__dirname,'../dist/index.html'),{hash:'recovery'})
    return { isolated:true }
  }
  const daily = async () => {
    try { await backup.create(await store.read(),'daily') }
    catch { backup.error='自动备份失败，请检查本机加密服务、空间和目录权限。' }
  }
  await daily()
  const timer = setInterval(daily, 3600000)
  timer.unref()
  app.once('will-quit',()=>clearInterval(timer))
  handle('backup:create',async ()=>backup.create(await store.read()))
  handle('backup:enter',async name=>{
    if (busy || restarting) throw new Error('正在进入恢复模式')
    busy=true
    try {
      await backup.preview(name)
      const message = '请先完成任务、传输及未保存的编辑，并取消正在等待的更新'
      if (blocked()) throw new Error(message)
      const choice = await dialog.showMessageBox({
        type:'question',message:'重启到备份恢复模式？',
        detail:'这一步不会更改台账。SSH 与文件连接将断开，核对备份后还需再次确认。',
        buttons:['暂不重启','重启到恢复模式'],defaultId:0,cancelId:0
      })
      if (choice.response !== 1) return
      if (blocked()) throw new Error(message)
      await prepareRestart()
      restart([recover,'--serverloom-snapshot='+name])
    } finally { busy=false }
  })
  return { isolated:false, backup }
}
module.exports = {setupRecovery}
