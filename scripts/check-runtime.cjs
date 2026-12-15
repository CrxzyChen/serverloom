const assert = require('node:assert/strict')
const { execFileSync } = require('node:child_process')
const { on, once } = require('node:events')
const { mkdir, mkdtemp, readFile, writeFile } = require('node:fs/promises')
const { createServer } = require('node:http')
const { join, resolve } = require('node:path')
const { Copilot, turnOptions } = require('../electron/copilot.cjs')
const { Runtime } = require('../electron/runtime.cjs')
const { scheduleTools } = require('../electron/schedule-tools.cjs')
const { serverTools, instructions } = require('../electron/server-tools.cjs')

// Exercise the real stdio protocol without an account, a live model or SSH.
function localResponses(requests) {
  return createServer((request, response) => {
    if (request.method !== 'POST' || request.url !== '/v1/responses') {
      response.writeHead(404).end()
      return
    }
    let body = ''
    request.setEncoding('utf8')
    request.on('data', chunk => { body += chunk })
    request.on('end', () => {
      const index = requests.push(body)
      const id = 'resp_' + index
      const item = index === 1
        ? { type: 'function_call', id: 'fc_1', call_id: 'call_1', name: 'servers_list', arguments: '{}' }
        : { type: 'message', id: 'msg_' + index, role: 'assistant', content: [{ type: 'output_text', text: 'fixture-reply-' + index }] }
      response.writeHead(200, { 'Content-Type': 'text/event-stream' })
      for (const event of [
        { type: 'response.created', response: { id, status: 'in_progress' } },
        { type: 'response.output_item.done', output_index: 0, item },
        { type: 'response.completed', response: { id, status: 'completed', output: [item] } }
      ]) response.write('data: ' + JSON.stringify(event) + '\n\n')
      response.end()
    })
  })
}

async function runTurn(runtime, threadId, settings) {
  const events = on(runtime, 'event', { signal: AbortSignal.timeout(30000) })
  try {
    const { turn } = await runtime.request('turn/start', {
      threadId, ...turnOptions(settings),
      input: [{ type: 'text', text: 'Check the fixture.', text_elements: [] }]
    })
    for await (const [event] of events) {
      if (event.method !== 'turn/completed' || event.params.threadId !== threadId || event.params.turn.id !== turn.id) continue
      assert.equal(event.params.turn.status, 'completed', event.params.turn.error?.message)
      return
    }
  } finally { await events.return() }
}

async function check() {
  const directory = resolve('resources/runtime')
  const { version } = JSON.parse(await readFile(join(directory, 'manifest.json'), 'utf8'))
  assert.equal(execFileSync(join(directory, 'codex.exe'), ['--version'], { encoding: 'utf8', windowsHide: true }).trim(), version)
  for (const key of ['OPENAI_API_KEY', 'CODEX_API_KEY', 'OPENAI_BASE_URL', 'CODEX_ACCESS_TOKEN', 'CODEX_CHATGPT_AUTH_TOKENS']) delete process.env[key]
  process.env.NO_PROXY = '127.0.0.1,localhost'
  await mkdir('artifacts', { recursive: true })
  const home = await mkdtemp(resolve('artifacts/runtime-check-'))
  const requests = [], server = localResponses(requests)
  let runtime = new Runtime(directory, home)
  try {
    server.listen(0, '127.0.0.1')
    await once(server, 'listening')
    await writeFile(join(home, 'config.toml'), [
      'model_provider = "fixture"', '[model_providers.fixture]', 'name = "Local fixture"',
      'base_url = "http://127.0.0.1:' + server.address().port + '/v1"', 'wire_api = "responses"',
      'request_max_retries = 0', 'stream_max_retries = 0'
    ].join('\n'))
    await runtime.start()
    assert.equal((await runtime.request('account/read', { refreshToken: false })).account, null)
    const copilot = new Copilot(runtime)
    const { models } = await copilot.catalog()
    const model = models.find(m => m.isDefault) || models[0]
    assert.ok(model, 'Runtime returned an empty model catalog')
    const settings = copilot.validated({ mode: 'default', model: model.model })
    const plan = copilot.validated({ ...settings, mode: 'plan' })
    const dynamicTools = [...serverTools, ...scheduleTools]
    const params = { cwd: join(home, 'workspace'), sandbox: 'read-only', approvalPolicy: 'untrusted', developerInstructions: instructions }
    const started = await runtime.request('thread/start', { ...params, dynamicTools })
    assert.equal(started.modelProvider, 'fixture')
    assert.equal(started.sandbox.type, 'readOnly')
    assert.equal(started.approvalPolicy, 'untrusted')
    const threadId = started.thread.id
    runtime.toolHandler = async ({ tool }) => {
      assert.equal(tool, 'servers_list')
      return { servers: [{ name: 'serverloom-fixture-only' }] }
    }
    await runTurn(runtime, threadId, settings)
    assert.ok(requests[1]?.includes('serverloom-fixture-only'), 'Dynamic tool result missing from follow-up')

    const exited = once(runtime.child, 'exit')
    runtime.stop()
    await exited
    runtime = new Runtime(directory, home)
    await runtime.start()
    const resumed = await runtime.request('thread/resume', { ...params, threadId })
    assert.equal(resumed.modelProvider, 'fixture')
    assert.equal(resumed.thread.id, threadId)
    assert.ok(resumed.thread.turns[0].items.some(item => item.type === 'agentMessage' && item.text === 'fixture-reply-2'))
    await runTurn(runtime, threadId, plan)
    const { thread } = await runtime.request('thread/read', { threadId, includeTurns: true })
    assert.equal(thread.turns.length, 2)
    assert.ok(thread.turns[1].items.some(item => item.type === 'agentMessage' && item.text === 'fixture-reply-3'))

    // Exercise the actual diagnostic thread and inspect the local provider's
    // input. Built-in namespaces may be delivered as additional_tools items.
    const { Diagnostics } = require('../electron/diagnostics.cjs')
    const { createExecutor } = require('../electron/scheduled-executor.cjs')
    const store = { read: async () => ({ servers: [] }) }
    const diagnostics = new Diagnostics(store, {}, {})
    const seconds = Math.floor(Date.now() / 1000)
    const conversationId = require('node:crypto').randomUUID()
    const value = { conversationId, text: 'Review just this metric summary from the fixture.' }
    diagnostics.approved.set(conversationId, { targets: [], text: value.text, created: seconds, expires: seconds + 120 })
    const execute = createExecutor(runtime, (payload, run, signal) => diagnostics.submit(payload, runtime, new Copilot(runtime), signal), store)
    const result = await execute({ value, diagnostic: true }, AbortSignal.timeout(30000), async () => {})
    assert.equal(result.text, 'fixture-reply-4')
    const payload = JSON.parse(requests.at(-1))
    const tools = [...(payload.tools || []), ...payload.input.filter(item => item.type === 'additional_tools').flatMap(item => item.tools)]
    assert.ok(requests.at(-1).includes(value.text))
    assert.doesNotMatch(requests.at(-1), /serverloom-fixture-only|<cwd>|<workspace_roots>|servers_list|servers_exec|servers_monitor_query/)
    assert.doesNotMatch(JSON.stringify(tools), /declare const tools: \{ (exec_command|write_stdin|view_image)|"name":"(exec_command|shell_command|view_image)"|"type":"web_search/)
    console.log(JSON.stringify({ version, handshake: runtime.state, models: models.length, dynamicTools: dynamicTools.length, resumed: true, turns: thread.turns.length, isolatedDiagnostic: true }))
  } finally {
    runtime.stop()
    server.close()
    server.closeAllConnections()
  }
}
check().catch(error => { console.error(error); process.exitCode = 1 })
