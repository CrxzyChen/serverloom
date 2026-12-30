import { execFileSync } from 'node:child_process'
import { readFile } from 'node:fs/promises'
import { basename, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import assert from 'node:assert/strict'

// Inspect production inputs only. The test APK has its own loopback model fixture.
const root = fileURLToPath(new URL('../', import.meta.url))
const sources = execFileSync('git', [
  'ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', 'android/', 'scripts/android-core.py'
], { cwd: root, encoding: 'utf8' }).split('\0').filter(Boolean)
const files = new Set(sources)
const read = name => readFile(join(root, name), 'utf8')
for (const path of ['scripts/android-core.py', 'android/codex-runtime.json'])
  assert(!files.has(path), `Retired runtime input found in ${path}`)

const sdk = JSON.parse(await read('android/cmr.lock.json'))
assert.equal(sdk.artifact, 'runtime-release.aar')
assert.match(sdk.version, /^\d+\.\d+\.\d+[-.a-z0-9]*$/)
const digest = /^[0-9a-f]{64}$/
assert.match(sdk.sha256, digest)
if (sdk.development === true) {
  assert.match(sdk.baseCommit, /^[0-9a-f]{40}$/)
  assert.match(sdk.publicApiSha256, digest)
  assert(!sdk.commit && !process.argv.includes('--release'), 'Use the published CMR SDK for releases')
} else {
  assert(!('development' in sdk))
  assert.match(sdk.commit, /^[0-9a-f]{40}$/)
}
assert.match(sdk.coreVersion, /^\d+\.\d+\.\d+$/)
assert.deepEqual(Object.keys(sdk.abis).sort(), ['arm64-v8a', 'x86_64'])
for (const contents of Object.values(sdk.abis)) {
  assert.deepEqual(Object.keys(contents).sort(), ['libcmc.so', 'libcmr.so', 'libcms.so'])
  for (const hash of Object.values(contents)) assert.match(hash, digest)
}

const rootApp = 'android/app/src/main/java/dev/serverloom/android/'
const owner = rootApp + 'AssistantRuntime.kt'
const tools = rootApp + 'OperationsWorkspace.kt'
const adapters = new Set([owner, tools, rootApp + 'Assistant.kt', rootApp + 'AssistantTools.kt'])
const disallowed = [
  /(?:\bProcessBuilder\s*\(|getRuntime\s*\(\s*\)\s*\.exec\s*\(|\bapp-server\b)/,
  /(?:account\/(?:login|logout|read)|thread\/(?:start|resume)|turn\/start|item\/tool\/call|model\/list)/,
  /(?:api\.openai\.com|chatgpt\.com\/backend-api|auth\.openai\.com|\/v1\/(?:responses|chat)|\/chat\/completions)/,
  /(?:\bCodexRuntime\b|\bSavedLogin\b|\bCodexProtocol\b|assistant-login\.vault|codex-session|CODEX_HOME)/,
]
let opens = 0
for (const path of files) {
  if (!/^android\/(?:app\/src\/(?:main|release)\/|(?:app\/)?(?:build|settings)\.gradle)/.test(path)) continue
  assert(!/\/jniLibs\/|\/assets\/codex\/|\.(?:aar|so|deb)$|\/models\.json$/.test(path),
    `Unexpected engine asset in ${path}`)
  if (!/\.(?:kt|java|xml|gradle|kts|js|html|json)$/.test(path)) continue
  const text = await read(path)
  for (const pattern of disallowed) assert.doesNotMatch(text, pattern, `Direct engine path in ${path}`)
  if (text.includes('dev.cmr.sdk')) assert(adapters.has(path), `CMR outside the adapter in ${path}`)
  const checked = path === owner ? text.replace('cmr.account().capabilities(id).inference', 'directoryOptions') : text
  assert.doesNotMatch(checked, /\bCmr\.open\s*\(|\.account\s*\(\s*\)/, path)
  if (path !== owner) assert.doesNotMatch(text, /\bConnection\.responses\s*\(|\bdev\.cmr\.sdk\.(?:Cmr|Account|ModelConnections)\b/, path)
  if (path !== tools) assert.doesNotMatch(text, /\b(?:runApproved|readApprovedFile)\s*\(/, path)
  opens += text.match(/\bModelConnections\s*\(/g)?.length ?? 0
}
assert.equal(opens, 1, `Expected a single CMR owner in ${basename(owner)}`)
const adapter = await read(owner)
for (const method of ['createGoal', 'createFollowUp', 'start', 'watch', 'recover', 'inspectReceipts', 'choose',
    'readQuota', 'runData', 'disconnect', 'capabilities', 'prepareGrant', 'startApproved', 'revokeGrant',
    'createObjective', 'createObjectiveFrom', 'createCompactedFollowUp', 'turns', 'updateTurnInference',
    'respond', 'steer', 'inspect', 'prepareDeletion', 'delete']) {
  assert(adapter.includes('.' + method + '('), 'CMR integration missing ' + method)
}
assert.doesNotMatch(adapter, /\.(?:submit|follow|observe)\s*\(/)
assert.match(adapter, /\.createFollowUp\(\s*previous,\s*space,\s*text,\s*branch,\s*model\s*\)/)
assert.doesNotMatch(adapter, /\.onIdle\s*\(/, 'Deletion is an explicit local decision')
assert.equal(adapter.match(/\.delete\s*\(/g)?.length, 1)
assert.match(adapter, /cmr\.runData\(\)\.delete\(review\.plan, approved\)/)
assert.doesNotMatch((await read(tools)), /override fun satisfied\b|\.takeLast\(/)
assert.match((await read(tools)), /override fun assess\(/)
const gradle = await read('android/app/build.gradle')
assert.match(gradle, /implementation files\(cmrRuntime\)/)
assert.match(gradle, /dependsOn verifyCmr/)
if (sdk.development) assert.match(gradle, /preReleaseBuild/)
assert.match(await read(tools), /Workspace\.Policy\.FOREGROUND/)
assert.match(await read('android/app/src/main/AndroidManifest.xml'), /android:usesCleartextTraffic="false"/)
console.log(`Android CMR ${sdk.version}${sdk.development ? ' development ' + sdk.sha256.slice(0, 12) : ''} boundary check passed. One mobile runtime owner.`)
