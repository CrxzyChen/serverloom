package dev.serverloom.android

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import java.security.MessageDigest
import kotlinx.coroutines.*
import mobilecore.Link

// Tree grants and individual document grants may use different URI paths for
// the same document. Never persist the URI or a reusable storage permission.
internal fun Context.documentFingerprint(uri: Uri): String {
    require(uri.scheme == "content" && !uri.authority.isNullOrEmpty()) { "请选择系统文档位置" }
    val identity = if (DocumentsContract.isDocumentUri(this, uri))
        uri.authority + "\u0000" + DocumentsContract.getDocumentId(uri) else uri.toString()
    return bodyDigest(identity)
}

internal fun Context.downloadReceipt(host: Binding, dir: String, item: TransferItem, target: Uri) =
    FileReceipt(newId(), host, dir, item.name, item.bytes, bodyDigest(""),
        download = DownloadMark(item.revision, documentFingerprint(target)))

private const val BLOCK = 65536
private const val CHECKPOINT = 4L * 1024 * 1024

// The caller must have opened the remote snapshot at 'start'. Compare the
// entire saved prefix locally and re-read an overlap plus any bytes written
// since the last durable checkpoint. No output handle is opened until then.
private suspend fun Link.checkDownloadPrefix(
    context: Context, uri: Uri, row: FileReceipt, sum: MessageDigest, start: Long,
): Long {
    val checkpoint = checkNotNull(row.download).received
    val input = checkNotNull(context.contentResolver.openFileDescriptor(uri, "r")) { "无法读取中断的下载" }
    return ParcelFileDescriptor.AutoCloseInputStream(input).use { stream ->
        val length = input.statSize
        check(length in checkpoint..row.size) { "本机文件长度已变化，未续传" }
        val block = ByteArray(BLOCK)
        var read = 0L
        val saved = MessageDigest.getInstance("SHA-256")
        for (limit in listOf(start, checkpoint, length)) {
            while (read < limit) {
                currentCoroutineContext().ensureActive()
                val n = stream.read(block, 0, minOf(BLOCK.toLong(), limit - read).toInt())
                check(n > 0) { "本机文件提前结束，未续传" }
                if (read >= start) {
                    val remote = io { fileRead(n.toLong()) }
                    check(remote != null && remote.size == n && remote.indices.all { remote[it] == block[it] }) {
                        "下载内容与远端不符，未续传"
                    }
                }
                sum.update(block, 0, n)
                if (read < checkpoint) saved.update(block, 0, n)
                read += n
            }
        }
        check(saved.digest().hexString() == row.expected && input.statSize == length) {
            "本机文件内容已变，未续传"
        }
        length
    }
}

internal suspend fun Link.downloadTo(
    context: Context, uri: Uri, record: FileReceipt, resume: Boolean, progress: (Long) -> Unit = {},
) = withContext(Dispatchers.IO) {
    try {
        downloadDocument(context, uri, record, resume, progress)
    } finally {
        fileClose()
    }
}

private suspend fun Link.downloadDocument(
    context: Context, uri: Uri, record: FileReceipt, resume: Boolean, progress: (Long) -> Unit,
) {
    val mark = checkNotNull(record.download)
    check(mark.received in 0..record.size && context.documentFingerprint(uri) == mark.document) {
        "请选择上次下载未完成的同一份文档"
    }
    val start = if (resume) maxOf(0L, mark.received - BLOCK) else 0L
    check(io { fileOpen(record.target, mark.revision, start) } == record.size) { "远端版本已变化" }
    val hash = MessageDigest.getInstance("SHA-256")
    var done = if (resume) checkDownloadPrefix(context, uri, record, hash, start) else 0L
    val journal = FileJournal(context)
    var row = record
    var saved = mark.received
    suspend fun checkpoint(digest: String) {
        val updated = record.copy(expected = digest, download = mark.copy(received = done))
        withContext(NonCancellable) {
            journal.update(updated, true, previous = row)
            row = updated
            saved = done
        }
    }
    currentCoroutineContext().ensureActive()
    val mode = if (resume && done > 0 && Build.VERSION.SDK_INT < 30) "wa" else "rw"
    val output = checkNotNull(context.contentResolver.openFileDescriptor(uri, mode)) { "无法写入本机文档" }
    ParcelFileDescriptor.AutoCloseOutputStream(output).use { stream ->
        check(output.statSize == done) { "目标非空、已变化或无法校验，未写入" }
        if (resume && done > 0) {
            val fd = output.fileDescriptor
            if (Build.VERSION.SDK_INT >= 30) {
                val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
                Os.fcntlInt(fd, OsConstants.F_SETFL, flags or OsConstants.O_APPEND)
                check(Os.fcntlInt(fd, OsConstants.F_GETFL, 0) and OsConstants.O_APPEND != 0) {
                    "本机文档不支持追加，未续传"
                }
            }
            check(Os.lseek(fd, 0, OsConstants.SEEK_END) == done) { "本机文档不支持追加，未续传" }
        }
        if (!resume) journal.update(row, true)
        progress(done)
        try {
            while (done < record.size) {
                val chunk = io { fileRead(BLOCK.toLong()) }
                check(chunk != null && chunk.isNotEmpty() && chunk.size <= record.size - done) { "下载长度异常" }
                currentCoroutineContext().ensureActive()
                stream.write(chunk)
                hash.update(chunk)
                done += chunk.size
                progress(done)
                if (done - saved >= CHECKPOINT) {
                    // Some Android digest providers cannot clone. The final
                    // checkpoint is still written on a normal pause or error.
                    val copy = try { hash.clone() as MessageDigest } catch (_: CloneNotSupportedException) { null }
                    if (copy != null) checkpoint(copy.digest().hexString())
                }
            }
            stream.flush()
            io { fileVerify() }
            check(output.statSize == record.size) { "下载长度不一致，请核对本机文件" }
        } finally {
            if (done > saved && output.statSize == done) checkpoint(hash.digest().hexString())
        }
    }
    journal.update(row, false)
}
