const { test } = require('node:test')
const assert = require('node:assert/strict')
const { Runtime } = require('../electron/runtime.cjs')
test('approvals only resolve a live request and never accept session-wide grants', () => {
  const runtime = new Runtime('unused', 'unused'); const sent = []
  runtime.rpc = { send: value => sent.push(value) }
  runtime.approvals.set(7, { params: { availableDecisions: ['accept', 'decline'] } })
  assert.throws(() => runtime.approve(7, 'acceptForSession'), /Invalid/)
  runtime.approve(7, 'decline')
  assert.deepEqual(sent, [{ id: 7, result: { decision: 'decline' } }])
  assert.throws(() => runtime.approve(7, 'accept'), /失效/)
})
test('restricts decisions to the runtime-provided options', () => {
  const runtime = new Runtime('unused', 'unused')
  runtime.approvals.set('a', { params: { availableDecisions: ['decline'] } })
  assert.throws(() => runtime.approve('a', 'accept'), /does not allow/)
})
test('a decision resolves only the matching pending request in its thread', () => {
  const runtime = new Runtime('unused', 'unused')
  const events = []
  runtime.rpc = { send() {} }
  runtime.on('event', event => events.push(event))
  runtime.approvals.set(1, { params: { threadId: 'first' } })
  runtime.approvals.set(2, { params: { threadId: 'second' } })

  runtime.approve(2, 'accept')
  assert.deepEqual([...runtime.approvals.keys()], [1])
  assert.deepEqual(events, [{ method: 'serverRequest/resolved', params: { threadId: 'second', requestId: 2 } }])
})
test('ending a turn aborts only its tool calls and suppresses their late replies', async () => {
  const runtime = new Runtime('unused', 'unused')
  const sent = [], signals = new Map(), releases = []
  runtime.toolHandler = (params, signal) => new Promise(resolve => {
    signals.set(params.callId, signal)
    releases.push(resolve)
  })
  const owners = [
    { threadId: 'chat', turnId: 'done' }, { threadId: 'chat', turnId: 'next' }, { threadId: 'another', turnId: 'done' }
  ]
  const calls = owners.map((owner, id) => runtime.dispatchTool({ id, params: { ...owner, callId: id } }, { send: reply => sent.push(reply.id) }))
  runtime.cancelTools(owners[0])
  assert.deepEqual([...signals.values()].map(signal => signal.aborted), [true, false, false])
  for (const release of releases) release('ok')
  await Promise.all(calls)
  assert.deepEqual(sent, [1, 2])
})

test('isolated diagnostics reject questions, approvals and dynamic tool calls without publishing them to a normal chat', () => {
  const runtime = new Runtime('unused', 'unused')
  const sent = [], events = []
  runtime.on('event', event => events.push(event))
  runtime.blockRequests = () => true
  const rpc = { send: reply => sent.push(reply) }
  const methods = ['item/tool/requestUserInput', 'item/tool/call', 'item/commandExecution/requestApproval', 'item/fileChange/requestApproval']
  for (const [id, method] of methods.entries()) runtime.handleRequest({ id, method, params: { threadId: 'isolated' } }, rpc)
  assert.deepEqual(sent.map(r=>r.id), [0,1,2,3])
  assert.ok(sent.every(r=>r.error && !r.result))
  assert.equal(runtime.questions.size + runtime.approvals.size + runtime.toolCalls.size, 0)
  assert.deepEqual(events, [])
  runtime.blockRequests = () => false
  runtime.handleRequest({ id: 4, method: methods[0], params: { threadId: 'normal' } }, rpc)
  assert.equal(events.length, 1)
  assert.equal(runtime.questions.size, 1)
})
