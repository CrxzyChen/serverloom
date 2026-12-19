const test = require('node:test')
const assert = require('node:assert/strict')
const { mkdtemp, writeFile, readFile, realpath } = require('node:fs/promises')
const { tmpdir } = require('node:os')
const { join } = require('node:path')
const { execFile } = require('node:child_process')
const { promisify } = require('node:util')
const { generateKeyPairSync, createHash } = require('node:crypto')
const { protectFile, prepareManagedKey, setManagedKeyDirectory } = require('../electron/key-permissions.cjs')
const exec=promisify(execFile)
test('managed Windows keys lose unrelated explicit access and become acceptable to OpenSSH', {skip:process.platform!=='win32'}, async()=>{
 // Hosted Windows runners may expose TEMP through an 8.3 alias; use a canonical managed root.
 const dir=await realpath(await mkdtemp(join(tmpdir(),'serverloom-acl-'))),file=join(dir,'synthetic key'),outside=join(tmpdir(),'external-'+Date.now()+'.fixture')
 const bytes=generateKeyPairSync('rsa',{modulusLength:2048}).privateKey.export({type:'pkcs1',format:'pem'})
 await writeFile(file,bytes);await writeFile(outside,'synthetic external fixture')
 const system=join(process.env.SystemRoot,'System32')
 await protectFile(dir)
 await exec(join(system,'icacls.exe'),[file,'/grant','*S-1-1-0:(R)'],{windowsHide:true})
 const binary=join(system,'OpenSSH/ssh-keygen.exe')
 await assert.rejects(exec(binary,['-y','-f',file],{windowsHide:true}),e=>/UNPROTECTED PRIVATE KEY|bad permissions/i.test(e.stderr))
 setManagedKeyDirectory(dir)
 const prior=(await exec(join(system,'icacls.exe'),[outside],{windowsHide:true})).stdout
 await prepareManagedKey(outside)
 assert.equal((await exec(join(system,'icacls.exe'),[outside],{windowsHide:true})).stdout,prior)
 await Promise.all([prepareManagedKey(file),prepareManagedKey(file)])
 assert.match((await exec(binary,['-y','-f',file],{windowsHide:true})).stdout,/^ssh-rsa /)
 const after=await readFile(file)
 assert.equal(createHash('sha256').update(after).digest('hex'),createHash('sha256').update(bytes).digest('hex'))
})

test('a Windows owner can protect a managed file with Modify access and no WRITE_OWNER', {skip:process.platform!=='win32'}, async()=>{
 const dir=await realpath(await mkdtemp(join(tmpdir(),'serverloom-owner-')))
 const file=join(dir,'synthetic owned file')
 await writeFile(file,'synthetic fixture')
 await protectFile(file)
 const shell=join(process.env.SystemRoot,'System32/WindowsPowerShell/v1.0/powershell.exe')
 const run=script=>exec(shell,['-NoProfile','-NonInteractive','-EncodedCommand',
   Buffer.from(`$ErrorActionPreference='Stop'
$item=Get-Item -LiteralPath $env:SERVERLOOM_TEST_ITEM
$sid=[Security.Principal.WindowsIdentity]::GetCurrent().User
${script}
$acl=$item.GetAccessControl()
if(-not $acl.GetOwner([Security.Principal.SecurityIdentifier]).Equals($sid)){throw 'Unexpected owner'}
$rules=$acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier])
if(-not $acl.AreAccessRulesProtected -or $rules.Count -ne 1 -or -not $rules[0].IdentityReference.Equals($sid)){throw 'Unexpected ACL'}
[int]$rules[0].FileSystemRights`,'utf16le').toString('base64')
 ],{windowsHide:true,env:{...process.env,SERVERLOOM_TEST_ITEM:file}})
 const before=await run(`$acl=New-Object Security.AccessControl.FileSecurity
$acl.SetAccessRuleProtection($true,$false)
$acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($sid,'Modify','Allow')))
$item.SetAccessControl($acl)`)
 const writeOwner=0x80000
 assert.equal(Number(before.stdout.trim()) & writeOwner,0)
 await protectFile(file)
 const after=await run('')
 assert.equal(Number(after.stdout.trim()) & writeOwner,writeOwner)
 assert.equal(await readFile(file,'utf8'),'synthetic fixture')
})
