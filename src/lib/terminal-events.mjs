// SSH can produce data before the main process returns the session id.
// Only buffer this open request. Never let payload pressure evict failure or close signals.
export function openingBuffer(requestId, limit = 1024 * 1024) {
  const encoder = new TextEncoder()
  let bytes = 0, first = 0, truncated = false, error, closed
  const packets = []
  return {
    requestId,
    push(p) {
      if (p.requestId !== requestId) return
      if (p.type === 'error') error = p
      if (p.type === 'closed') closed = p
      if (p.type !== 'data' || !p.data) return
      const size = encoder.encode(p.data).length
      if (size > limit) { truncated = true; return }
      while (bytes + size > limit && first < packets.length) {
        bytes -= packets[first].size
        packets[first++] = null
        truncated = true
      }
      if (first > 128) { packets.splice(0, first); first = 0 }
      const previous = packets.at(-1)
      if (previous && previous.id === p.id && previous.size + size <= 16384) {
        previous.data += p.data
        previous.size += size
      } else packets.push({ id:p.id, data:p.data, size })
      bytes += size
    },
    take(id) {
      return { data: packets.slice(first).filter(p => p.id === id).map(p => p.data).join(''),
        error: error?.id === id ? error.message : '', closed:closed?.id === id, truncated }
    }
  }
}
