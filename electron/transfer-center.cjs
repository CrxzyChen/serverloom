const { randomUUID } = require('node:crypto')
const { requireUploadSupport } = require('./file-transfer.cjs')

// Transfer records and path grants are process-local. Nothing starts on app launch.
// A resumed job must open the exact connection version that granted the original paths.
class TransferCenter {
  constructor(jobs, notify) {
    this.jobs=jobs
    this.notify=notify
    this.rows=[]
    this.revision=0
    this.connecting=new Map()
  }
  snapshot() {
    const now=Date.now()
    for (const row of this.rows) if (row.expires<=now) row.retryItems=null
    return {revision:this.revision,reviews:this.jobs.workbench.reviews?.list()||[],items:this.rows.map(({retryItems,version,retryToken,reopening,results,errors,warnings,...publicView})=>({
      ...publicView, results:results.slice(0,100), errors:errors.slice(0,20), warnings:warnings.slice(0,20),
      needsReview:retryItems?.some(i=>i.point?.review&&!this.jobs.workbench.reviews?.canRetry(i.point.review))||false,
      canRetry:!!(version && retryItems?.length && !reopening), retryCount:retryItems?.length||0, reopening:!!reopening
    }))}
  }
  publish() {
    this.revision++
    this.notify?.(this.snapshot())
  }
  begin(job,items) {
    const {id,session,upload}=job
    const row=job.row={
      key:randomUUID(),id,upload,name:session.server?.name||'服务器',serverId:session.server?.id,
      version:session.version, state:'running',index:1,count:0,total:items.length,at:Date.now(),
      bytes:items[0].point?.offset||0,size:items[0].size||0,path:items[0].remote,
      detached:!!job.detached, errors:[], warnings:[], results:[]
    }
    this.rows.unshift(row)
    this.rows=this.rows.filter((entry,index)=>index<40 || ['running','paused','cancelling'].includes(entry.state) || entry.reopening)
    this.publish()
  }
  consume(token) {
    if (!token) return
    const row=this.rows.find(item=>item.retryToken===token)
    if (row) {row.retryItems=null;row.resumed=true;this.publish()}
  }
  progress(job,info) {
    if (!job.row) return
    Object.assign(job.row,info)
    // Send only the changed fields on the hot path, not up to 4,000 old results.
    this.revision++
    this.notify?.({revision:this.revision,progress:{key:job.row.key,...info}})
  }
  invalidate(current) {
    let changed=false
    for (const row of this.rows) {
      if (!row.retryItems?.length || current(row.serverId,row.version)) continue
      row.retryItems=null
      row.warnings.push('连接配置已变化，此重试记录已失效。')
      this.connecting.get(row.key)?.abort()
      if (this.jobs.retries.get(row.id)?.token===row.retryToken) this.jobs.retries.delete(row.id)
      changed=true
    }
    if (changed) this.publish()
  }
  finish(job,result,failed) {
    if (!job.row) return
    const {count,completed,canceled,errors,warnings,retry,results}=result
    for (const item of failed) item.choice=randomUUID()
    Object.assign(job.row,{
      count, state:completed?'completed':canceled?'cancelled':'failed',errors,warnings,results,
      expires:Date.now()+600000, retryItems:failed, retryToken:retry,
      checkpoint:failed.reduce((sum,item)=>sum+(item.point?.stage?item.point.offset:0),0)
    })
    this.publish()
  }
  wait(job) {
    if (!job.pause) return
    return job.pause
  }
  wake(job) {
    job.resume?.()
    job.pause=job.resume=null
  }
  choices(key) {
    const row=this.rows.find(item=>item.key===key)
    if (!row?.version || !row.retryItems?.length || row.reopening || row.expires<=Date.now()) throw new Error('重试已失效')
    return row.retryItems.map(item=>({id:item.choice,path:item.remote,directory:!!item.directory}))
  }
  selection(row,choices) {
    if (choices===undefined) return row.retryItems
    if (!Array.isArray(choices) || !choices.length || choices.length>1000) throw new Error('请选择未完成项')
    const selected=new Set(choices)
    const items=row.retryItems.filter(item=>selected.has(item.choice))
    if (items.length!==choices.length) throw new Error('所选未完成项已变化，请重新选择')
    for (const dir of row.retryItems) {
      if (!dir.directory || selected.has(dir.choice)) continue
      if (items.some(item=>item.remote.startsWith(dir.remote+'/'))) throw new Error('请同时选中未完成的父目录 '+dir.remote)
    }
    return items
  }
  requireReviewed(items) {
    if(items.some(i=>i.point?.review&&!this.jobs.workbench.reviews?.canRetry(i.point.review)))
      throw new Error('提交结果不确定、同名目标已存在或源文件已变化，请先核对结果或重新选择文件')
  }
  abortConnections() {
    for (const controller of this.connecting.values()) controller.abort(new Error('已取消传输重连'))
  }
  async control(key,action,choices) {
    const row=this.rows.find(item=>item.key===key)
    if (!row) throw new Error('传输记录已过期')
    const jobs=this.jobs
    const job=jobs.active.get(row.id)
    if (action==='cancel' && row.reopening) {
      this.connecting.get(key)?.abort(new Error('已取消传输重连'))
      return
    }
    if (action==='retry') {
      if (!row.retryItems?.length || !row.version || row.expires<=Date.now() || row.reopening ||
          (row.retryToken && job?.retry===row.retryToken))
        throw new Error('重试已失效，请重新选择文件')
      const items=this.selection(row,choices)
      this.requireReviewed(items)
      const controller=new AbortController(), {signal}=controller
      this.connecting.set(key,controller)
      row.reopening=true
      this.publish()
      let connected
      try {
        connected=await jobs.workbench.open(row.serverId,'files',80,24,true,row.version,{signal})
        signal.throwIfAborted()
        if (connected.server?.id!==row.serverId || connected.server?.connectionVersion!==row.version)
          throw new Error('服务器连接已变化，请重新选择')
        await jobs.workbench.verifyTarget(connected.id)
        signal.throwIfAborted()
        if (row.upload) requireUploadSupport(jobs.workbench.get(connected.id,'files').sftp)
        if (!row.retryItems?.length || row.expires<=Date.now()) throw new Error('重试已失效')
        const previous=jobs.retries.get(row.id)
        if (previous?.token===row.retryToken) jobs.retries.delete(row.id)
        row.retryToken=null
        row.retried=true
        const started=new Set(items)
        row.retryItems=row.retryItems.filter(item=>!started.has(item))
        row.checkpoint=row.retryItems.reduce((sum,item)=>sum+(item.point?.stage?item.point.offset:0),0)
        row.resumed=!row.retryItems.length
        this.connecting.delete(key)
        row.reopening=false
        await jobs.start({id:connected.id,upload:row.upload},items)
      } catch(error) {
        if (!signal.aborted) throw error
      } finally {
        if (connected) jobs.workbench.close(connected.id)
        if (this.connecting.get(key)===controller) {
          this.connecting.delete(key)
          row.reopening=false
          this.publish()
        }
      }
      return
    }
    if (job?.row!==row || !['running','paused'].includes(row.state)) throw new Error('任务已结束或状态已变化')
    if (action==='cancel') return jobs.cancel(row.id)
    if (action==='pause' && !job.pause) {
      job.pause=new Promise(resolve=>{job.resume=resolve})
      row.state='paused'
    } else if (action==='resume' && job.pause) {
      this.wake(job)
      row.state='running'
    } else throw new Error('当前不能执行此操作')
    this.publish()
  }
}
module.exports={TransferCenter}
