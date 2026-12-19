const { test } = require('node:test')
const assert = require('node:assert/strict')
const { mkdtemp, mkdir, writeFile } = require('node:fs/promises')
const { tmpdir } = require('node:os')
const { join } = require('node:path')
const { checkSums, inventory } = require('../scripts/check-delivery.cjs')

test('platform lists must cover exactly the expected names and digests', () => {
  const hash = 'a'.repeat(64)
  const files = ['package.apk', 'images/phone.png']
  const sums = new Map(files.map(name => ['Android/' + name, hash]))
  const lines = files.map(name => hash + '  ' + name)
  const check = text => checkSums(text, files, sums, 'Android/')
  check(lines.join('\r\n') + '\r\n')
  check(lines.join('\n'))
  for (const text of [lines[0], lines[0] + '\n' + lines[0], lines.concat(lines[1]).join('\n'),
    lines.join('\n').replace('package.apk', '../package.apk'),
    lines.join('\n').replace('package.apk', 'old.apk'),
    lines.join('\n').replace(hash, 'b'.repeat(64)), lines.join('\n').replace('  ', ' ')]) {
    assert.throws(() => check(text))
  }
})

test('delivery creation refuses unlisted files and will not replace an existing manifest', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'nodetern-delivery-'))
  await mkdir(join(dir, 'Windows'))
  await mkdir(join(dir, 'Android/images'), { recursive: true })
  await writeFile(join(dir, 'README.md'), 'test')
  await inventory(dir, ['README.md'], true)
  await assert.rejects(inventory(dir, ['README.md'], false), /Missing/)
  await writeFile(join(dir, 'SHA256SUMS.txt'), 'existing')
  await assert.rejects(inventory(dir, ['README.md'], true), /Unexpected/)
  await inventory(dir, ['README.md'], false)
  await writeFile(join(dir, 'Android/images/extra.png'), 'test')
  await assert.rejects(inventory(dir, ['README.md'], false), /Unexpected/)
})
