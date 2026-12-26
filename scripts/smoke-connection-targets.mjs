import { _electron as electron } from 'playwright'
import { mkdir, mkdtemp } from 'node:fs/promises'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'

await mkdir('artifacts', { recursive: true })
const data = await mkdtemp(resolve('artifacts/connection-targets-'))
const app = await electron.launch({ args: ['.'], env: {...process.env, SERVERS_TEST_DATA:data, SERVERS_DEV:'0'} })
try {
  const page = await app.firstWindow(), errors = []
  page.setDefaultTimeout(12000)
  page.on('pageerror', error => errors.push(error.message))
  await app.evaluate(({ BrowserWindow, dialog, clipboard }) => {
    const require = process.getBuiltinModule('module').createRequire(process.cwd()+'/package.json')
    const { Workbench } = require('./electron/workbench.cjs')
    const { forRenderer, checkConnectionVersion } = require('./electron/store.cjs')
    BrowserWindow.getAllWindows()[0].setSize(1520,950)
    dialog.showMessageBoxSync = () => 1
    global.connections = []
    global.commands = []
    global.terminalProbe = { copies: [], input: [] }
    clipboard.writeText = text => {
      if (global.terminalProbe.fail) throw new Error('Clipboard unavailable')
      global.terminalProbe.copies.push(text)
    }
    // Replace the SSH transport only. Use the desktop store, IPC, editor,
    // revision calculation and collector code for both fake hosts.
    Workbench.prototype.open = async function (serverId, kind, cols, rows, quiet, version) {
      const stored = (await this.store.read()).servers.find(s => s.id === serverId)
      checkConnectionVersion(stored, version)
      const server = forRenderer(stored)
      const id = 'fixture-' + global.connections.push([kind, server.host])
      const attrs = { size:4, mode:0o100640, mtime:1, isFile:()=>true, isDirectory:()=>false, isSymbolicLink:()=>false }
      const sftp = {
        realpath: (path, cb) => cb(null, path),
        readdir: (path, cb) => cb(null, [{filename:'example.conf',attrs}]),
        lstat: (path, cb) => cb(null, attrs),
        open: (p, flags, cb) => cb(null,Buffer.from('base')),
        fstat: (h,cb) => cb(null,attrs),
        read: (h,b,off,n,pos,cb) => cb(null,h.copy(b,off,pos,pos+n)),
        close: (h,cb) => cb(null)
      }
      const probe = global.terminalProbe
      if (kind === 'ssh') {
        probe.cols = cols
        probe.output = data => this.emit({ method:'workbench/event', params: { id, type:'data', data } })
      }
      const stream = { setWindow(rows, columns) { probe.cols = columns }, write(data) { probe.input.push(data) }, close() {} }
      this.sessions.set(id, { kind, server, version, sftp, client:{end(){}, destroy(){}}, stream })
      return { id, server, home:'/etc' }
    }
    Workbench.prototype.command = async function (id, command) {
      global.commands.push(command)
      if (!command.startsWith('if [ -x')) throw new Error('unexpected maintenance command')
      return { code:0, stdout:'absent' }
    }
  })
  const original = await page.evaluate(() => window.servers.saveServer({
    name:'Fixture', host:'a.invalid', user:'alice', port:22, authType:'sshAgent'
  }))
  await page.reload()
  const overview = page.locator('.server-row').filter({hasText:'Fixture'})
  const tool = name => page.locator('.workspace-actions').getByRole('button',{name})
  const edit = async (label, value) => {
    await overview.click()
    await page.getByRole('button',{name:'编辑服务器',exact:true}).click()
    await page.getByLabel(label,{exact:true}).fill(value)
    await page.getByRole('button',{name:'保存服务器',exact:true}).click()
    await page.getByRole('dialog').waitFor({state:'hidden'})
    return page.evaluate(async () => (await window.servers.load()).servers[0])
  }
  await overview.click()
  const strip = page.getByRole('tablist', { name: '工具标签页' })
  const firstHeight = await strip.evaluate(el => el.offsetHeight)
  await tool(/文件管理器/).click()
  await page.getByRole('button',{name:'example.conf'}).click()
  await page.getByRole('button',{name:'编辑',exact:true}).click()
  const draft = page.locator('.file-editor-input')
  await draft.fill('edit for A')
  const withNotes = await edit('用途与备注','notes only')
  assert.equal(withNotes.connectionVersion, original.connectionVersion)
  await tool(/文件管理器/).click()
  assert.equal(await draft.inputValue(), 'edit for A')
  assert.equal(await draft.isEditable(), true)
  await overview.click()
  await tool(/网络监控/).click()
  await page.getByRole('heading',{name:'启用长期网络监控'}).waitFor()
  await overview.click()
  await tool(/SSH 终端/).click()
  await page.getByText('已连接',{exact:true}).waitFor()
  await checkTerminalClipboard(app, page)
  const changed = await edit('主机地址','b.invalid')
  assert.notEqual(changed.connectionVersion, original.connectionVersion)
  assert.equal(await page.getByRole('tab',{name:/旧连接/}).count(),3)
  await page.getByRole('tab',{name:/SSH 终端.*旧连接/}).click()
  await page.getByRole('alert').filter({hasText:'旧工具已停用'}).waitFor()
  assert.equal(await page.locator('.terminal-host').count(),0)
  await page.getByRole('tab',{name:/文件管理器.*旧连接/}).click()
  assert.equal(await draft.inputValue(), 'edit for A')
  assert.equal(await draft.isEditable(), false)
  assert.equal(await page.getByRole('button',{name:'保存',exact:true}).isDisabled(),true)
  assert.equal(await page.getByRole('button',{name:'重新连接',exact:true}).isDisabled(),true)
  await page.getByRole('tab',{name:/网络监控.*旧连接/}).click()
  await page.getByRole('alert').filter({hasText:'旧工具已停用'}).waitFor()
  await assert.rejects(page.evaluate(s => window.servers.collectorManage(s.id,'stop',s.connectionVersion),original),/连接配置已变化/)
  await assert.rejects(page.evaluate(s => window.servers.openTool({serverId:s.id,kind:'files'}),original),/缺少服务器连接信息/)
  await overview.click()
  await tool(/文件管理器/).click()
  await page.getByRole('button',{name:'example.conf'}).waitFor()
  assert.equal(await page.getByRole('tab',{name:/文件管理器/}).count(),2)
  assert.equal(await draft.inputValue(), 'edit for A')
  assert.deepEqual(await app.evaluate(()=>global.connections),[['files','a.invalid'],['files','a.invalid'],['ssh','a.invalid'],['files','b.invalid']])
  assert.equal(await app.evaluate(()=>global.commands.length),1)
  const restored = await edit('主机地址','a.invalid')
  assert.equal(restored.connectionVersion, original.connectionVersion)
  assert.equal(await page.getByRole('tab',{name:/旧连接/}).count(),4)
  assert.equal(await app.evaluate(()=>global.connections.length),4)
  await tool(/文件管理器/).click()
  await page.getByRole('button',{name:'example.conf'}).waitFor()
  assert.equal(await page.getByRole('tab',{name:/文件管理器/}).count(),3)
  assert.equal(await draft.isEditable(),false)
  await page.getByRole('tab',{name:/文件管理器.*旧连接/}).first().click()
  const leave = page.getByRole('button',{name:'退出编辑',exact:true})
  page.once('dialog', dialog => dialog.dismiss())
  await leave.click()
  assert.equal(await draft.inputValue(), 'edit for A')
  page.once('dialog', dialog => dialog.accept())
  await leave.click()
  await draft.waitFor({state:'detached'})
  // Stale tabs and the new targets now overflow the same strip.
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(1280, 800))
  await page.waitForFunction(() => innerWidth <= 1280)
  const scrolling = await strip.evaluate(el => {
    el.scrollLeft = 0
    const wheel = options => el.dispatchEvent(new WheelEvent('wheel', {
      bubbles: true, cancelable: true, deltaY: 80, ...options,
    }))
    const native = wheel({ ctrlKey: true }) && wheel({ shiftKey: true }) && wheel({ deltaX: 35 })
    const atStart = el.scrollLeft === 0
    const moved = !wheel({}) && el.scrollLeft > 0
    return { native, atStart, moved, height: el.offsetHeight, vertical: el.scrollHeight > el.clientHeight }
  })
  assert.deepEqual(scrolling, { native: true, atStart: true, moved: true, height: firstHeight, vertical: false })
  assert.deepEqual(errors,[])
  console.log('PASS unchanged notes, stale SSH, file and monitor tabs, preserved draft, blocked maintenance and fresh target')
} finally {
  await app.close()
}

async function checkTerminalClipboard(app, page) {
  // Keep the real xterm, desktop IPC and key events, without touching the OS clipboard.
  await page.evaluate(() => {
    window.pasteProbe = { reads: 0, text: 'printf "粘贴 ok"' }
    Object.defineProperty(navigator, 'clipboard', { value: { async readText() {
      const probe = window.pasteProbe
      probe.reads++
      if (probe.fail) throw new Error('Clipboard unavailable')
      if (probe.delay) return new Promise(resolve => { probe.resolve = resolve })
      return probe.text
    } } })
    document.addEventListener('copy', e => {
      e.preventDefault()
      e.stopImmediatePropagation()
    }, true)
    document.addEventListener('keydown', e => {
      if ((e.ctrlKey && e.code === 'KeyV') || (e.shiftKey && e.key === 'Insert')) e.preventDefault()
    }, true)
  })
  const command = 'printf "copy ok"'
  const screen = page.locator('.terminal-host .xterm-screen')
  const button = page.getByRole('button', { name: '复制选区', exact: true })
  const cols = await app.evaluate((_, command) => {
    global.terminalProbe.output('$ ' + command + '\r\n中文输出\r\n')
    return global.terminalProbe.cols
  }, command)
  await screen.locator('.xterm-rows').filter({ hasText: command }).waitFor()
  async function select(startColumn, endColumn, startRow = 0, endRow = startRow) {
    // Dispatch one drag without letting the desktop cursor move between its events.
    await screen.evaluate((screen, { cols, startColumn, endColumn, startRow, endRow }) => {
      const box = screen.getBoundingClientRect()
      const width = box.width / cols
      const height = screen.querySelector('.xterm-rows > div').getBoundingClientRect().height
      function mouse(type, column, row) {
        screen.dispatchEvent(new MouseEvent(type, {
          bubbles: true, cancelable: true, detail: 1, buttons: type === 'mouseup' ? 0 : 1,
          clientX: box.x + (column + 0.1) * width, clientY: box.y + (row + 0.5) * height
        }))
      }
      mouse('mousedown', startColumn, startRow)
      mouse('mousemove', endColumn, endRow)
      mouse('mouseup', endColumn, endRow)
    }, { cols, startColumn, endColumn, startRow, endRow })
  }
  assert.ok(await button.isDisabled())
  await select(2, 2 + command.length)
  await page.keyboard.press('Control+c')
  await button.getByText('已复制').waitFor()
  await page.keyboard.press('Control+Shift+c')
  await page.keyboard.press('Control+Insert')
  await button.click()
  await screen.click({ button: 'right', position: { x: 35, y: 6 } })
  await select(2, 8, 0, 1)
  await page.keyboard.press('Control+c')
  await button.getByText('已复制').waitFor()
  // A failed clipboard write must never fall through to a remote interrupt.
  await app.evaluate(() => { global.terminalProbe.fail = true })
  await page.keyboard.press('Control+c')
  await button.getByText('复制失败').waitFor()
  await app.evaluate(() => { global.terminalProbe.fail = false })
  const longCommand = 'echo ' + 'a'.repeat(cols) + '-END'
  await app.evaluate((_, text) => global.terminalProbe.output(text + '\r\n'), longCommand)
  await screen.locator('.xterm-rows').filter({ hasText: '-END' }).waitFor()
  await select(0, longCommand.length - cols, 2, 3)
  await page.keyboard.press('Control+c')
  await button.getByText('已复制').waitFor()
  assert.deepEqual(await app.evaluate(() => global.terminalProbe.input), [])
  await screen.click({ position: { x: 20, y: 10 } })
  await page.keyboard.press('Control+c')
  await page.keyboard.press('Control+Shift+c')
  await button.getByText('未选文字').waitFor()
  const newline = process.platform === 'win32' ? '\r\n' : '\n'
  const expected = [...Array(5).fill(command), command + newline + '中文输出', longCommand]
  assert.deepEqual(await app.evaluate(() => global.terminalProbe.copies), expected)
  assert.deepEqual(await app.evaluate(() => global.terminalProbe.input), ['\x03'])
  assert.equal(await page.evaluate(() => window.pasteProbe.reads), 0)
  console.log('PASS SSH copy shortcuts, toolbar, right click, multiline and wrapped text, clipboard failure and Ctrl+C interrupt')
  await checkTerminalPaste(app, page, screen)
}

async function checkTerminalPaste(app, page, screen) {
  const button = page.getByRole('button', { name: '粘贴', exact: true })
  const input = () => app.evaluate(() => global.terminalProbe.input)
  const setClipboard = state => page.evaluate(state => { Object.assign(window.pasteProbe, state) }, state)
  const nativePaste = text => page.evaluate(text => {
    const data = new DataTransfer()
    data.setData('text/plain', text)
    const event = new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: data })
    document.querySelector('.terminal-host .xterm-helper-textarea').dispatchEvent(event)
    return event.defaultPrevented
  }, text)
  await app.evaluate(() => { global.terminalProbe.input.length = 0 })
  for (const key of ['Control+v', 'Control+Shift+v', 'Shift+Insert']) await page.keyboard.press(key)
  await button.click()
  await screen.click({ button: 'right', position: { x: 35, y: 6 } })
  await button.getByText('已粘贴').waitFor()
  assert.ok(await nativePaste('native paste'))
  const expected = [...Array(5).fill('printf "粘贴 ok"'), 'native paste']
  assert.deepEqual(await input(), expected)
  assert.equal(await page.evaluate(() => window.pasteProbe.reads), 5)
  await setClipboard({ text: '' })
  await page.keyboard.press('Control+v')
  await button.getByText('没有文本').waitFor()
  await setClipboard({ fail: true })
  await page.keyboard.press('Control+v')
  await button.getByText('粘贴失败').waitFor()
  await setClipboard({ fail: false, text: 'private text\r\n' })
  async function confirmPaste(accept, action) {
    await action()
    const dialog = page.getByRole('dialog', { name:'确认粘贴' })
    await dialog.waitFor()
    assert.match(await dialog.innerText(), /alice@a\.invalid:22/)
    assert.doesNotMatch(await dialog.innerText(), /private text/)
    await dialog.getByText('预览粘贴内容').click()
    assert.ok((await dialog.locator('pre').textContent()).length > 0)
    await dialog.getByRole('button', { name:accept ? '确认粘贴' : '取消', exact:true }).click()
    await dialog.waitFor({state:'hidden'})
  }
  await confirmPaste(false, () => page.keyboard.press('Control+v'))
  await confirmPaste(false, () => nativePaste('private text\x03'))
  assert.deepEqual(await input(), expected)
  await app.evaluate(() => global.terminalProbe.output('\x1b[?2004hbracketed'))
  await screen.locator('.xterm-rows').filter({ hasText: 'bracketed' }).waitFor()
  await confirmPaste(true, () => nativePaste('first\r\n第二行'))
  expected.push('\x1b[200~first\r第二行\x1b[201~')
  assert.deepEqual(await input(), expected)
  // A late read after leaving and returning to this tab must not be pasted.
  await setClipboard({ delay: true })
  await page.keyboard.press('Control+v')
  await page.waitForFunction(() => typeof window.pasteProbe.resolve === 'function')
  await page.getByRole('tab', { name: /概览/ }).click()
  await page.getByRole('tab', { name: /SSH 终端/ }).click()
  await page.waitForFunction(() => document.activeElement?.classList.contains('xterm-helper-textarea'))
  await page.evaluate(() => { window.pasteProbe.resolve('stale text') })
  assert.deepEqual(await input(), expected)
  // At the CSS breakpoint, opening SSH should dismiss Copilot and focus the terminal.
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(980, 720))
  await button.waitFor({ state: 'hidden' })
  await page.locator('.server-row').filter({ hasText: 'Fixture' }).click({ button: 'right' })
  await page.getByRole('menuitem', { name: 'SSH 终端', exact: true }).click()
  await button.waitFor()
  await page.waitForFunction(() => document.activeElement?.classList.contains('xterm-helper-textarea'))
  await setClipboard({ delay: false, text: '新粘贴' })
  await page.keyboard.press('Control+v')
  expected.push('\x1b[200~新粘贴\x1b[201~')
  assert.deepEqual(await input(), expected)
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(1520, 950))
  await page.getByLabel('切换侧边栏', { exact: true }).click()
  await page.getByRole('button', { name: '打开 Copilot', exact: true }).click()
  await screen.click({ position: { x: 35, y: 6 } })
  await setClipboard({ text: 'x'.repeat(65537) })
  await page.keyboard.press('Control+v')
  await button.getByText('粘贴失败').waitFor()
  assert.deepEqual(await input(), expected)
  console.log('PASS SSH paste shortcuts, toolbar, right click, native paste, confirmation, bracketed paste and stale clipboard reads')
}
