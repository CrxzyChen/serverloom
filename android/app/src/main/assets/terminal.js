'use strict'
;(() => {
  // API 29's stock Chromium 74 lacks the DOM helper used by xterm's row
  // renderer. These shims stay inside this offline, single-page WebView.
  if (!Element.prototype.replaceChildren) {
    Object.defineProperty(Element.prototype, 'replaceChildren', {
      configurable: true, writable: true,
      value(...nodes) {
        this.textContent = ''
        this.append(...nodes)
      }
    })
  }
  if (!Promise.allSettled) {
    Promise.allSettled = items => Promise.all(Array.from(items, item =>
      Promise.resolve(item).then(
        value => ({ status: 'fulfilled', value }),
        reason => ({ status: 'rejected', reason })
      )
    ))
  }
  let channel
  const send = (op, fields) => {
    if (channel) channel.postMessage(JSON.stringify({ op, ...fields }))
  }
  const term = new Terminal({
    fontSize: 13, lineHeight: 1.15, cursorBlink: true, scrollback: 3000,
    allowProposedApi: false, convertEol: false, screenReaderMode: false,
    theme: { background: '#09182d', foreground: '#e3edff', cursor: '#67f3e2', selectionBackground: '#275678',
      scrollbarSliderBackground: '#a4bad76b', scrollbarSliderHoverBackground: '#a4bad7bd',
      scrollbarSliderActiveBackground: '#67f3e2d9',
      green: '#64d98b', cyan: '#49cddd', red: '#f0737e', yellow: '#e7b85d' }
  })
  const fit = new FitAddon.FitAddon()
  const search = new SearchAddon.SearchAddon()
  term.loadAddon(fit)
  term.loadAddon(search)
  document.addEventListener('paste', event => {
    event.preventDefault()
    event.stopImmediatePropagation()
    const value = event.clipboardData && event.clipboardData.getData('text/plain') || ''
    send('paste', { value: value.length > 32768 ? ' '.repeat(32769) : value })
  }, true)
  const container = document.getElementById('terminal')
  term.open(container)
  // Never let remote control sequences write to the Android clipboard.
  for (const osc of [8, 52]) term.parser.registerOscHandler(osc, () => true)
  let replaying = false, confirmed = false
  let match
  const findText = (query, backwards, id) => {
    match = undefined
    if (!query) {
      search.clearDecorations()
      term.clearSelection()
      return
    }
    const options = { regex: false, caseSensitive: false }
    const found = backwards ? search.findPrevious(query, options) : search.findNext(query, options)
    if (!found) term.clearSelection()
    const value = term.getSelection()
    if (found) match = { query, backwards, id, value }
    send('search', { id, found, value })
  }
  term.onData(value => { if (!replaying) send('input', { value, confirmed }) })
  term.onSelectionChange(() => send('selection', { value: term.getSelection().slice(0,32768) }))
  term.onResize(({ cols, rows }) => send('size', { cols, rows }))
  const resize = () => {
    // During the first WebView layout a percentage height can resolve to
    // the height of one line. Fit against the actual visual viewport.
    const width = Math.floor(window.visualViewport && window.visualViewport.width || innerWidth)
    const height = Math.floor(window.visualViewport && window.visualViewport.height || innerHeight)
    if (width < 40 || height < 46) return
    container.style.width = (width - 8) + 'px'
    container.style.height = (height - 10) + 'px'
    const selected = match && match.value && term.getSelection() === match.value
    fit.fit()
    // An IME opening or closing resizes WebView several times. xterm can
    // lose the active selection during reflow. Only reselect a search hit.
    if (selected && !term.hasSelection()) findText(match.query, match.backwards, match.id)
  }
  window.addEventListener('resize', resize)
  if (window.visualViewport) window.visualViewport.addEventListener('resize', resize)
  requestAnimationFrame(resize)
  if (document.fonts) document.fonts.ready.then(resize)
  const screen = document.querySelector('.xterm-screen')
  let timer, origin, active = false, lastY
  const location = touch => {
    const box = screen.getBoundingClientRect()
    const x = Math.min(term.cols - 1, Math.max(0, Math.floor((touch.clientX - box.left) * term.cols / box.width)))
    const row = Math.min(term.rows - 1, Math.max(0, Math.floor((touch.clientY - box.top) * term.rows / box.height)))
    return { x, y: row + term.buffer.active.viewportY }
  }
  // Long press selects a complete row. Dragging extends the selection.
  screen.addEventListener('touchstart', e => {
    clearTimeout(timer)
    if (e.touches.length !== 1) return
    const t = e.touches[0]
    origin = location(t)
    lastY = t.clientY
    active = false
    timer = setTimeout(() => {
      active = true
      term.selectLines(origin.y, origin.y)
    }, 460)
  }, true)
  screen.addEventListener('touchmove', e => {
    if (!origin || e.touches.length !== 1) return
    const t = e.touches[0], p = location(t)
    if (!active) {
      if (Math.abs(t.clientY - lastY) > 7) clearTimeout(timer)
      return
    }
    e.preventDefault()
    e.stopImmediatePropagation()
    const a = origin.y * term.cols + origin.x, b = p.y * term.cols + p.x
    const first = Math.min(a,b)
    term.select(first % term.cols, Math.floor(first / term.cols), Math.abs(a-b)+1)
  }, {capture:true,passive:false})
  for (const type of ['touchend','touchcancel']) {
    screen.addEventListener(type, e => {
      clearTimeout(timer)
      if (active) { e.preventDefault(); e.stopImmediatePropagation() }
      active = false
      origin = null
    }, {capture:true,passive:false})
  }
  const decode = base64 => Uint8Array.from(atob(base64), x => x.charCodeAt(0))
  window.loom = {
    output(b64, bytes, replay) {
      if (replay) replaying = true
      term.write(decode(b64), () => send('ack', { bytes }))
    },
    attached() { term.write('', () => { replaying = false }); resize() },
    paste(b64) {
      confirmed = true
      try { term.paste(new TextDecoder().decode(decode(b64))) }
      finally { confirmed = false }
    },
    focus() { term.focus() },
    findText(b64, backwards, id) {
      findText(new TextDecoder().decode(decode(b64)), backwards, id)
    },
    selectLine() {
      const b = term.buffer.active
      const row = b.baseY + b.cursorY
      const line = b.getLine(row)
      const current = line ? line.translateToString(true).trim() : ''
      const target = current.length > 2 ? row : Math.max(row - 1, 0)
      term.selectLines(target, target)
    }
  }
  window.addEventListener('message', event => {
    if (channel || window !== window.top || event.data !== 'loom-terminal-v1' ||
        !event.ports || event.ports.length !== 1) return
    channel = event.ports[0]
    resize()
    send('ready', { cols: term.cols, rows: term.rows })
  })
})()
