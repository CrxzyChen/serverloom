const test = require('node:test')
const assert = require('node:assert/strict')
const { createHash } = require('node:crypto')
const { mkdtemp, writeFile, readFile } = require('node:fs/promises')
const { join } = require('node:path')
const { tmpdir } = require('node:os')
const { Collector } = require('../electron/collector.cjs')

async function fixture({ uid = 1000, denied = false, timeout = false, blockInfo = '16384 4096', installed = '1.2.3', sampleError = '' } = {}) {
  const root = await mkdtemp(join(tmpdir(), 'serverloom-install-'))
  const sha = b => createHash('sha256').update(b).digest('hex')
  const files = {}
  for (const name of ['install.sh', 'serverloom-collector-linux-amd64']) {
    await writeFile(join(root, name), name)
    files[name] = sha(name)
  }
  await writeFile(join(root, 'manifest.json'), JSON.stringify({ version: '1.2.3', schema: 2, protocol: 1, files }))
  const commands = [], uploads = [], closed = [], events = []
  let opened = 0, verified = false
  const ok = stdout => ({ code: 0, stdout, stderr: '' })
  const wb = {
    async open(id, kind, cols, rows, quiet, version) {
      assert.equal(version, 'target')
      return { id: ++opened }
    },
    close(id) { closed.push(id) },
    async verifyTarget(id) {
      assert.equal(id, 1)
      assert.equal(uploads.length, 3)
      verified = true
    },
    async transfer(id, target, local, upload) {
      assert.equal(id, 1)
      assert.equal(upload, true)
      uploads.push(sha(await readFile(local)))
    },
    async command(id, cmd, input, ms) {
      commands.push({ cmd, input, ms })
      if (cmd.startsWith('test "$(uname -s)"')) return ok(JSON.stringify({ uid, user: 'operator', arch: 'x86_64' }))
      if (cmd === 'sudo -n true') {
        assert.ok(uid !== 0)
        return denied ? { code: 1, stderr: 'sudo: a password is required' } : ok('')
      }
      if (cmd.startsWith('if [ -x ')) return ok(id === 1 ? '{}' : 'installed')
      if (cmd.startsWith('if [ -d /var/lib/serverloom-collector ')) return ok(blockInfo)
      if (cmd.startsWith('umask 077; mkdir ')) return ok('')
      if (cmd.startsWith('sha256sum ')) return ok(uploads.join('\n'))
      if (/^(sudo -n )?sh /.test(cmd)) {
        assert.ok(verified)
        assert.equal(cmd.startsWith('sudo -n '), uid !== 0)
        assert.ok(ms >= 120000 && ms <= 300000)
        if (timeout) throw Object.assign(new Error('timeout'), { code: 'SSH_COMMAND_TIMEOUT' })
        return ok('')
      }
      if (cmd.endsWith('collector query')) {
        assert.equal(id, 2)
        assert.deepEqual(JSON.parse(input), { protocol: 1, op: 'status' })
        return ok(JSON.stringify({ protocol: 1, ok: true, data: {
          version: installed, lastSample: 123, protocol: 1, schema: 2, error: sampleError
        } }))
      }
      throw new Error('Unexpected command: ' + cmd)
    }
  }
  const collector = new Collector(wb, root, e => events.push(e.params.message))
  return { install: () => collector.install('server', {}, 'target'), commands, uploads, closed, events, collector }
}

test('SSH access without noninteractive sudo stops before staging', async () => {
  const f = await fixture({ denied: true })
  await assert.rejects(f.install(), /SSH 已登录普通账户.*sudo.*本人验证/)
  assert.equal(f.uploads.length, 0)
  assert.deepEqual(f.closed, [1])
  assert.equal(f.commands.length, 2)
  assert.equal(f.commands[1].cmd, 'sudo -n true')
  assert.ok(f.commands.every(c => !c.input))
  assert.equal(f.collector.busy.size, 0)
})

test('low available space stops before uploads or changes to an existing service', async () => {
  for (const blockInfo of ['0 4096', '16383 4096']) {
    const f = await fixture({ blockInfo })
    await assert.rejects(f.install(), /可用空间不足 64 MiB/)
    assert.equal(f.uploads.length, 0)
    assert.equal(f.commands.some(({ cmd }) => cmd.includes('mkdir') || cmd.includes('install.sh')), false)
    assert.deepEqual(f.closed, [1])
  }
})

test('unsupported disk statistics leave final verification to the collector', async () => {
  const f = await fixture({ blockInfo: '? ?' })
  assert.equal((await f.install()).installed, true)
})

test('installation allows systemd time to stop, then verifies the live version over a fresh connection', async () => {
  for (const uid of [0, 1000]) {
    const f = await fixture({ uid })
    const result = await f.install()
    assert.equal(result.status.data.version, '1.2.3')
    assert.equal(f.commands.filter(c => c.cmd === 'sudo -n true').length, uid === 0 ? 0 : 1)
    assert.deepEqual(f.closed, [1, 2])
    assert.equal(f.events.at(-1), '采集器已启用')
  }
})

test('an interrupted install remains unconfirmed and is never automatically repeated', async () => {
  const f = await fixture({ timeout: true })
  await assert.rejects(f.install(), /等待超时.*尚未确认/)
  assert.equal(f.commands.filter(c => /^(sudo -n )?sh /.test(c.cmd)).length, 1)
  assert.deepEqual(f.closed, [1])
  assert.equal(f.collector.busy.size, 0)
})

test('an old daemon or failed sampling cannot count as a successful installation', async () => {
  const old = await fixture({ installed: '1.2.2' })
  await assert.rejects(old.install(), /版本不一致/)
  const paused = await fixture({ sampleError: 'low_disk_space' })
  await assert.rejects(paused.install(), /采样异常/)
  for (const f of [old, paused]) {
    assert.equal(f.events.includes('采集器已启用'), false)
    assert.deepEqual(f.closed, [1, 2])
  }
})
