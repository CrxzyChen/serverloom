const { randomUUID } = require('node:crypto')
const { testConnection } = require('./ssh.cjs')
const { checkConnectionVersion } = require('./store.cjs')

function describe(error, kind, auth) {
  const text = error?.message || ''
  if (/指纹|host key|verification failed/i.test(text)) return '主机指纹未通过核验，请先核对主机指纹和端口'
  if (/12 个/.test(text)) return '连接已满，请关闭闲置标签后重试'
  if (/timeout|timed out|超时/i.test(text)) return '检查超时，请核对网络、端口和服务状态'
  if (/ECONN|ENOTFOUND|EHOST|ENET|网络/.test(text)) return '无法建立网络连接，请核对地址和端口'
  if (/private key|私钥|密钥|ENOENT|EACCES/i.test(text)) return '无法读取或使用私钥，请检查文件、格式及权限'
  if (/authentication|agent|认证/i.test(text)) return auth === 'sshAgent' ? '认证失败，请核对 SSH Agent、已加载密钥和用户名' : '认证失败，请核对用户名和授权密钥'
  return kind === 'files' ? 'SFTP 不可用，请核对文件子系统和主目录权限' :
    kind === 'ssh' ? '无法打开交互终端，请核对 PTY 与 Shell 权限' : '系统 SSH 检查失败，请核对本机配置'
}

async function connectionCheck(workbench, serverId, version, kind, signal, basic = testConnection) {
  if (!['basic', 'ssh', 'files'].includes(kind)) throw new Error('无效的连接检查')
  const lookup = async () => {
    const server = (await workbench.store.read()).servers.find(s => s.id === serverId)
    checkConnectionVersion(server, version)
    signal.throwIfAborted()
    return server
  }
  const server = await lookup()
  const start = Date.now()
  let session, result
  const timeout = AbortSignal.timeout(15000)
  const stop = AbortSignal.any([signal,timeout])
  try {
    if (kind === 'basic') {
      if (!workbench.available) throw new Error('12 个连接已满')
      const id = randomUUID()
      workbench.sessions.set(id, { id, kind:'basic', opening:true })
      try {
        const response = await basic(server, stop)
        result = { status:response.status, message:response.status === 'passed' ? '系统 OpenSSH 认证和只读检查通过' : response.message }
      } finally { workbench.sessions.delete(id) }
    } else {
      session = await workbench.open(serverId, kind, 80, 24, true, version, { signal:stop, probe:true })
      result = { status:'passed', uploadSupported:session.uploadSupported, message:kind === 'ssh' ? '已成功打开交互式 Shell' : 'SFTP 连接和主目录解析成功' }
    }
  } catch (error) {
    result = { status:'failed', message:describe(error, kind, server.authType) }
  } finally { if (session) workbench.close(session.id) }
  const current = await lookup()
  if((current.authorizationId||'')!==(server.authorizationId||''))throw new Error('检查期间连接配置已变化，请重新核对')
  if (timeout.aborted) result = { status:'failed', message:'连接检查超时，请核对网络和服务状态' }
  return { ...result, kind, durationMs:Date.now()-start }
}

module.exports = { connectionCheck, describe }
