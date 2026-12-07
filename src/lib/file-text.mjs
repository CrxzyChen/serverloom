export const textareaText = text => text.replace(/\r\n?/g, '\n')

// Textareas expose LF even when the remote file uses CRLF, CR, or a mixture.
export function applyTextareaInput(raw, next, defaultEnding) {
  const endings = raw.match(/\r\n|[\r\n]/g) || []
  if (endings.every(ending => ending === defaultEnding)) return next.replaceAll('\n', defaultEnding)

  const previous = textareaText(raw)
  let start = 0, oldEnd = previous.length, newEnd = next.length
  while (start < oldEnd && start < newEnd && previous[start] === next[start]) start++
  while (oldEnd > start && newEnd > start && previous[oldEnd - 1] === next[newEnd - 1]) {
    oldEnd--
    newEnd--
  }
  let index = 0
  const preserve = part => part.replaceAll('\n', () => endings[index++])
  const prefix = preserve(next.slice(0, start))
  const oldBreaks = previous.slice(start, oldEnd).match(/\n/g) || []
  const endIndex = index + oldBreaks.length
  const insertEnding = endings[index] || endings[index - 1] || defaultEnding
  const middle = next.slice(start, newEnd).replaceAll('\n', () => index < endIndex ? endings[index++] : insertEnding)
  index = endIndex
  return prefix + middle + preserve(next.slice(newEnd))
}
