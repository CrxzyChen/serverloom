import {_electron as electron} from 'playwright'
import {mkdtemp} from 'node:fs/promises'
import {resolve} from 'node:path'
import assert from 'node:assert/strict'
const data=await mkdtemp(resolve('artifacts/monitor-ui-'))
const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
try{
 const page=await app.firstWindow(),errors=[];page.on('pageerror',e=>errors.push(e.message))
 await app.evaluate(({app,BrowserWindow})=>{
  BrowserWindow.getAllWindows()[0].setSize(1500,950)
  const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
  const {Collector}=require(require('node:path').join(app.getAppPath(),'electron/collector.cjs'))
  global.monitorFixture={installed:false,failInstall:false,failQuery:false,stopped:false,calls:[]}
  Collector.prototype.snapshot=async function(id,q){
   global.monitorFixture.calls.push({id,...q});if(global.monitorFixture.failQuery)throw new Error('测试连接已断开')
   if(!global.monitorFixture.installed)return {installed:false}
   if(global.monitorFixture.stopped)return {installed:true,unavailable:true,error:'采集服务已停止',status:{version:'0.1.0-alpha.1',modules:{}},diagnostic:{reason:'service_stopped',properties:{ActiveState:'inactive'},logs:'fixture service stopped',rawError:'socket missing'}}
   const status={version:'0.1.0-alpha.1',protocol:1,schema:2,lastSample:Math.floor(Date.now()/1000),storageBytes:409600,config:{intervalSeconds:5,budgetMiB:1024,modules:['network','system']},modules:{network:{available:true},system:{available:true}}}
   const points=Array.from({length:80},(_,i)=>({time:q.from+i*45,value:i===30?null:1024*(50+Math.sin(i/4)*25),total:2048,invalid:i===30?1:0,coverageSeconds:45,samples:9,peak:100000}))
   const series={from:q.from,to:q.to,stepSeconds:45,resolutionSeconds:5,points}
   return {installed:true,status,catalog:[{name:'network.rx_bytes',entity:'eth0'}],entity:'eth0',rx:series,tx:{...series,points:points.map(p=>({...p,value:p.value===null?null:p.value/3}))}}
  }
  Collector.prototype.install=async function(){if(global.monitorFixture.failInstall)throw new Error('测试部署失败：需要管理员权限');global.monitorFixture.installed=true;return {installed:true}}
  Collector.prototype.manage=async function(id,action){global.monitorFixture.calls.push({id,action});if(action==='start')global.monitorFixture.stopped=false;if(action==='uninstall')global.monitorFixture.installed=false;return {completed:true}}
 })
 await page.evaluate(()=>window.servers.saveServer({name:'Monitoring fixture',host:'192.0.2.10',user:'test',port:22,authType:'sshAgent'}))
 await page.reload()
 await page.locator('.server-row').filter({hasText:'Monitoring fixture'}).click()
 await page.locator('.workspace-actions').getByRole('button',{name:/网络监控/}).click()
 await page.getByRole('heading',{name:'启用长期网络监控'}).waitFor()
 await page.screenshot({path:resolve('artifacts/monitor-onboarding.png')})
 await page.getByRole('button',{name:'安装并启用',exact:true}).click()
 await app.evaluate(()=>{global.monitorFixture.failInstall=true})
 await page.getByRole('button',{name:'确认并安装',exact:true}).click()
 await page.getByRole('alert').filter({hasText:'测试部署失败'}).waitFor()
 assert.equal(await page.getByRole('button',{name:'确认并安装',exact:true}).isVisible(),true)
 await app.evaluate(()=>{global.monitorFixture.failInstall=false})
 await page.getByRole('button',{name:'确认并安装',exact:true}).click()
 await page.locator('.monitor-metrics').waitFor()
 assert.equal(await page.locator('.monitor-chart .chart-rx').count(),2)
 await page.screenshot({path:resolve('artifacts/monitor-history.png')})
 await page.getByRole('button',{name:'让 Copilot 分析此区间'}).click()
 assert.match(await page.getByRole('textbox',{name:'发送给 Codex 的任务',exact:true}).inputValue(),/servers_monitor_query.*Monitoring fixture/)
 await app.evaluate(()=>{global.monitorFixture.failQuery=true})
 await page.getByRole('button',{name:'刷新监控',exact:true}).click()
 await page.getByRole('alert').filter({hasText:'测试连接已断开'}).waitFor()
 assert.equal(await page.locator('.monitor-metrics').isVisible(),true)
 await page.getByRole('button',{name:'切换 Copilot 面板',exact:true}).click()
 await page.getByRole('button',{name:'切换侧边栏',exact:true}).click()
 await app.evaluate(({BrowserWindow})=>{const w=BrowserWindow.getAllWindows()[0];w.setSize(1100,800);w.webContents.setZoomFactor(1.25)})
 await page.waitForTimeout(200)
 assert.equal(await page.locator('.monitor-metrics').isVisible(),true)
 const image=await app.evaluate(({BrowserWindow})=>BrowserWindow.getAllWindows()[0].webContents.capturePage().then(i=>i.toPNG().toString('base64')))
 const {writeFile}=await import('node:fs/promises');await writeFile(resolve('artifacts/monitor-compact.png'),Buffer.from(image,'base64'))
 assert.equal(await page.locator('.monitor-content').evaluate(e=>e.scrollWidth<=e.clientWidth+2),true)
 await app.evaluate(()=>{global.monitorFixture.failQuery=false})
 await app.evaluate(()=>{global.monitorFixture.stopped=true})
 await page.getByRole('button',{name:'刷新监控',exact:true}).click()
 await page.getByRole('button',{name:'启动并验证',exact:true}).waitFor()
 await page.getByText('服务状态与启动日志',{exact:true}).click()
 await page.getByText('fixture service stopped',{exact:true}).waitFor()
 await page.screenshot({path:resolve('artifacts/monitor-service-stopped.png')})
 await page.getByRole('button',{name:'启动并验证',exact:true}).click()
 await page.waitForFunction(()=>!document.body.textContent.includes('fixture service stopped'))
 await page.getByRole('button',{name:'监控设置',exact:true}).click()
 await page.getByRole('button',{name:'卸载采集器',exact:true}).click()
 await page.getByRole('group',{name:'确认卸载采集器'}).waitFor()
 await page.getByRole('button',{name:'取消卸载',exact:true}).click()
 assert.equal(await app.evaluate(()=>global.monitorFixture.calls.some(c=>c.action==='uninstall')),false)
 await page.getByRole('button',{name:'卸载采集器',exact:true}).click()
 await page.getByRole('button',{name:'确认卸载，保留历史',exact:true}).click()
 await page.getByRole('heading',{name:'启用长期网络监控'}).waitFor()
 assert.deepEqual(errors,[])
 console.log('PASS monitoring onboarding, failed install retry, history gap, bound Copilot context, cached error view, compact 125% layout')
}finally{await app.close()}
