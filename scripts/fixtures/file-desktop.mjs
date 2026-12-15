import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import assert from 'node:assert/strict'

export async function fileDesktop(name, run) {
  await mkdir('artifacts',{recursive:true})
  const data=await mkdtemp(resolve('artifacts/'+name+'-'))
  const source=join(data,'inbox'), target=join(data,'received')
  await mkdir(join(source,'空目录'),{recursive:true})
  await mkdir(target)
  await writeFile(join(source,'settings.ini'),'colour=blue\n')
  const app=await electron.launch({args:['.'],env:{...process.env,SERVERS_TEST_DATA:data,SERVERS_DEV:'0'}})
  try {
    const page=await app.firstWindow(), errors=[]
    page.setDefaultTimeout(12000)
    page.on('pageerror',err=>errors.push(err.message))
    await app.evaluate(({BrowserWindow,app,dialog,clipboard,Notification},{source,target,data})=>{
      const require=process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
      if(app.isPackaged || require('node:path').resolve(app.getPath('userData'))!==data)throw Error('Only isolated development profiles are allowed')
      Notification.isSupported=()=>false
      const { Workbench }=require('./electron/workbench.cjs')
      const { SftpFixture }=require('./tests/fixtures/sftp.cjs')
      const { forRenderer,checkConnectionVersion }=require('./electron/store.cjs')
      const win=BrowserWindow.getAllWindows()[0]
      win.setSize(1510,900)
      const fs=new SftpFixture()
      for (const p of ['/','/srv','/srv/archive','/srv/logs'])fs.put(p,'',0o700,true)
      fs.put('/srv/app.conf','port=8080\n# ServerLoom\nactive=true\n',0o640)
      fs.put('/srv/b.conf','key=2\n')
      fs.put('/srv/c.conf','key=3\n')
      fs.put('/srv/logs/app.log','info · ready\nwarn · slow\n')
      const fixture=global.fileScenario={fs,source,target,connections:[],copies:[]}
      clipboard.writeText=text=>fixture.copies.push(text)
      dialog.showMessageBoxSync=()=>1
      dialog.showOpenDialog=async(_,opts)=>({canceled:false,filePaths:opts.properties.includes('openFile') ?
        [require('node:path').join(source,'settings.ini')] : [opts.title.includes('上传')?source:target]})
      dialog.showSaveDialog=async(_,opts)=>({canceled:false,filePath:require('node:path').join(target,opts.defaultPath)})
      Workbench.prototype.open=async function(serverId,kind,cols,rows,quiet,version) {
        if (kind!=='files') throw new Error('Only the simulated file transport is available')
        const stored=(await this.store.read()).servers.find(s=>s.id===serverId)
        checkConnectionVersion(stored,version)
        const server=forRenderer(stored)
        const id='file-'+(fixture.connections.length+1), sftp=new SftpFixture()
        sftp.files=fs.files
        fixture.connections.push(id)
        fixture.active=sftp
        fixture.disconnect=()=>{ this.close(id);this.emit({method:'workbench/event',params:{id,type:'closed'}}) }
        this.sessions.set(id,{id,kind,server,version,sftp,client:{end(){},destroy(){}}})
        return {id,server,home:'/srv'}
      }
    },{source,target,data})
    await page.evaluate(()=>window.servers.saveServer({name:'开发环境',host:'dev.example.invalid',port:22,user:'deploy',authType:'sshAgent'}))
    await page.reload()
    const pane=page.locator('.files-pane:visible')
    const button=label=>page.getByRole('button',{name:label,exact:true})
    const file=label=>pane.getByRole('button',{name:label,exact:true})
    const dialog=page.locator('dialog[open]')
    const row=name=>pane.locator('tbody tr').filter({has:file(name)})
    const context=async(name,item)=>{
      await file(name).click({button:'right'})
      await page.getByRole('menuitem',{name:item,exact:true}).click()
    }
    const remote=p=>app.evaluate((_,p)=>global.fileScenario.fs.files.get(p)?.data.toString(),p)
    const snap=async name=>{
      // capturePage reads the last composited frame, not the current DOM tree.
      await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve())))))
      await app.evaluate(async({BrowserWindow},dest)=>{
        const image=await BrowserWindow.getAllWindows()[0].webContents.capturePage()
        const preview=image.getSize().width>1520?image.resize({width:1520}):image
        process.getBuiltinModule('fs').writeFileSync(dest,preview.toPNG())
      },join(data,name+'.png'))
    }
    const layout=async(...selectors)=>{
      const result=await page.evaluate(selectors=>{
        const theme=getComputedStyle(document.documentElement)
        const errors=[]
        const colors={canvas:'#090b10',surface:'#0d1118',raised:'#111721',overlay:'#151c27',
          text:'#c9d1d9',muted:'#728091',accent:'#49cddd',warning:'#e7b85d',success:'#64d98b',danger:'#f0737e'}
        for (const [key,value] of Object.entries(colors)) {
          if (theme.getPropertyValue('--'+key).trim().toLowerCase()!==value) errors.push('Theme drift: '+key)
        }
        if (!theme.colorScheme.includes('dark')) errors.push('Missing dark color scheme')
        for (const selector of selectors) {
          const el=[...document.querySelectorAll(selector)].find(node=>node.getClientRects().length)
          if (!el) {errors.push('Not visible: '+selector);continue}
          const rect=el.getBoundingClientRect()
          if (el.scrollWidth>el.clientWidth+1 || rect.x< -1 || rect.right>innerWidth+1 ||
            rect.top< -1 || rect.bottom>innerHeight+1 || rect.height<26) {
            errors.push([selector,rect.toJSON(),el.scrollWidth,el.clientWidth,innerWidth,innerHeight])
          }
        }
        return errors
      },selectors)
      assert.deepEqual(result,[])
    }
    await page.locator('.server-row').filter({hasText:'开发环境'}).click()
    await page.locator('.workspace-actions').getByRole('button',{name:/文件管理器/}).click()
    await file('app.conf').waitFor()
    await run({app,page,source,target,data,pane,button,file,dialog,row,context,remote,snap,layout})
    assert.deepEqual(errors,[])
    console.log('PASS '+name+' · '+data)
  } catch(e) {
    const page=app.windows()[0]
    if(page){
      page.on('dialog',d=>d.accept().catch(()=>{}))
      await page.screenshot({path:join(data,'failure.png')}).catch(()=>{})
      console.error((await page.locator('.files-pane:visible').innerText({timeout:1000}).catch(()=>'' )).slice(0,800))
    }
    console.error(data)
    throw e
  } finally {
    await app.evaluate(({dialog})=>{dialog.showMessageBoxSync=()=>1;global.fileScenario?.release?.()}).catch(()=>{})
    await app.close()
  }
}
