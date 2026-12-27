// The app tile also carries the paths for the transparent and monochrome marks.
const master = 'src/assets/servers-logo.svg'
const compact = 'src/assets/servers-logo-small.svg'
const sizes = [16, 20, 24, 28, 32, 40, 48, 64, 96, 128, 256]

function artwork(svg) {
  // Keep the original 128-unit wordmark and notification coordinates.
  if (!svg.includes('viewBox="0 0 512 512"')) throw new Error('Expected a 512-unit Veil master')
  const path = id => {
    const d = svg.match(new RegExp('<path id="' + id + '" d="([MLCQZ0-9. ]+)"'))?.[1]
    if (!d) throw new Error('Missing logo path: ' + id)
    return d.replace(/[\d.]+/g, n => String(Number(n) / 4))
  }
  return {
    background: '#0B1321',
    wing: { color: '#32E2C6', d: path('tern') },
    tail: { color: '#60B3FF', d: path('tail') },
    silhouette: path('monochrome')
  }
}

function mark({ wing, tail }, mono) {
  return `<svg xmlns="http://www.w3.org/2000/svg" width="104" height="88" viewBox="12 20 104 88">
  <title>NodeTern · 巡燕</title>
  <path fill="${mono || wing.color}" d="${wing.d}"/>
${mono ? '' : `  <path fill="${tail.color}" d="${tail.d}"/>\n`}</svg>
`
}

function vector({ wing, tail, silhouette }, size, scale, mono = false) {
  return `<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="${size}dp" android:height="${size}dp"
    android:viewportWidth="128" android:viewportHeight="128">
    <group android:pivotX="64" android:pivotY="64" android:scaleX="${scale}" android:scaleY="${scale}">
        <path android:fillColor="${mono ? '#FFFFFF' : wing.color}" android:pathData="${mono ? silhouette : wing.d}"/>
${mono ? '' : `        <path android:fillColor="${tail.color}" android:pathData="${tail.d}"/>\n`}    </group>
</vector>
`
}

function launcher() {
  return `<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/nodetern_background"/>
    <foreground android:drawable="@drawable/ic_nodetern_foreground"/>
    <monochrome android:drawable="@drawable/ic_nodetern_mono"/>
</adaptive-icon>
`
}

function brandingFiles(svg) {
  const icon = artwork(svg)
  const res = 'android/app/src/main/res'
  // The full-bleed glass and unmasked bird are independent day/night
  // artwork. The system masks the 108dp canvas and tints the silhouette.
  return new Map([
    ['resources/branding/servers.svg', svg.replaceAll('\r\n', '\n')],
    ['src/assets/nodetern-mark.svg', mark(icon)],
    [`${res}/values/brand.xml`, `<resources>\n    <item name="nodetern_background" type="drawable">@drawable/veil_glass</item>\n</resources>\n`],
    [`${res}/drawable/ic_loom.xml`, vector(icon, 40, 1.24)],
    [`${res}/drawable/ic_event.xml`, vector(icon, 24, 1.12, true)],
    [`${res}/drawable/ic_nodetern_foreground.xml`, `<inset xmlns:android="http://schemas.android.com/apk/res/android"
    android:drawable="@drawable/veil_tern" android:inset="20%"/>
`],
    [`${res}/drawable/ic_nodetern_mono.xml`, vector(icon, 108, 0.58, true)],
    [`${res}/mipmap-anydpi/ic_launcher.xml`, launcher()],
    [`${res}/mipmap-anydpi-v33/ic_launcher.xml`, launcher()]
  ])
}

module.exports = { master, compact, sizes, artwork, mark, brandingFiles }
