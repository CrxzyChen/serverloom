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
