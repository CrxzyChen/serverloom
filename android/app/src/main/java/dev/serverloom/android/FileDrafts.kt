package dev.serverloom.android

import android.content.Context
import androidx.compose.runtime.*
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal const val FILE_DRAFTS = "file-drafts"
private const val LIMIT_DRAFTS = 32
private const val LIMIT_BYTES = 2 * 1024 * 1024

// Include both the server revision and the exact bytes presented for editing.
// Two writes within the same SFTP timestamp tick can have identical metadata.
private fun FileChange.baseHash(): String =
    if (kind != FileAction.Edit) ""
    else MessageDigest.getInstance("SHA-256").digest(before.toByteArray()).b64()

internal enum class DraftMatch {
    Restore,
    Changed,
    Applied,
    Unrelated,
}

internal data class LocalDraft(
    val id: String,
    val target: Binding,
    val label: String,
    val dir: String,
    val name: String,
    val revision: String,
    val baseline: String,
    val body: String,
    val at: Long,
    val version: String = newId(),
) {
    val path
        get() = dir.trimEnd('/') + "/" + name

    val size
        get() = body.toByteArray().size

    fun matches(edit: FileChange): Boolean =
        edit.host == target &&
            edit.dir == dir &&
            when (edit.kind) {
                FileAction.Edit -> name == edit.name && edit.original?.name == name
                FileAction.Create ->
                    baseline.isEmpty() && (edit.name.isEmpty() || edit.name == name)
                else -> false
            }

    fun compare(edit: FileChange): DraftMatch =
        when {
            !matches(edit) -> DraftMatch.Unrelated
            edit.kind == FileAction.Create -> DraftMatch.Restore
            edit.before == body -> DraftMatch.Applied
            edit.original?.revision != revision || baseline != edit.baseHash() -> DraftMatch.Changed
            else -> DraftMatch.Restore
        }

    // Never apply stored connection parameters, file handles or write tokens.
    // A stale baseline may be recovered only into a new non-overwriting file.
    fun populate(edit: FileChange): FileChange? {
        if (edit.content != edit.before) return null
        return when (compare(edit)) {
            DraftMatch.Restore -> edit.copy(name = name, content = body)
            DraftMatch.Changed ->
                FileChange(
                    FileAction.Create,
                    edit.host,
                    edit.dir,
                    name = "$name.recovered",
                    content = body,
                )
            else -> null
        }
    }

    fun json() =
        JSONObject()
            .put("id", id)
            .put("server", target.id)
            .put("connection", target.revision)
            .put("label", label)
            .put("dir", dir)
            .put("name", name)
            .put("revision", revision)
            .put("base", baseline)
            .put("body", body.toByteArray().b64())
            .put("at", at)
            .put("version", version)

    companion object {
        fun capture(id: String, label: String, edit: FileChange): LocalDraft {
            require(edit.editing && edit.issue() == null && edit.content != edit.before)
            return LocalDraft(
                id,
                edit.host,
                label,
                edit.dir,
                edit.name,
                edit.original?.revision.orEmpty(),
                edit.baseHash(),
                edit.content,
                nowSeconds(),
            )
        }

        fun read(o: JSONObject) =
            LocalDraft(
                    o.getString("id"),
                    Binding(o.getString("server"), o.getString("connection")),
                    o.getString("label"),
                    o.getString("dir"),
                    o.getString("name"),
                    o.getString("revision"),
                    o.getString("base"),
                    o.getString("body").un64().decodeToString(throwOnInvalidSequence = true),
                    o.getLong("at"),
                    o.getString("version"),
                )
                .also {
                    require(
                        it.id.isNotBlank() &&
                            it.version.isNotBlank() &&
                            it.size <= MAX_EDIT_BYTES &&
                            it.dir.startsWith("/") &&
                            it.name.isNotBlank() &&
                            '/' !in it.name &&
                            '\u0000' !in it.body
                    )
                }
    }
}

// A single transactional document, independent of the inventory and Codex
// history. Refuse new drafts when full, never evict a user's other edits.
internal class DraftStore(context: Context) {
    private val vault = Vault(context.applicationContext, FILE_DRAFTS)

    companion object {
        private val gate = Mutex()
    }

    private fun read(): List<LocalDraft> {
        val document = vault.load() ?: return emptyList()
        require(document.getInt("schema") == 1)
        val rows = document.getJSONArray("drafts")
        require(rows.length() <= LIMIT_DRAFTS)
        return List(rows.length()) { LocalDraft.read(rows.getJSONObject(it)) }
            .also {
                require(
                    it.distinctBy { row -> row.id }.size == it.size &&
                        it.sumOf(LocalDraft::size) <= LIMIT_BYTES
                )
            }
    }

    private fun save(rows: List<LocalDraft>) {
        check(rows.size <= LIMIT_DRAFTS && rows.sumOf(LocalDraft::size) <= LIMIT_BYTES) {
            "本机草稿已满，请在设置中管理草稿"
        }
        vault.save(
            JSONObject().put("schema", 1).put("drafts", JSONArray(rows.map(LocalDraft::json)))
        )
    }

    suspend fun list() = gate.withLock { withContext(Dispatchers.IO) { read() } }

    suspend fun put(id: String, label: String, edit: FileChange) = gate.withLock {
        withContext(Dispatchers.IO) {
            val draft = LocalDraft.capture(id, label, edit)
            val previous = read()
            check(previous.none { it.id == id && it.target != edit.host }) { "连接已变化，草稿未更新" }
            save(listOf(draft) + previous.filterNot { it.id == id })
        }
    }

    suspend fun remove(id: String, version: String? = null) = gate.withLock {
        withContext(Dispatchers.IO) {
            val previous = read()
            val old = previous.singleOrNull { it.id == id } ?: return@withContext
            check(version == null || old.version == version) { "草稿已变化，请刷新后重试" }
            save(previous.filterNot { it.id == id })
        }
    }
}

// Main-thread session. Only a copy explicitly requested by the user can
// reach disk. A closed session's asynchronous completion cannot update a
// later editor. Store operations run in submission order across instances.
internal class DraftSession(context: Context, private val scope: CoroutineScope) {
    val store = DraftStore(context)
    var enabled by mutableStateOf(false)
        private set

    var saved by mutableStateOf(false)
        private set

    var note by mutableStateOf("")
        private set

    private var label = ""
    private var id = ""
    private var queued: FileChange? = null
    private var work: Job? = null
    private var ticket = 0L

    fun enable(host: Host, edit: FileChange, restored: LocalDraft? = null) {
        check(host.binding() == edit.host && edit.editing && !enabled)
        if (restored != null) check(restored.matches(edit) && edit.content == restored.body)
        label = host.name
        id = restored?.id ?: newId()
        enabled = true
        if (restored != null) {
            saved = true
            note = "已载入本机草稿 · 尚未写入远端"
        } else revise(edit)
    }

    fun revise(edit: FileChange) {
        if (!enabled) return
        work?.cancel()
        ticket++
        saved = false
        queued = null
        if (edit.content == edit.before) {
            note = "内容有修改时才会保存，已有副本保留"
            return
        }
        if (edit.issue() != null) {
            note = "名称或内容无效，本机副本未更新"
            return
        }
        note = "等待加密…"
        queued = edit
        work = scope.launch {
            delay(400)
            submit()
        }
    }

    private fun submit() {
        val snapshot = queued ?: return
        queued = null
        val token = ++ticket
        val owner = id
        val name = label
        note = "正在加密…"
        // No delay once submitted. Even when the view closes, finish the
        // transaction already in flight before processing a later removal.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                store.put(owner, name, snapshot)
                if (ticket == token) {
                    saved = true
                    note = "本机已加密 · ${snapshot.bytes.sizeLabel()}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ticket == token) note = "本机草稿未更新 · ${e.present()}"
            }
        }
    }

    fun flush() {
        work?.cancel()
        work = null
        if (enabled && queued != null) submit()
    }

    fun detach(keep: Boolean = true): String? {
        if (keep) flush() else work?.cancel()
        ticket++
        val owner = id.takeIf { enabled }
        work = null
        queued = null
        enabled = false
        saved = false
        note = ""
        label = ""
        id = ""
        return owner
    }

    fun disable() {
        val owner = detach(false) ?: return
        val token = ticket
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                store.remove(owner)
                if (ticket == token) note = "已停止本机保存"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == token) note = "未能移除副本，请到设置中核对"
            }
        }
    }
}
