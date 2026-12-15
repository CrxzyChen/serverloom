const test=require('node:test')
const assert=require('node:assert/strict')
const {SupportReport,supportReport}=require('../electron/support-report.cjs')
const {mkdtemp,readFile}=require('node:fs/promises')
const {join}=require('node:path')
const secret='private-name-EXAMPLE'
const data={
  servers:[{name:secret,host:secret,privateKeyPath:secret,lastConnection:{status:'failed',reason:secret,checkedAt:secret}}],
  runs:[{id:secret,status:'interrupted',endedAt:'2026-12-01T12:30:00.000Z',error:secret,text:secret,result:secret}],
  inspectionWatch:{events:[{kind:'alert',rule:'disk',source:secret,at:61},{kind:'alert',rule:secret}]},
  history:[{detail:secret}],scheduler:{notes:secret}
}
const info={runtimeVersion:'codex-cli 0.177.4',app:'0.11.0-alpha.12',updater:secret,runtime:secret,collector:secret,os:secret}
test('support exports only version fields, component states and typed error summaries',()=>{
 const summary=supportReport(info,data)
 assert.doesNotMatch(JSON.stringify(summary),/private-name|keyPath|serverId|history|result|description|host|source/)
 assert.equal(summary.versions.runtime,info.runtimeVersion)
 assert.equal(summary.components.updater,'unknown')
 assert.deepEqual(summary.errors.map(e=>e.category),['inspection.disk','ssh.unknown','task.interrupted'])
 assert.equal(summary.errors[1].lastAt,null)
 assert.equal(supportReport(info,null).components.ledger,'unavailable')
})
test('only the exact preview can be saved once, cancellation and a pre-existing destination leave it intact',async()=>{
 const root=await mkdtemp(join(require('node:os').tmpdir(),'support-'))
 const filePath=join(root,'report.json')
 let now=1000,canceled=true
 const report=new SupportReport(async()=>({info,data}),async()=>({filePath,canceled}),()=>now)
 const stale=await report.preview()
 now+=300001
 await assert.rejects(report.export(stale.token),/过期/)
 const preview=await report.preview(),body=preview.body
 preview.body=secret
 assert.ok(!await report.export(preview.token))
 canceled=false
 assert.ok(await report.export(preview.token))
 await assert.rejects(report.export(preview.token),/过期/)
 await assert.rejects(report.export((await report.preview()).token),/同名/)
 assert.equal(await readFile(filePath,'utf8'),body)
})
