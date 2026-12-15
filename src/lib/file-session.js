import { shallowRef } from 'vue'

// Remote copy/cut never replaces the system clipboard. Only another pane with
// the same server ID and connection version may use these paths.
export const fileClipboard = shallowRef(null)

export function canPasteFiles(server) {
  const clip=fileClipboard.value
  return !!clip && !!server.connectionVersion && clip.id===server.id && clip.version===server.connectionVersion
}
export function permissionText(mode) {
  const digits = mode.slice(-3)
  if (!/^[0-7]{3}$/.test(digits)) return '—'
  return [...digits].map(n=>[4,2,1].map((bit,i)=>(Number(n)&bit)?'rwx'[i]:'-').join('')).join('')
}
