import {_electron as electron} from 'playwright'
import {mkdir,mkdtemp} from 'node:fs/promises'
import {resolve} from 'node:path'
import assert from 'node:assert/strict'
await mkdir('artifacts', {recursive:true})
const data=await mkdtemp(resolve('artifacts/monitor-ui-'))
const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
try{
 const page=await app.firstWindow(),errors=[];page.setDefaultTimeout(15000);page.on('pageerror',e=>errors.push(e.message))
 await app.evaluate(({app,BrowserWindow})=>{
  BrowserWindow.getAllWindows()[0].setSize(1500,950)
  const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
  const {Collector}=require(require('node:path').join(app.getAppPath(),'electron/collector.cjs'))
  global.monitorFixture={installed:false,failInstall:false,failQuery:false,stopped:false,calls:[],prompts:[]}
  require('./scripts/fixtures/diagnostic-runtime.cjs')(global.monitorFixture)
  Collector.prototype.snapshot=async function(id,q,version){
   if(!version || version!==global.monitorFixture.version)throw new Error("wrong server binding")
   global.monitorFixture.calls.push({id,...q});if(global.monitorFixture.failQuery)throw new Error('测试连接已断开')
   if(!global.monitorFixture.installed)return {installed:false}
   if(global.monitorFixture.stopped)return {installed:true,unavailable:true,error:'采集服务已停止',status:{version:'0.1.0-alpha.1',modules:{}},diagnostic:{reason:'service_stopped',properties:{ActiveState:'inactive'},logs:'fixture service stopped',rawError:'socket missing'}}
   const status={version:'0.1.0-alpha.1',protocol:1,schema:2,lastSample:Math.floor(Date.now()/1000),storageBytes:409600,config:{intervalSeconds:5,budgetMiB:1024,modules:['network','system']},modules:{network:{available:true},system:{available:true}}}
   const entity = q.entity || 'eth0', slow = entity === 'eth1'
   if (slow) status.config.intervalSeconds = 60
   const points = Array.from({length:slow ? 60 : 80}, (_,i) => {
    const gap = i === 30 || (slow && i === 32) || global.monitorFixture.empty
    return {time:q.from+i*(slow ? 60 : 45),value:gap?null:1024*(50+Math.sin(i/4)*25),total:gap?0:2048,invalid:gap?1:0,coverageSeconds:gap?0:45,samples:9,peak:100000}
   })
   const series={from:q.from,to:q.to,stepSeconds:slow?15:45,resolutionSeconds:5,points,entity}
   const catalog=['eth0','eth1'].map(entity=>({name:'network.rx_bytes',entity}))
   return {installed:true,status,catalog,entity,rx:series,tx:{...series,points:points.map(p=>({...p,value:p.value===null?null:p.value/3}))}}
  }
  Collector.prototype.systemHistory=async function(id,q,version){
   if(version!==global.monitorFixture.version)throw new Error('wrong system target')
   const system = {}
   for (const [field,value] of Object.entries({load1:5,load5:3,load15:2,MemAvailable:80,MemTotal:1024})) {
    system[field]={from:q.from,to:q.to,stepSeconds:60,metric:'system.'+field,entity:'host',
      points:Array.from({length:12},(_,i)=>({time:q.from+i*60,value:i===6?null:value,samples:10,invalid:i===6?1:0,coverageSeconds:0}))}
   }
   return system
  }
  Collector.prototype.install=async function(id,config,version){if(version!==global.monitorFixture.version)throw new Error('wrong install target');if(global.monitorFixture.failInstall)throw new Error('测试部署失败：需要管理员权限');global.monitorFixture.installed=true;return {installed:true}}
  Collector.prototype.manage=async function(id,action,version){if(version!==global.monitorFixture.version)throw new Error('wrong maintenance target');global.monitorFixture.calls.push({id,action});if(action==='start')global.monitorFixture.stopped=false;if(action==='uninstall')global.monitorFixture.installed=false;return {completed:true}}
 })
 const server=await page.evaluate(()=>window.servers.saveServer({name:'Monitoring fixture',host:'192.0.2.10',user:'test',port:22,authType:'sshAgent'}))
 await app.evaluate((_,version)=>{global.monitorFixture.version=version},server.connectionVersion)
 await page.reload()
 await page.locator('.server-row').filter({hasText:'Monitoring fixture'}).click()
 await page.locator('.workspace-actions').getByRole('button',{name:/网络监控/}).click()
 await page.getByRole('heading',{name:'启用长期网络监控'}).waitFor()
 await page.screenshot({path:resolve(data,'monitor-onboarding.png')})
 await page.getByRole('button',{name:'安装并启用',exact:true}).click()
 await app.evaluate(()=>{global.monitorFixture.failInstall=true})
 await page.getByRole('button',{name:'确认并安装',exact:true}).click()
 await page.getByRole('alert').filter({hasText:'测试部署失败'}).waitFor()
 assert.equal(await page.getByRole('button',{name:'确认并安装',exact:true}).isVisible(),true)
 await app.evaluate(()=>{global.monitorFixture.failInstall=false})
 await page.getByRole('button',{name:'确认并安装',exact:true}).click()
 await page.locator('.monitor-metrics').waitFor()
 assert.equal(await page.locator('.monitor-chart .chart-rx').count(),2)
 await page.screenshot({path:resolve(data,'monitor-history.png')})
 const plot = page.locator('.traffic-plot')
 await plot.locator('svg').press('ArrowRight')
 await plot.locator('output').waitFor()
 assert.match(await plot.locator('output').innerText(), /接收[\s\S]*发送/)
 await plot.locator('svg').press('Escape')
 await plot.locator('output').waitFor({state:'hidden'})
 await page.getByRole('button',{name:'切换至浅色',exact:true}).click()
 await page.screenshot({path:resolve(data,'monitor-light.png')})
 await page.getByRole('button',{name:'切换至深色',exact:true}).click()
 const input=page.getByRole('textbox',{name:'发送给 Codex 的任务',exact:true})
 await input.fill('我尚未发送的草稿')
 const analysis=page.getByRole('button',{name:'预览 AI 只读诊断'})
 await analysis.click()
 const review=page.getByRole('dialog',{name:'只读诊断预览'})
 await review.waitFor()
 assert.match(await review.innerText(), /Monitoring fixture/)
 const prompt=review.getByLabel('待发送的诊断摘要')
 assert.match(await prompt.innerText(),/可用内存低于 10%/)
 assert.doesNotMatch(await prompt.innerText(),/192\.0\.2\.|Monitoring fixture/)
 await review.getByRole('button',{name:'取消',exact:true}).click()
 assert.equal(await input.inputValue(),'我尚未发送的草稿')
 assert.equal(await page.locator('.comparison .plot').count(),2)
 await page.screenshot({path:resolve(data,'monitor-comparison.png')})
 const nic=page.locator('.monitor-filters select').first()
 await app.evaluate(()=>{global.monitorFixture.failQuery=true})
 await nic.selectOption('eth1')
 await page.getByRole('alert').filter({hasText:'测试连接已断开'}).waitFor()
 await page.locator('.monitor-cached').filter({hasText:'eth0'}).waitFor()
 assert.equal(await nic.inputValue(),'eth1')
 assert.equal(await analysis.isDisabled(),true)
 await app.evaluate(()=>{global.monitorFixture.failQuery=false})
 await page.getByRole('button',{name:'重试查询',exact:true}).click()
 await page.locator('.monitor-chart strong').filter({hasText:'eth1'}).waitFor()
 assert.equal(await page.locator('.monitor-chart polyline.chart-rx').count(),2)
 assert.equal(await page.locator('.monitor-chart circle.chart-rx').count(),1)
 assert.equal(await page.locator('.monitor-cached').count(),0)
 await analysis.click()
 await review.waitFor()
 const query=await app.evaluate(()=>global.monitorFixture.calls.at(-1))
 const summary=await prompt.innerText()
 assert.ok((await review.innerText()).includes('网卡 eth1') && summary.includes(new Date(query.from*1000).toISOString().slice(0,19)) && summary.includes(new Date(query.to*1000).toISOString().slice(0,19)))
 assert.deepEqual(await app.evaluate(()=>global.monitorFixture.prompts),[])
 await review.getByRole('button',{name:'确认发送只读诊断'}).click()
 const resultDialog=page.getByRole('dialog',{name:'AI 只读诊断'})
 await resultDialog.getByText('模拟诊断完成，请核对系统模块。').waitFor()
 await resultDialog.getByRole('button',{name:'关闭',exact:true}).click()
 await page.getByRole('button',{name:'查看 AI 诊断记录'}).click()
 await resultDialog.getByText('模拟诊断完成，请核对系统模块。').waitFor()
 assert.deepEqual(await app.evaluate(()=>global.monitorFixture.prompts),[summary])
 await resultDialog.getByRole('button',{name:'关闭',exact:true}).click()
 assert.equal(await input.inputValue(),'我尚未发送的草稿')
 await app.evaluate(()=>{global.monitorFixture.empty=true})
 await page.getByRole('button',{name:'刷新监控',exact:true}).click()
 await page.locator('.monitor-content').getByText(/暂无有效历史数据/).waitFor()
 assert.deepEqual(await page.locator('.monitor-metrics strong').allTextContents(),['—','—','—','—'])
 await app.evaluate(()=>{global.monitorFixture.empty=false;global.monitorFixture.failQuery=true})
 await page.locator('.monitor-filters select').last().selectOption('24')
 await page.getByRole('alert').filter({hasText:'测试连接已断开'}).waitFor()
 assert.equal(await analysis.isDisabled(),true)
 assert.equal(await page.locator('.monitor-metrics').isVisible(),true)
 await page.getByRole('button',{name:'切换 Copilot 面板',exact:true}).click()
 await page.getByRole('button',{name:'切换侧边栏',exact:true}).click()
 await app.evaluate(({BrowserWindow})=>{const w=BrowserWindow.getAllWindows()[0];w.setSize(1100,800);w.webContents.setZoomFactor(1.25)})
 await page.waitForTimeout(200)
 assert.equal(await page.locator('.monitor-metrics').isVisible(),true)
 const image=await app.evaluate(({BrowserWindow})=>BrowserWindow.getAllWindows()[0].webContents.capturePage().then(i=>i.toPNG().toString('base64')))
 const {writeFile}=await import('node:fs/promises');await writeFile(resolve(data,'monitor-compact.png'),Buffer.from(image,'base64'))
 assert.equal(await page.locator('.monitor-content').evaluate(e=>e.scrollWidth<=e.clientWidth+2),true)
 await app.evaluate(()=>{global.monitorFixture.failQuery=false})
 await app.evaluate(()=>{global.monitorFixture.stopped=true})
 await page.getByRole('button',{name:'刷新监控',exact:true}).click()
 await page.getByRole('button',{name:'启动并验证',exact:true}).waitFor()
 await page.getByText('服务状态与启动日志',{exact:true}).click()
 await page.getByText('fixture service stopped',{exact:true}).waitFor()
 await page.screenshot({path:resolve(data,'monitor-service-stopped.png')})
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
 console.log('PASS monitoring onboarding, failed install retry, line gaps and isolated dots, saved NIC and range, failed refresh, unknown totals, compact 125% layout')
}finally{await app.close()}
