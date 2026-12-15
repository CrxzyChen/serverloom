import { execFileSync } from 'node:child_process'
import { access } from 'node:fs/promises'

// The caller has already built the UI and provisioned the bundled runtime.
// Never glob smoke-*.mjs: other scripts intentionally use live services.
await access('dist/index.html')
await access('resources/runtime/codex.exe')
const env = { ...process.env }
for (const name of [
  'SERVERS_TEST_RUNTIME_HOME', 'OPENAI_API_KEY', 'OPENAI_BASE_URL', 'ELECTRON_RUN_AS_NODE',
  'CODEX_API_KEY', 'CODEX_ACCESS_TOKEN', 'CODEX_CHATGPT_AUTH_TOKENS'
]) delete env[name]
const fixtures = [
  'electron', 'updates', 'recovery', 'file-drafts', 'file-review', 'host-trust', 'connection-targets', 'file-workflow', 'file-actions', 'file-center', 'file-editor',
  'inspection', 'inspection-watch', 'resource-alerts', 'monitor',
  'copilot', 'scheduler-approvals', 'markdown'
]
for (const name of fixtures) {
  console.log('\nChecking ' + name)
  execFileSync(process.execPath, ['scripts/smoke-' + name + '.mjs'], {
    env, windowsHide: true, stdio: 'inherit'
  })
}
console.log('\nPassed ' + fixtures.length + ' isolated desktop workflows.')
