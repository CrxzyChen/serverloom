package dev.serverloom.android

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import mobilecore.Link

private const val MAX_ITEMS = 100
private const val MAX_DEPTH = 8
private const val MAX_TOTAL = 512L * 1024 * 1024

internal data class TransferItem(
    val relative: String,
    val directory: Boolean,
    val bytes: Long = 0,
    val uri: Uri? = null,
    val digest: String = "",
    val revision: String = "",
) {
    val base get() = relative.substringBeforeLast('/', "")
    val name get() = relative.substringAfterLast('/')
    fun remotePath(dir: String) = dir.trimEnd('/') + "/" + relative
}

internal data class TransferPlan(
    val host: Binding,
    val dir: String,
    val items: List<TransferItem>,
    val destination: Uri? = null,
    val destinationName: String = "",
    val id: String = newId(),
) {
    val download get() = destination != null
    val size get() = items.sumOf { it.bytes }

    init {
        require(dir.startsWith('/') && items.isNotEmpty()) { "没有可传输的文件" }
        require(dir == "/" || dir.drop(1).split('/').all(::validComponent)) { "目录路径无效" }
        require(!download || destination?.scheme == "content") { "请选择本机文档目录" }
        val index = mutableMapOf<String, TransferItem>()
        for (item in items) {
            checkItem(item, index.size)
            require(item.remotePath(dir).toByteArray().size <= 4096) { "路径过长" }
            require(index.put(item.relative, item) == null &&
                (item.base.isEmpty() || index[item.base]?.directory == true)) { "存在重名或缺少上级目录" }
            if (download) require(item.revision.isNotEmpty()) { "远端版本信息缺失" }
            else if (!item.directory) require(item.uri?.scheme == "content" && item.digest.length == 64)
        }
        require(size <= MAX_TOTAL) { "本批次不能超过 512 MiB" }
    }
}

private fun validComponent(name: String): Boolean =
    name.isNotBlank() && name == name.trim() && name !in setOf(".", "..") &&
        name.toByteArray().size <= 255 && '/' !in name && '\\' !in name && visibleText(name, false)

private fun checkItem(item: TransferItem, count: Int) {
    require(count < MAX_ITEMS) { "一个批次最多 100 项，包含目录" }
    val parts = item.relative.split('/')
    require(parts.size <= MAX_DEPTH && parts.all(::validComponent)) { "名称无效或层级超过 8 层" }
    require(item.bytes in 0..UPLOAD_LIMIT && (!item.directory || item.bytes == 0L)) {
        "单个文件上限 256 MiB"
    }
}

internal fun Context.treeDocument(uri: Uri): Uri {
    require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) { "请选择系统文档目录" }
    return DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
}

internal fun Context.documentName(uri: Uri): String {
    val columns = arrayOf(Document.COLUMN_DISPLAY_NAME)
    return contentResolver.query(uri, columns, null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }?.takeIf(::validComponent) ?: error("无法核对文档名称")
}

// Build a finite, explicit manifest before seeking approval. Never walk a
// different tree at execution time or silently include a newly created file.
internal suspend fun uploadPlan(
    context: Context, host: Host, dir: String, selected: List<Uri>, folder: Boolean,
): TransferPlan = withContext(Dispatchers.IO) {
    require(selected.size in 1..MAX_ITEMS) { "请选择 1–100 个文档" }
    val out = mutableListOf<TransferItem>()
    val visited = mutableSetOf<Uri>()
    var total = 0L
    suspend fun visit(uri: Uri, base: String, isDirectory: Boolean) {
        ensureActive()
        check(uri.scheme == "content" && visited.add(uri)) { "来源重复或无效" }
        val path = base + context.documentName(uri)
        val item = TransferItem(path, isDirectory)
        checkItem(item, out.size)
        if (!isDirectory) {
            val source = sourceDigest(context, uri)
            total += source.size
            require(total <= MAX_TOTAL) { "本批次不能超过 512 MiB" }
            out += item.copy(bytes = source.size, uri = uri, digest = source.digest)
            return
        }
        out += item
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            uri, DocumentsContract.getDocumentId(uri),
        )
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
        val rows = mutableListOf<Pair<Uri, Boolean>>()
        checkNotNull(context.contentResolver.query(children, columns, null, null, null)) {
            "无法读取所选目录"
        }.use { cursor ->
            while (cursor.moveToNext()) {
                ensureActive()
                require(out.size + rows.size < MAX_ITEMS) { "目录超过 100 项" }
                val child = DocumentsContract.buildDocumentUriUsingTree(uri, cursor.getString(0))
                rows += child to (cursor.getString(1) == Document.MIME_TYPE_DIR)
            }
            check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) { "目录尚未完整载入" }
        }
        for ((child, childDir) in rows) visit(child, "$path/", childDir)
    }
    if (folder) visit(context.treeDocument(selected.single()), "", true)
    else for (uri in selected) visit(uri, "", false)
    TransferPlan(host.binding(), dir, out.toList())
}

internal suspend fun downloadPlan(
    context: Context, host: Host, dir: String, selected: Entry, tree: Uri, link: Link,
): TransferPlan = withContext(Dispatchers.IO) {
    val destination = context.treeDocument(tree)
    val label = context.documentName(destination)
    val out = mutableListOf<TransferItem>()
    suspend fun visit(entry: Entry, base: String) {
        ensureActive()
        require(entry.kind in setOf("file", "dir") && validComponent(entry.name)) {
            "目录内含链接、特殊文件或不可用名称，请改选普通文件"
        }
        val directory = entry.kind == "dir"
        val row = TransferItem(base + entry.name, directory, if (directory) 0 else entry.size,
            revision = entry.revision)
        checkItem(row, out.size)
        out += row
        if (!directory) return
        val path = row.remotePath(dir)
        val folder = link.io {
            verifyDirectory(path, row.revision)
            Folder.read(list(path))
        }
        require(folder.path == path && folder.total == folder.rows.size && out.size + folder.total <= MAX_ITEMS) {
            "目录变化、路径不一致或超过 100 项"
        }
        for (child in folder.rows) visit(child, row.relative + "/")
    }
    visit(selected, "")
    TransferPlan(host.binding(), dir, out.toList(), destination, label)
}
