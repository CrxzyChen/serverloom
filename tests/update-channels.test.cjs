const {Updates} = require('../electron/updates.cjs')
const {GitHubProvider} = require('electron-updater/out/providers/GitHubProvider')
const {EventEmitter} = require('node:events')
const assert=require('node:assert/strict')
const {test}=require('node:test')
const version='0.11.0-alpha.12'
const semver=require('semver')
const owner='CrxzyChen',repo='serverloom',root='https://github.com/'+owner+'/'+repo+'/releases'
const beta='0.11.0-beta.1',stable='0.11.0',later='0.12.0-alpha.1'
const release=(v)=>({tag_name:'v'+v,prerelease:!!semver.prerelease(v),draft:false,body:'fixture'})
async function check(current,channel,versions,expected,installed){
 const updater=Object.assign(new EventEmitter(),{currentVersion:semver.parse(current)})
 const history=[]
 const executor={request:async options=>{
   history.push(options.path)
   if(options.path.endsWith('.atom'))return '<feed>'+versions.map(v=>'<entry><link href="'+root+'/tag/v'+v+'"/><title>'+v+'</title><content>fixture</content></entry>').join('')+'</feed>'
   if(options.path.endsWith('/latest')){
    const published=versions.find(v=>!semver.prerelease(v))
    return JSON.stringify(published?release(published):{})
   }
   const download=options.path.match(/\/download\/v([^/]+)\/([a-z]+)\.yml$/)
   if(!download)throw new Error('unexpected fake request')
   const [,v,name]=download
   if(name!=='latest'&&name!==semver.prerelease(v)?.[0])throw new Error('no alias in test feed')
   return 'version: '+v+'\nfiles:\n  - url: fixture.exe\n    sha512: fixture\n'
 }}
 const provider=new GitHubProvider({owner,repo,provider:'github'},updater,{executor,platform:'win32'})
 updater.checkForUpdates=async()=>({updateInfo:await provider.getLatestVersion()})
 const u=new Updates({version:current,installed,updater,store:{read:async()=>({updates:{channel}})},fetch:async()=>({ok:true,json:async()=>versions.map(release)}),emit:()=>{}})
 await u.init()
 const res=await u.check();u.dispose()
 const found=res.available?.version||res.phase
 if(installed){
  assert.equal(updater.allowDowngrade,false)
  assert.equal(updater.allowPrerelease,channel!=='stable')
  if(channel==='beta') assert.ok(!history.some(p=>p.endsWith('alpha.yml')))
 }
 assert.equal(found,expected)
}

for(const installed of [true,false]) {
 for(const [current,channel,versions,expected] of [
   [version,'alpha',[beta,version],beta],
   [version,'beta',[later,beta,version],beta],
   [version,'beta',[later,version],'current'],
   [beta,'beta',[later,beta,version],'current'],
   [beta,'beta',[later,stable,beta],stable],
   [stable,'beta',[later,beta,version],'current'],
   [beta,'alpha',[stable,beta,version],stable],
   [beta,'alpha',[later,beta,version],later],
   [version,'stable',[beta,version],'current'],
   [beta,'stable',[beta,version],'current'],
   [stable,'stable',[later,stable,beta,version],'current'],
   [version,'stable',[later,stable,beta,version],stable]
 ]){
   test((installed?'installed':'portable')+' '+current+' on '+channel+' sees '+expected+' for '+versions.join(','),
     ()=>check(current,channel,versions,expected,installed))
 }
}
