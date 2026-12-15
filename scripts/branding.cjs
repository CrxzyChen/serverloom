// The two paths in this SVG master also define all native Android icons.
const master = 'src/assets/servers-logo.svg'
const sizes = [16, 20, 24, 28, 32, 40, 48, 64, 96, 128, 256]

function artwork(svg) {
  const background = svg.match(/<rect [^>]*fill="(#[A-F0-9]{6})"/)?.[1]
  const shapes = [...svg.matchAll(/<path id="(\w+)" fill="(#[A-F0-9]{6})" d="([MLCQZ0-9. ]+)"\/>/g)]
  if (!background || shapes.map(m => m[1]).join(',') !== 'tern,tail' || !svg.includes('viewBox="0 0 128 128"')) {
    throw new Error('The logo master needs a 128-unit tile with tern and tail paths')
  }
  const [wing, tail] = shapes.map(m => ({ color: m[2], d: m[3] }))
  return { background, wing, tail }
}

function mark({ wing, tail }, mono) {
  return `<svg xmlns="http://www.w3.org/2000/svg" width="104" height="88" viewBox="12 20 104 88">
  <title>NodeTern · 巡燕</title>
  <path fill="${mono || wing.color}" d="${wing.d}"/>
${mono ? '' : `  <path fill="${tail.color}" d="${tail.d}"/>\n`}</svg>
`
}

function vector({ wing, tail }, size, scale, mono = false) {
  return `<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="${size}dp" android:height="${size}dp"
    android:viewportWidth="128" android:viewportHeight="128">
    <group android:pivotX="64" android:pivotY="64" android:scaleX="${scale}" android:scaleY="${scale}">
        <path android:fillColor="${mono ? '#FFFFFF' : wing.color}" android:pathData="${wing.d}"/>
${mono ? '' : `        <path android:fillColor="${tail.color}" android:pathData="${tail.d}"/>\n`}    </group>
</vector>
`
}

function launcher() {
  return `<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/nodetern_background"/>
    <foreground android:drawable="@drawable/ic_nodetern_foreground"/>
    <monochrome android:drawable="@drawable/ic_nodetern_mono"/>
</adaptive-icon>
`
}

function brandingFiles(svg) {
  const icon = artwork(svg)
  const res = 'android/app/src/main/res'
  // On the 108dp adaptive layer the farthest wing tip is 32.3dp from the center.
  return new Map([
    ['resources/branding/servers.svg', svg.replaceAll('\r\n', '\n')],
    ['src/assets/nodetern-mark.svg', mark(icon)],
    [`${res}/values/brand.xml`, `<resources>\n    <color name="nodetern_background">${icon.background}</color>\n</resources>\n`],
    [`${res}/drawable/ic_loom.xml`, vector(icon, 40, 1.24)],
    [`${res}/drawable/ic_event.xml`, vector(icon, 24, 1.2, true)],
    [`${res}/drawable/ic_nodetern_foreground.xml`, vector(icon, 108, 0.62)],
    [`${res}/drawable/ic_nodetern_mono.xml`, vector(icon, 108, 0.62, true)],
    [`${res}/mipmap-anydpi/ic_launcher.xml`, launcher()],
    [`${res}/mipmap-anydpi-v33/ic_launcher.xml`, launcher()]
  ])
}

module.exports = { master, sizes, artwork, mark, brandingFiles }
