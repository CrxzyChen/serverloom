// Run with npm run brand:render. Chromium rasterizes the same source used by the UI.
const { app, BrowserWindow } = require('electron')
const { readFile, writeFile, mkdir } = require('node:fs/promises')
const { resolve, dirname } = require('node:path')
const { master, compact, brandingFiles, sizes } = require('./branding.cjs')
app.commandLine.appendSwitch('force-device-scale-factor', '1')

function ico(images) {
  const header = Buffer.alloc(6 + 16 * sizes.length)
  header.writeUInt16LE(1, 2)
  header.writeUInt16LE(sizes.length, 4)
  let offset = header.length
  sizes.forEach((size, i) => {
    const pos = 6 + 16 * i
    header[pos] = header[pos + 1] = size === 256 ? 0 : size
    header.writeUInt16LE(1, pos + 4)
    header.writeUInt16LE(32, pos + 6)
    header.writeUInt32LE(images[i].length, pos + 8)
    header.writeUInt32LE(offset, pos + 12)
    offset += images[i].length
  })
  return Buffer.concat([header, ...images])
}

app.whenReady().then(async () => {
  let window
  try {
    const svg = await readFile(resolve(master), 'utf8')
    const files = brandingFiles(svg)
    const small = await readFile(resolve(compact), 'utf8')
    const size = 1024
    window = new BrowserWindow({
      width: size, height: size, useContentSize: true, show: false, transparent: true, frame: false,
      webPreferences: { sandbox: true, contextIsolation: true, backgroundThrottling: false }
    })
    async function raster(source) {
      const html = `<style>body{margin:0}svg{display:block;width:100vw;height:100vh}</style>${source}`
      await window.loadURL('data:text/html;charset=utf-8,' + encodeURIComponent(html))
      await window.webContents.executeJavaScript('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))')
      const image = await window.webContents.capturePage({ x: 0, y: 0, width: size, height: size })
      if (image.getSize().width !== size) throw new Error('Incorrect logo scale')
      return image
    }
    const fullTile = await raster(svg)
    const smallTile = await raster(small)
    const png = width => (width <= 32 ? smallTile : fullTile).resize({ width, height: width, quality: 'best' }).toPNG()
    files.set('resources/branding/servers.png', png(512))
    files.set('resources/branding/servers.ico', ico(sizes.map(png)))
    for (const [file, content] of files) {
      await mkdir(dirname(resolve(file)), { recursive: true })
      await writeFile(resolve(file), content)
    }
    console.log('NodeTern · Generated desktop, Android and notification icons')
  } catch (error) { console.error(error); process.exitCode = 1 }
  finally { window?.destroy(); app.quit() }
})
