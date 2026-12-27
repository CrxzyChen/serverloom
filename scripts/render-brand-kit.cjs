// Run after brand:render. The presentation and exports are rendered entirely
// from the shipping SVG paths. No font files or developer data are packaged.
const { app, BrowserWindow } = require('electron')
const { mkdir, readFile, writeFile, copyFile } = require('node:fs/promises')
const { resolve, join } = require('node:path')
const { master, mark, artwork, brandingFiles } = require('./branding.cjs')
app.commandLine.appendSwitch('force-device-scale-factor', '1')

const output = resolve(process.argv[2] || 'artifacts/brand')
const fonts = 'HarmonyOS Sans SC, Microsoft YaHei, Noto Sans CJK SC, sans-serif'
const inner = svg => svg.replace(/^[\s\S]*?<\/title>\s*/, '').replace(/<\/svg>\s*$/, '')
const wrap = (w, h, contents) => `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">
  <title>NodeTern · 巡燕</title>
  ${contents}
</svg>
`

function layout(icon, word, tile, android) {
  const dark = icon.background
  const white = '#F4F8FF'
  const bare = inner(mark(icon))
  const mono = color => inner(mark(icon, color))
  const onLight = bare.replace(icon.wing.color, '#008B79').replace(icon.tail.color, '#2672C8')
  const type = (color, id) => `<g fill="${color}" fill-rule="evenodd">${inner(word).replaceAll('letter-e', 'letter-e-' + id)}</g>`
  function signature(light, chinese, id) {
    const ink = light ? dark : white
    const divider = light ? '#B0BFCD' : '#455977'
    return `<g transform="translate(2 0) scale(1.5)">${light ? onLight : bare}</g>
  <g transform="translate(198 55)">${type(ink, id)}</g>${chinese ? `
  <path d="M670 61V131" stroke="${divider}" stroke-width="2"/>
  <text x="705" y="125" font-family="${fonts}" font-weight="700" font-size="80" letter-spacing="5" fill="${ink}">巡燕</text>` : ''}`
  }
  const round = (background, symbol) => `<circle cx="64" cy="64" r="64" fill="${background}"/>
  <g transform="translate(64 64) scale(.93) translate(-64 -64)">${symbol}</g>`
  const launcher = `<clipPath id="launcher"><circle cx="64" cy="64" r="64"/></clipPath>
  <g clip-path="url(#launcher)">
    <image href="${android.glass}" x="-32" y="-32" width="192" height="192"/>
    <image href="${android.tern}" x="6.4" y="6.4" width="115.2" height="115.2"/>
  </g>`
  const themed = round('#BBF5E9', mono('#0C544F').replace(icon.wing.d, icon.silhouette))
  const samples = [
    [`<g transform="scale(.25)">${inner(tile)}</g>`, 'Windows'],
    [launcher, 'Android'],
    [themed, '主题图标'],
    [mono(dark), '单色标志']
  ]
  const board = wrap(1440, 832, `<defs>
    <radialGradient id="sky" cx=".16" cy=".3" r=".85">
      <stop stop-color="#10293B"/>
      <stop offset=".64" stop-color="${dark}"/>
      <stop offset="1" stop-color="#0A1220"/>
    </radialGradient>
  </defs>
  <rect width="1440" height="832" fill="#F1F5F9"/>
  <rect width="1440" height="520" fill="url(#sky)"/>
  <g fill="none" stroke-width="1.4">
    <path d="M-62 481Q172 463 368 520M-62 450Q160 439 435 520M-62 418Q145 410 509 520" stroke="#4DC4CE" opacity=".13"/>
    <path d="M1009 -47Q1226 132 1500 165M1080 -47Q1254 87 1500 131M1147 -47Q1313 53 1500 97" stroke="#71AEEB" opacity=".16"/>
  </g>
  <g transform="translate(152 133) scale(1.299)">${signature(false, true, 'board')}</g>
  ${samples.map(([graphic, label], index) => {
    const cx = 222 + index * 332
    return `<g transform="translate(${cx - 64} 578)">${graphic}</g>
  <text text-anchor="middle" x="${cx}" y="764" font-size="23" font-family="Segoe UI, ${fonts}" font-weight="500" fill="#40536B">${label}</text>`
  }).join('\n  ')}`)
  return new Map([
    ['NodeTern-preview', [board, 1440, 832]],
    ['NodeTern-icon', [tile, 1024, 1024]],
    ['NodeTern-mark', [mark(icon), 1040, 880]],
    ['NodeTern-mark-light-bg', [wrap(104, 88, `<g transform="translate(-12 -20)">${onLight}</g>`), 1040, 880]],
    ['NodeTern-mono-dark', [mark(icon, dark), 1040, 880]],
    ['NodeTern-mono-white', [mark(icon, '#FFFFFF'), 1040, 880]],
    ['NodeTern-android', [wrap(128, 128, launcher), 512, 512]],
    ['NodeTern-themed', [wrap(128, 128, themed), 512, 512]],
    ['NodeTern-wordmark', [word, 1736, 320]],
    ['NodeTern-lockup-dark-bg', [wrap(656, 192, signature(false, false, 'dark')), 1312, 384]],
    ['NodeTern-lockup-light-bg', [wrap(656, 192, signature(true, false, 'light')), 1312, 384]],
    ['NodeTern-bilingual-dark-bg', [wrap(880, 192, signature(false, true, 'dark')), 1760, 384]],
    ['NodeTern-bilingual-light-bg', [wrap(880, 192, signature(true, true, 'light')), 1760, 384]]
  ])
}

async function rasterize(svg, width, height) {
  const win = new BrowserWindow({
    width: width * 2, height: height * 2, useContentSize: true, show: false, transparent: true,
    frame: false, enableLargerThanScreen: true,
    webPreferences: { sandbox: true, contextIsolation: true, backgroundThrottling: false }
  })
  try {
    const html = `<meta charset="utf-8"><style>body{margin:0}svg{display:block;width:100vw;height:100vh}</style>${svg}`
    await win.loadURL('data:text/html;charset=utf-8,' + encodeURIComponent(html))
    await win.webContents.executeJavaScript('document.fonts.ready.then(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))')
    const capture = await win.webContents.capturePage()
    if (capture.getSize().width !== width * 2 || capture.getSize().height !== height * 2) {
      throw new Error('Incorrect export viewport ' + JSON.stringify(capture.getSize()))
    }
    return capture.resize({ width, height, quality: 'best' }).toPNG()
  } finally { win.destroy() }
}

app.on('window-all-closed', () => {})
app.whenReady().then(async () => {
  const tile = await readFile(resolve(master), 'utf8')
  const word = await readFile(resolve('docs/images/nodetern-wordmark.svg'), 'utf8')
  const layers = new Map()
  const android = {}
  for (const density of ['drawable-xxxhdpi', 'drawable-night-xxxhdpi']) {
    for (const name of ['glass', 'tern']) {
      const file = `android/app/src/main/res/${density}/veil_${name}.png`
      const data = await readFile(resolve(file))
      layers.set(file, data)
      if (density === 'drawable-xxxhdpi') android[name] = 'data:image/png;base64,' + data.toString('base64')
    }
  }
  const files = layout(artwork(tile), word, tile, android)
  await mkdir(output, { recursive: true })
  for (const [name, [svg, w, h]] of files) {
    const base = join(output, name)
    await writeFile(base + '.svg', svg)
    await writeFile(base + '.png', await rasterize(svg, w, h))
  }
  await copyFile(resolve('resources/branding/servers.ico'), join(output, 'NodeTern.ico'))
  for (const [file, xml] of [...brandingFiles(tile), ...layers]) {
    if (!file.startsWith('android/')) continue
    const destination = join(output, 'Android', file.split('/res/')[1])
    await mkdir(resolve(destination, '..'), { recursive: true })
    await writeFile(destination, xml)
  }
  console.log('NodeTern brand kit written to ' + output)
}).then(() => app.exit(0), error => { console.error(error); app.exit(1) })
