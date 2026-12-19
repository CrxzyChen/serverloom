package dev.serverloom.android

import android.database.MatrixCursor
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File

/** A private, opt-in emulator fixture for the real DocumentsContract APIs. */
class TestTreeProvider : DocumentsProvider() {
    override fun onCreate() = true

    private val root get() = File(checkNotNull(context).cacheDir, "synthetic-trees").canonicalFile

    private fun file(id: String): File {
        check(Binder.getCallingUid() == Process.myUid() && BuildConfig.DEBUG)
        val file = File(root, id)
        check(id.isNotBlank() && !id.startsWith('/') && file.canonicalFile == file.absoluteFile &&
            file.toPath().startsWith(root.toPath()) && file != root)
        return file
    }

    override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: emptyArray())

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        file(documentId).toPath().startsWith(file(parentDocumentId).toPath())

    private fun cursor(projection: Array<out String>?, entries: List<File>): MatrixCursor {
        val columns = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID)
        return MatrixCursor(columns).apply {
            for (item in entries) {
                check(item.exists())
                addRow(columns.map {
                    when (it) {
                        Document.COLUMN_DISPLAY_NAME -> item.name
                        Document.COLUMN_DOCUMENT_ID -> item.relativeTo(root).path
                        Document.COLUMN_SIZE -> item.length()
                        Document.COLUMN_MIME_TYPE -> if (item.isDirectory) Document.MIME_TYPE_DIR
                            else "application/octet-stream"
                        else -> null
                    }
                })
            }
        }
    }

    override fun queryDocument(id: String, projection: Array<out String>?) =
        cursor(projection, listOf(file(id)))

    override fun queryChildDocuments(id: String, projection: Array<out String>?, order: String?) =
        cursor(projection, checkNotNull(file(id).listFiles()).sortedBy { it.name })

    override fun createDocument(parent: String, mimeType: String, displayName: String): String {
        check('/' !in displayName)
        val id = "$parent/$displayName"
        val target = file(id)
        check(if (mimeType == Document.MIME_TYPE_DIR) target.mkdir() else target.createNewFile())
        return id
    }

    override fun openDocument(id: String, mode: String, signal: CancellationSignal?) =
        ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode))
}
