package dev.serverloom.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import mobilecore.Link
import mobilecore.Mobilecore

internal data class TransferStatus(
    val id: String,
    val target: Binding,
    val count: Int,
    val size: Long,
    val transferred: Long = 0,
    val completed: Int = 0,
    val current: String = "",
    val note: String = "",
    val active: Boolean = true,
)

// A one-shot, explicitly reviewed manifest stays in this process. The
// service intent contains no paths, URIs, server addresses or credentials.
internal object Transfers {
    var status by mutableStateOf<TransferStatus?>(null)
        private set
    private var pending: TransferPlan? = null
    private var job: Job? = null
    private var cancelled: String? = null

    @Synchronized
    fun start(ctx: Context, plan: TransferPlan) {
        check(status?.active != true) { "已有批次在传输" }
        pending = plan
        status = TransferStatus(plan.id, plan.host, plan.items.size, plan.size)
        try {
            ctx.startForegroundService(Intent(ctx, TransferService::class.java).putExtra("id", plan.id))
        } catch (e: Exception) {
            finish(plan.id, "系统未能启动传输，请回到前台重试")
        }
    }

    @Synchronized
    fun take(id: String): TransferPlan? {
        val plan = pending?.takeIf { it.id == id } ?: return null
        pending = null
        return plan
    }

    @Synchronized
    fun attach(id: String, task: Job) {
        if (status?.id != id || status?.active != true || cancelled == id) task.cancel()
        else job = task
    }

    @Synchronized
    fun progress(id: String, done: Int, path: String, bytes: Long) {
        val current = status?.takeIf { it.id == id && it.active } ?: return
        status = current.copy(completed = done, current = path, transferred = bytes.coerceIn(0, current.size))
    }

    @Synchronized
    fun finish(id: String, note: String) {
        val current = status?.takeIf { it.id == id } ?: return
        pending = null
        job = null
        cancelled = null
        status = current.copy(active = false, note = note)
    }

    @Synchronized
    fun stop(id: String) {
        if (status?.id != id || status?.active != true) return
        // Keep the request until the service has entered the foreground.
        // Android still requires promotion if Stop was tapped immediately.
        cancelled = id
        job?.cancel()
    }

    @Synchronized
    fun invalidate(inventory: Inventory) {
        val current = status ?: return
        if (current.target.find(inventory.hosts) != null) return
        if (current.active) stop(current.id) else status = null
    }
}

class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeId: String? = null
    private var lastStart = 0
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(id: String, done: Int, total: Int): android.app.Notification {
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, TransferService::class.java).setAction("cancel")
                .setIdentifier(id).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val progress = Transfers.status?.takeIf { it.id == id && it.size > 0 }
        val percent = progress?.let { (it.transferred * 100 / it.size).toInt() }
        return NotificationCompat.Builder(this, "nodetern-transfers")
            .setSmallIcon(R.drawable.ic_event)
            .setContentTitle("NodeTern · 文件传输")
            .setContentText("完成 $done / $total 项" + (percent?.let { " · $it%" } ?: ""))
            .setProgress(if (percent != null) 100 else total, percent ?: done, false)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .addAction(0, "停止传输", stop)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val id = intent?.getStringExtra("id").orEmpty()
        if (intent?.action == "cancel") {
            Transfers.stop(id)
            if (activeId == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val plan = Transfers.take(id)
        if (plan == null && activeId != null) return START_NOT_STICKY
        try {
            manager.createNotificationChannel(NotificationChannel("nodetern-transfers", "文件传输", NotificationManager.IMPORTANCE_LOW))
            startForeground(1050, notification(id, 0, plan?.items?.size ?: 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: Exception) {
            Transfers.finish(id, "系统未允许后台传输，请在前台重试")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (plan == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        activeId = id
        val work = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runBatch(plan)
                Transfers.finish(id, "全部传输完成，请刷新目录核对")
            } catch (e: CancellationException) {
                Transfers.finish(id, "传输已中断，已完成项保留。请核对暂存文件或本机下载。")
                throw e
            } catch (e: Exception) {
                Transfers.finish(id, "已停止，后续项未执行。" + e.present())
            }
        }
        work.invokeOnCompletion {
            android.os.Handler(mainLooper).post {
                if (activeId == id) {
                    if (Transfers.status?.active == true) Transfers.finish(id, "传输已停止，请核对结果")
                    activeId = null
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(lastStart)
                }
            }
        }
        Transfers.attach(id, work)
        work.start()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        activeId?.let { Transfers.stop(it) }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun connect(target: Binding): Link {
        val h = Patrol.transferTarget(this, target)
        val client = Mobilecore.newLink(h.target().toString())
        try {
            client.io {
                val raw = Vault(applicationContext, "inventory").openIdentity(h)
                try { connect(raw, "") } finally { raw.fill(0) }
            }
            check(Patrol.transferTarget(this, target).sameAccess(h)) { "连接已变化" }
            return client
        } catch (e: Throwable) {
            client.close()
            throw e
        }
    }

    private suspend fun runBatch(plan: TransferPlan) {
        val dirs = mutableMapOf<String, Uri>()
        plan.destination?.let { dirs[""] = it }
        val journal = FileJournal(this)
        var total = 0L
        var uiAt = 0L
        var noticeAt = 0L
        fun report(done: Int, path: String, bytes: Long, boundary: Boolean = false) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (boundary || now - uiAt >= 100) {
                Transfers.progress(plan.id, done, path, bytes)
                uiAt = now
            }
            if (now - noticeAt >= 1000 && manager.areNotificationsEnabled()) {
                noticeAt = now
                try {
                    manager.notify(1050, notification(plan.id, done, plan.items.size))
                } catch (_: SecurityException) { /* progress remains visible in the file browser */ }
            }
        }
        for ((index, item) in plan.items.withIndex()) {
            currentCoroutineContext().ensureActive()
            report(index, item.relative, total, true)
            val bytes: (Long) -> Unit = { report(index, item.relative, total + it) }
            val client = connect(plan.host)
            try {
                if (plan.download) {
                    val parent = checkNotNull(dirs[item.base])
                    client.io {
                        val remote = item.remotePath(plan.dir)
                        if (item.directory) verifyDirectory(remote, item.revision)
                        else try {
                            check(fileOpen(remote, item.revision, 0) == item.bytes) { "远端文件已变化" }
                        } finally { fileClose() }
                    }
                    currentCoroutineContext().ensureActive()
                    val created = createTarget(parent, item)
                    if (item.directory) dirs[item.relative] = created
                    else {
                        val dir = item.remotePath(plan.dir).substringBeforeLast('/').ifEmpty { "/" }
                        val row = downloadReceipt(plan.host, dir, item, created)
                        client.downloadTo(this, created, row, resume = false, progress = bytes)
                    }
                } else {
                    val dir = if (item.base.isEmpty()) plan.dir else plan.dir.trimEnd('/') + "/" + item.base
                    if (item.directory) client.io { createDirectory(dir, item.name) }
                    else {
                        val edit = FileChange(FileAction.Upload, plan.host, dir, name = item.name,
                            uri = item.uri, sourceSize = item.bytes)
                        val receipt = FileReceipt(newId(), plan.host, dir, item.name, item.bytes, item.digest)
                        check(sourceDigest(this, checkNotNull(item.uri)) == UploadSource(item.bytes, item.digest)) {
                            "来源已变化，请重新预览"
                        }
                        journal.update(receipt, true)
                        client.applyChange(this, edit, receipt.token, receipt, showProgress = bytes)
                        journal.update(receipt, false)
                    }
                }
            } finally {
                client.close()
            }
            total += item.bytes
            report(index + 1, "", total, true)
        }
    }

    private fun createTarget(parent: Uri, item: TransferItem): Uri {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        val names = arrayOf(Document.COLUMN_DISPLAY_NAME)
        checkNotNull(contentResolver.query(children, names, null, null, null)) { "无法检查本机目录" }.use {
            while (it.moveToNext()) check(!item.name.equals(it.getString(0), true)) { "本机同名条目已存在" }
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) { "目标目录尚未载入" }
        }
        val type = if (item.directory) Document.MIME_TYPE_DIR else "application/octet-stream"
        val uri = checkNotNull(DocumentsContract.createDocument(contentResolver, parent, type, item.name)) {
            "无法创建本机文档"
        }
        check(uri.authority == parent.authority && documentName(uri) == item.name) { "本机目标名称已变化" }
        return uri
    }

}
