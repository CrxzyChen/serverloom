package dev.serverloom.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mobilecore.Link

internal const val MAX_EDIT_BYTES = 256 * 1024

// A literal replacement must never allocate a multi-megabyte intermediate
// string, even when a very short needle matches the entire document.
internal fun replaceLiteral(body: String, needle: String, replacement: String): String? {
    if (needle.isEmpty() || body.length > MAX_EDIT_BYTES || replacement.length > MAX_EDIT_BYTES)
        return null
    val result = StringBuilder()
    var start = 0
    while (start < body.length) {
        val pos = body.indexOf(needle, start)
        if (pos < 0) {
            result.append(body, start, body.length)
            break
        }
        if (result.length + pos - start + replacement.length > MAX_EDIT_BYTES) return null
        result.append(body, start, pos).append(replacement)
        start = pos + needle.length
    }
    return result.toString().takeIf { it.toByteArray().size <= MAX_EDIT_BYTES }
}

internal enum class FileAction(val title: String) {
    Folder("新建目录"),
    Rename("重命名"),
    Upload("上传文件"),
    Create("新建文本"),
    Edit("编辑文本"),
}

internal data class FileChange(
    val kind: FileAction,
    val host: Binding,
    val dir: String,
    val original: Entry? = null,
    val before: String = "",
    val uri: Uri? = null,
    val sourceName: String = "",
    val sourceSize: Long = -1,
    val name: String = original?.name ?: sourceName,
    val content: String = before,
) {
    val target
        get() = dir.trimEnd('/') + "/" + name

    val editing
        get() = kind == FileAction.Create || kind == FileAction.Edit

    val bytes
        get() = if (kind == FileAction.Upload) sourceSize else content.toByteArray().size.toLong()

    fun issue(): String? {
        if (
            name.isBlank() ||
                name != name.trim() ||
                name in setOf(".", "..") ||
                name.toByteArray().size > 255 ||
                name.contains('/') ||
                name.contains('\\') ||
                !visibleText(name, false)
        )
            return "输入一个有效名称，最多 255 字节，不含路径、控制字符及首尾空格"
        if (kind == FileAction.Edit && (name != original?.name || content == before))
            return "文件内容还没有改动"
        if (kind == FileAction.Rename && name == original?.name) return "请输入新的名称"
        if (
            editing &&
                (bytes > MAX_EDIT_BYTES ||
                    content.contains('\u0000') ||
                    !content.toByteArray().decodeToString().equals(content))
        )
            return "仅支持不超过 256 KiB 的 UTF-8 纯文本"
        if (kind == FileAction.Upload && (uri?.scheme != "content" || bytes !in -1..UPLOAD_LIMIT))
            return "请用系统选择器选取不超过 256 MiB 的文件"
        return null
    }
}

internal suspend fun pickedUpload(context: Context, h: Host, dir: String, uri: Uri): FileChange =
    withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "请通过文档选择器选取文件" }
        var name = ""
        var size = -1L
        context.contentResolver
            .query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )
            ?.use {
                if (it.moveToFirst()) {
                    val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = it.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) name = it.getString(nameIndex).orEmpty().take(250)
                    if (sizeIndex >= 0 && !it.isNull(sizeIndex))
                        size = it.getLong(sizeIndex).coerceAtLeast(-1L)
                }
            }
        FileChange(
            FileAction.Upload,
            h.binding(),
            dir,
            uri = uri,
            sourceName = name,
            sourceSize = size,
        )
    }

internal suspend fun Link.applyChange(
    app: Context,
    edit: FileChange,
    token: String,
    receipt: FileReceipt?,
    resume: WriteReview? = null,
    showProgress: (Long) -> Unit,
): String {
    check(edit.issue() == null)
    return io {
        when (edit.kind) {
            FileAction.Folder -> {
                createDirectory(edit.dir, edit.name)
                "已创建目录 · ${edit.name}"
            }
            FileAction.Rename -> {
                val old = checkNotNull(edit.original)
                renameEntry(edit.dir, old.name, old.revision, edit.name)
                "已重命名 · ${edit.name}"
            }
            FileAction.Edit -> {
                val old = checkNotNull(edit.original)
                val backup =
                    saveText(edit.dir, old.name, old.revision, edit.before, edit.content, token)
                "已保存 · 原件保留在 $backup"
            }
            FileAction.Create,
            FileAction.Upload -> {
                val input =
                    edit.uri?.let {
                        checkNotNull(app.contentResolver.openInputStream(it)) { "无法读取本机文件" }
                    } ?: edit.content.byteInputStream()
                input.use {
                    val record = checkNotNull(receipt)
                    check(record.host == edit.host && record.name == edit.name &&
                        record.dir == edit.dir && token == record.token && !record.recycle && record.download == null)
                    var sent = 0L
                    if (resume != null) {
                        check(resume.resumable(record))
                        sent = resume.partSize
                        val prefix = it.readPrefix(sent)
                        uploadResume(edit.dir, edit.name, token, record.size, sent, resume.revision, prefix)
                        showProgress(sent)
                    } else uploadStart(edit.dir, edit.name, token, record.size)
                    var last = 0L
                    val block = ByteArray(65536)
                    while (true) {
                        val n = it.read(block)
                        if (n < 0) break
                        require(n > 0) { "读取文件中断" }
                        uploadWrite(if (n == block.size) block else block.copyOf(n))
                        sent += n
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - last >= 120) {
                            showProgress(sent)
                            last = now
                        }
                    }
                    showProgress(sent)
                    val digest = uploadCommit(record.expected)
                    "已完成 · ${edit.name} · ${sent.sizeLabel()}\nSHA-256 已核对 · ${digest.take(12)}…"
                }
            }
        }
    }
}
