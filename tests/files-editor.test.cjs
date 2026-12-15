const {test}=require('node:test')
const assert=require('node:assert/strict')
const helpers=import('../src/lib/file-editor.mjs')

test('highlighting is lossless, safe for text rendering and bounded for long lines',async()=>{
  const {syntaxLine}=await helpers
  for (const line of ['# text', 'port=8080','\t"api-key": "value"','true','<img src=x>','if f; then echo foo; fi','中文, 😀😁','/abc/foo:123',' "a=b" // ok','x = 1 '.repeat(2000)]) {
    assert.equal(syntaxLine(line).map(t=>t.text).join(''),line)
    assert.ok(syntaxLine(line).length<=240)
  }
  assert.deepEqual(syntaxLine('port=8080').map(t=>t.type),['key',undefined,'number'])
  assert.equal(syntaxLine('# hi')[0].type,'comment')
})
test('literal replace handles dollar sequences, Unicode and prevents large expansions before allocation',async()=>{
  const {replaceMatches}=await helpers
  assert.deepEqual(replaceMatches('1.1.','.',"$&$1"),{text:'1$&$11$&$1',count:2})
  assert.deepEqual(replaceMatches('abab','ab',''),{text:'',count:2})
  assert.deepEqual(replaceMatches('a','', 'z'),{text:'a',count:0})
  assert.throws(()=>replaceMatches('a'.repeat(262144),'a','xxx'.repeat(1000)),/超过/)
  assert.throws(()=>replaceMatches('a'.repeat(100000),'a','中'),/超过/)
})
test('Copilot drafts mask common secrets locally while keeping unrelated lines readable',async()=>{
  const {redactSecrets}=await helpers
  const sample=[
    'still visible', 'API_KEY=must-hide', 'apiKey: must-hide', 'Bearer must-hide', 'Authorization: Basic must-hide',
    'DB_PASSWORD=must-hide', 'secret: "must-hide"', 'passphrase=must-hide', 'access_token=must-hide',
    'http://user:must-hide@localhost:80/', 'postgresql://user:must-hide@127.0.0.1', 'Cookie: sid=must-hide',
    '-----BEGIN OPENSSH PRIVATE KEY-----','must-hide','-----END OPENSSH PRIVATE KEY-----',
    'github_pat_123456789012345678901234567890', '密码 = must-hide','{"token":"must-hide"}', '普通日志'
  ].join('\n')
  const result=redactSecrets(sample)
  assert.doesNotMatch(result,/must-hide|123456789012345678901234567890/)
  assert.match(result,/still visible/)
  assert.match(result,/普通日志/)
  assert.match(result,/\[已隐藏\]/)
  assert.doesNotMatch(redactSecrets('-----BEGIN RSA PRIVATE KEY-----\nmust-hide'),/must-hide/)
  assert.doesNotMatch(redactSecrets('must-hide\n-----END PRIVATE KEY-----'),/must-hide/)
})
