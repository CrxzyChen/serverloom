const { connectionVersion } = require('./store.cjs')

// The server rename already succeeded. Keep locally indexed locations in sync
// without moving any extra files. A file moved alone leaves its backup sibling
// in the old directory. A directory rename carries its hidden children with it.
async function movedHistory(store,session,from,to) {
  if (!store.update) return ''
  const version=session.version ?? connectionVersion(session.server)
  const belongs=row=>row.serverId===session.server.id && row.version===version
  const child=path=>typeof path==='string' && path.startsWith(from+'/')
  const moved=path=>to+path.slice(from.length)
  try {
    await store.update(data=>{
      for (const row of data.fileTrash||[]) {
        if (!belongs(row) || !child(row.path) || !child(row.original)) continue
        row.path=moved(row.path)
        row.original=moved(row.original)
      }
      for (const row of data.fileBackups||[]) {
        if (!belongs(row)) continue
        if (row.path===from || child(row.path)) row.path=moved(row.path)
        if (child(row.backup)) row.backup=moved(row.backup)
      }
    })
    return ''
  } catch {
    return '移动已完成，备份或回收记录未能同步，请核对 '+from+' → '+to
  }
}
module.exports={movedHistory}
