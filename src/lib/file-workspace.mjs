export const parentOf = path => path.replace(/\/[^/]+\/?$/, '') || '/'
export const joinFile = (directory, name) => (directory === '/' ? '/' : directory + '/') + name

export function fileDestination(directory, input, move) {
  if (!input || /[\x00-\x1f\x7f]/.test(input)) throw new Error('请输入有效名称')
  const absolute = move && input.startsWith('/')
  if (!absolute && input.includes('/')) throw new Error('名称不能包含斜杠，跨目录移动请填写绝对路径')
  const path = absolute ? input : joinFile(directory, input)
  if (path.length > 4096 || path.slice(1).split('/').some(s => !s || s === '.' || s === '..')) throw new Error('请输入不含空段、. 或 .. 的完整路径')
  return path
}

export function cdDraft(path) {
  if (typeof path !== 'string' || !path.startsWith('/') || /[\x00-\x1f\x7f-\x9f]/.test(path)) throw new Error('此目录不能直接填入终端')
  return "cd -- '" + path.replaceAll("'", "'\\''") + "'"
}

// Keep a bounded preview even if a whole 256 KiB document consists of newlines.
export function changedRegion(local, remote) {
  const a = local.split(/\r\n?|\n/), b = remote.split(/\r\n?|\n/)
  let start = 0, ends = 0
  while (start < a.length && start < b.length && a[start] === b[start]) start++
  while (ends < Math.min(a.length, b.length) - start && a[a.length - ends - 1] === b[b.length - ends - 1]) ends++
  const region = lines => {
    const count = lines.length - start - ends
    return { count, lines: lines.slice(start, start + Math.min(count, 80)) }
  }
  return { start: start + 1, local: region(a), remote: region(b), endingsOnly: start === a.length && start === b.length && local !== remote }
}
