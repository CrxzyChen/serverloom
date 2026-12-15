// Produce the same observation, incident and ledger shapes as the desktop
// application. No user data, local configuration or network access is needed.
const { connectionVersion } = require('../../../../electron/store.cjs')
const { watchStatus, recordObservation } = require('../../../../electron/inspection-alerts.mjs')
const { enrich, sampleHistory } = require('../../../../electron/watch-incidents.cjs')

const start = Number(process.argv[2])
const server = {
  id: 'demo', host: 'demo.example.invalid', port: 2222, user: 'tester',
  authType: 'sshAgent', configStatus: 'configured', authorizationId: 'auth'
}
const target = { id: server.id, connectionVersion: connectionVersion(server), rules: {} }
const thresholds = Object.fromEntries(['cpu', 'memory', 'disk', 'rx', 'tx']
  .map(metric => [metric, { high: 90, clear: 85 }]))
const plan = {
  id: 'plan', enabled: true, desktop: true, targets: [target], intervalMinutes: 1,
  thresholds, nextAt: start, silences: []
}
const inspectionWatch = { events: [], sequence: 0, plans: [plan] }
const data = { servers: [server], scheduler: { paused: false }, inspectionWatch }
const snapshots = []
const save = () => snapshots.push(JSON.stringify(data))
save()

function observe(value, nextSample = true) {
  const now = plan.nextAt
  const stamp = nextSample ? now : now - 60
  const module = { available: true, collectedAt: stamp }
  const row = value === null ? { state: 'timeout', checkedAt: now, checks: {} } :
    watchStatus({
      protocol: 1, schema: 2, lastSample: stamp, config: { intervalSeconds: 30, modules: ['system', 'network'] },
      modules: { system: module, network: module },
      resources: {
        sampledAt: stamp, cpuPercent: value, memoryPercent: value,
        disks: [{ mount: '/var', usedPercent: value }],
        network: [{ name: 'eth0', rxBytesPerSecond: value * 125000, txBytesPerSecond: value * 125000 }]
      }
    }, now, thresholds)
  const changes = recordObservation(target, row, 1, { startedAt: now, dueAt: now })
  sampleHistory(target, row, inspectionWatch.events, plan.id)
  for (const change of changes) {
    const event = { ...change, seq: ++inspectionWatch.sequence, planId: plan.id,
      serverId: target.id, connectionVersion: target.connectionVersion }
    enrich(inspectionWatch, event, plan, target, row, server, now)
    inspectionWatch.events.unshift(event)
  }
  plan.lastAt = now
  plan.nextAt += 60
  save()
}

observe(92)
observe(92, false)
observe(94)
observe(83)
observe(81)
observe(null)
observe(null)
observe(null)
observe(64)
observe(64)
// A subsequent maintenance window must suppress both edges.
plan.silences = [{ start: plan.nextAt, end: plan.nextAt + 360, maintenance: true }]
for (const value of [96, 95, 82, 80]) observe(value)
process.stdout.write('[' + snapshots.join(',') + ']')
