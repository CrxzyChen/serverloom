package dev.serverloom.android

import android.content.Context
import android.net.Uri
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val UPLOAD_LIMIT = 256L * 1024 * 1024

internal fun ByteArray.hexString() = joinToString("") { "%02x".format(it) }

internal fun bodyDigest(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).hexString()

internal data class UploadSource(val size: Long, val digest: String)

internal suspend fun sourceDigest(context: Context, uri: Uri): UploadSource =
    withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "请选择本机文档" }
        val sum = MessageDigest.getInstance("SHA-256")
        var size = 0L
        checkNotNull(context.contentResolver.openInputStream(uri)) { "无法读取本机来源" }.use {
            val buffer = ByteArray(65536)
            while (true) {
                ensureActive()
                val n = it.read(buffer)
                if (n == -1) break
                require(n > 0 && size + n <= UPLOAD_LIMIT) { "文件读取中断或超过 256 MiB" }
                sum.update(buffer, 0, n)
                size += n
            }
        }
        UploadSource(size, sum.digest().hexString())
    }

internal fun InputStream.readPrefix(length: Long): String {
    require(length in 0..UPLOAD_LIMIT)
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var remaining = length
    while (remaining > 0) {
        val n = read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
        require(n > 0) { "来源提前结束，未续传" }
        hash.update(buffer, 0, n)
        remaining -= n
    }
    return hash.digest().hexString()
}

internal data class DownloadMark(val revision: String, val document: String, val received: Long = 0)

// Persist no document URI, plaintext, credentials or automatic retry. A new
// user selection, a live binding and a fresh comparison are required to resume.
internal data class FileReceipt(
    val token: String,
    val host: Binding,
    val dir: String,
    val name: String,
    val size: Long,
    val expected: String,
    val before: String = "",
    val recycleRevision: String = "",
    val at: Long = nowSeconds(),
    val download: DownloadMark? = null,
) {
    val recycle get() = recycleRevision.isNotEmpty()
    val target get() = dir.trimEnd('/') + "/" + name
    val hidden get() = ".serverloom-" + token + if (recycle) ".recycle" else ".part"
    val backup get() = ".serverloom-$token.bak"

    fun json() = obj(
        "token" to token, "host" to host.id, "revision" to host.revision,
        "dir" to dir, "name" to name, "size" to size, "expected" to expected,
        "before" to before, "recycleRevision" to recycleRevision, "at" to at,
    ).apply {
        download?.let { put("download", obj("revision" to it.revision, "document" to it.document,
            "received" to it.received)) }
    }

    companion object {
        fun read(o: JSONObject) = FileReceipt(
            o.getString("token"), Binding(o.getString("host"), o.getString("revision")),
            o.getString("dir"), o.getString("name"), o.getLong("size"),
            o.getString("expected"), o.getString("before"), o.getString("recycleRevision"),
            o.getLong("at"),
            o.optJSONObject("download")?.let {
                DownloadMark(it.getString("revision"), it.getString("document"), it.getLong("received"))
            },
        )
    }
}

internal data class WriteReview(
    val target: String,
    val part: String,
    val backup: String,
    val recycled: String,
    val partSize: Long,
    val revision: String,
) {
    fun resumable(receipt: FileReceipt) =
        receipt.download == null && !receipt.recycle && receipt.before.isEmpty() && target == "absent" &&
            part in setOf("matches", "different") && partSize in 0..receipt.size &&
            revision.isNotEmpty()

    val restorable get() = target == "absent" && recycled == "matches"

    companion object {
        fun read(o: JSONObject) = WriteReview(
            o.getString("target"), o.optString("part"), o.optString("backup"),
            o.optString("recycled"), o.optLong("partSize", -1), o.optString("partRevision"),
        )
    }
}

internal suspend fun FileChange.receipt(context: Context, token: String): FileReceipt? {
    if (!editing && kind != FileAction.Upload) return null
    val source =
        if (kind == FileAction.Upload) sourceDigest(context, checkNotNull(uri))
        else UploadSource(bytes, bodyDigest(content))
    check(bytes == -1L || source.size == bytes) { "来源长度已变，请重新选择" }
    return FileReceipt(
        token, host, dir, name, source.size, source.digest,
        if (kind == FileAction.Edit) bodyDigest(before) else "",
    )
}

internal const val JOURNAL = "file-receipts"

internal class FileJournal(context: Context) {
    private val vault = Vault(context.applicationContext, JOURNAL)

    companion object {
        private val mutex = Mutex()
    }

    private fun read(): List<FileReceipt> {
        val book = vault.load() ?: return emptyList()
        require(book.getInt("schema") == 1)
        return book.getJSONArray("entries").mapObjects(FileReceipt::read)
    }

    suspend fun list(host: Binding): List<FileReceipt> =
        withContext(Dispatchers.IO) { mutex.withLock { read().filter { it.host == host } } }

    suspend fun update(row: FileReceipt, add: Boolean, previous: FileReceipt? = null): List<FileReceipt> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val all = read()
                val next = if (previous != null) {
                    check(add && previous in all && previous.token == row.token && previous.host == row.host &&
                        previous.download != null && row.download != null) { "下载记录已变化" }
                    all.map { if (it == previous) row else it }
                } else if (add) {
                    check(all.none { it.token == row.token } && all.count { it.host == row.host } < 128) {
                        "本机核对记录已达上限，请先核对已有操作"
                    }
                    listOf(row) + all
                } else all.filterNot { it == row }
                vault.save(obj("schema" to 1, "entries" to JSONArray(next.map { it.json() })))
                next.filter { it.host == row.host }
            }
        }
}
