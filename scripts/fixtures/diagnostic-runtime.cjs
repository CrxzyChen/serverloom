const { Runtime } = require('../../electron/runtime.cjs')
const { Copilot } = require('../../electron/copilot.cjs')

module.exports = function mockDiagnosticRuntime(fixture) {
  // No model is contacted. Exercise queueing, the desktop runtime adapter and result routing.
  const original = Runtime.prototype.request
  Runtime.prototype.request = async function(method, params) {
    if (method.startsWith('thread/')) {
      if (method !== 'thread/start' || !params.ephemeral || params.dynamicTools.length || params.sandbox !== 'read-only') throw new Error('unsafe thread')
      if (params.environments?.length !== 0 || params.runtimeWorkspaceRoots?.length !== 0) throw new Error('unexpected workspace')
      return { thread:{ id:'isolated' }, sandbox:{ type:'readOnly', networkAccess:false }, approvalPolicy:'never' }
    }
    if (method === 'turn/start') {
      if (params.threadId !== 'isolated' || params.approvalPolicy !== 'never' || params.sandboxPolicy.type !== 'readOnly' || params.sandboxPolicy.networkAccess) throw new Error('unsafe turn')
      fixture.prompts.push(params.input[0].text)
      setTimeout(() => {
        this.emit('event', { method:'turn/started', params:{ threadId:'isolated', turn:{ id:'test-turn' } } })
        this.emit('event', { method:'item/completed', params:{ threadId:'isolated', item:{ id:'message', type:'agentMessage', text:'模拟诊断完成，请核对系统模块。' } } })
        this.emit('event', { method:'turn/completed', params:{ threadId:'isolated', turn:{ id:'test-turn', status:'completed' } } })
      }, 60)
      return { turn:{ id:'test-turn' } }
    }
    return original.call(this, method, params)
  }
  Copilot.prototype.resolveSettings = async (_, options) => ({ model:'fixture', effort:'medium', ...options })
}
