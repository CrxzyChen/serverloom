package dev.serverloom.android

import android.content.Context
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal const val OPERATION_VAULT = "diagnostic-operations"

internal fun stableDigest(vararg fields: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes = field.toByteArray()
        hash.update(bytes.size.toString().toByteArray())
        hash.update(':'.code.toByte())
        hash.update(bytes)
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

internal enum class Dispatch(val text: String) {
    Refused("已拒绝操作"),
    Approved("已批准，尚未发出"),
    Pending("远端结果待核实"),
    Completed("已收到执行回执"),
    Nonzero("已收到非零退出码"),
    Read("已读取"),
    Failed("未完成读取或未发出命令"),
    Checked("已人工核实执行"),
    NotRun("已人工核实未执行"),
}

internal enum class DecisionBy(val label: String) {
    Unknown("未记录"), User("逐次确认"), Task("本轮委托"), Host("宿主"),
}

internal enum class Disclosure(val text: String) {
    None("无回传授权"), Declined("已拒绝回传"), Allowed("已批准回传"), Draft("仅转入本机草稿"),
}

// No command, output, hostname, username, credential, review ticket or model text is stored.
internal data class OperationNote(
    val at: Long,
    val goal: String,
    val operation: String,
    val actor: String,
    val resource: String,
    val target: Binding,
    val endpoint: String,
    val tool: String,
    val title: String,
    val digest: String,
    val status: Dispatch,
    val disclosure: Disclosure = Disclosure.None,
    val checkedAt: Long = 0,
    val synchronizedReceipt: Boolean = false,
    val admittedBy: DecisionBy = DecisionBy.Unknown,
    val sentBy: DecisionBy = DecisionBy.Unknown,
    val attemptDigest: String = "",
) {
    val uncertain get() = status == Dispatch.Pending
    val needsInspection get() = tool == COMMAND_TOOL && !synchronizedReceipt &&
        status !in setOf(Dispatch.Refused, Dispatch.Pending, Dispatch.Read)
    val executed get() = when (status) {
        Dispatch.Checked, Dispatch.Completed, Dispatch.Nonzero -> true
        Dispatch.NotRun, Dispatch.Failed -> false
        else -> error("尚无确定的执行结果")
    }
    fun blocks(host: Host) = uncertain &&
        (target.id == host.id || endpoint == stableDigest(*host.endpoint.toTypedArray()))

    fun json() = obj(
        "at" to at, "goal" to goal, "operation" to operation, "actor" to actor,
        "resource" to resource, "id" to target.id, "revision" to target.revision,
        "endpoint" to endpoint, "tool" to tool, "title" to title, "digest" to digest,
        "admittedBy" to admittedBy.name, "sentBy" to sentBy.name, "attempt" to attemptDigest,
        "status" to status.name, "disclosure" to disclosure.name, "checkedAt" to checkedAt, "synchronized" to synchronizedReceipt,
    )

    companion object {
        fun read(o: JSONObject) = OperationNote(
            o.getLong("at"), o.getString("goal"), o.getString("operation"), o.getString("actor"),
            o.getString("resource"), Binding(o.getString("id"), o.getString("revision")),
            o.getString("endpoint"), o.getString("tool"), o.getString("title"), o.getString("digest"),
            Dispatch.valueOf(o.getString("status")), Disclosure.valueOf(o.getString("disclosure")),
            o.getLong("checkedAt"), o.optBoolean("synchronized"),
            DecisionBy.valueOf(o.optString("admittedBy", "Unknown")),
            DecisionBy.valueOf(o.optString("sentBy", "Unknown")), o.optString("attempt"),
        )
    }
}

internal fun List<OperationNote>.record(next: OperationNote): List<OperationNote> {
    val prior = firstOrNull { it.operation == next.operation }
    if (prior == null) {
        require(next.status in setOf(Dispatch.Approved, Dispatch.Refused))
        if (next.tool == COMMAND_TOOL && next.status == Dispatch.Approved) {
            check(none {
                it.uncertain && (it.target.id == next.target.id || it.endpoint == next.endpoint)
            }) { "此主机有未核实的命令，请先打开操作记录" }
        }
    } else {
        check(prior.copy(status = next.status, disclosure = next.disclosure,
            checkedAt = next.checkedAt, sentBy = next.sentBy) == next)
        if (next.sentBy != prior.sentBy) {
            check(prior.sentBy == DecisionBy.Unknown && next.disclosure == Disclosure.Allowed &&
                prior.disclosure in setOf(Disclosure.None, Disclosure.Allowed) &&
                prior.status in setOf(Dispatch.Read, Dispatch.Completed, Dispatch.Nonzero))
        }
        if (prior.status != next.status) {
            check(when (prior.status) {
                Dispatch.Approved ->
                    next.status == Dispatch.Failed ||
                        next.status == (if (next.tool == COMMAND_TOOL) Dispatch.Pending else Dispatch.Read)
                Dispatch.Pending -> next.status in setOf(
                    Dispatch.Completed, Dispatch.Nonzero, Dispatch.Checked, Dispatch.NotRun)
                else -> false
            }) { "操作已经核实，不能重复提交" }
            if (next.status == Dispatch.Pending) {
                check(none { it.uncertain &&
                    (it.target.id == next.target.id || it.endpoint == next.endpoint) }) {
                    "上次执行结果待核实，已阻止发送"
                }
            }
        }
        if (prior.disclosure != next.disclosure)
            check(prior.disclosure == Disclosure.None &&
                prior.status in setOf(Dispatch.Read, Dispatch.Completed, Dispatch.Nonzero))
    }
    val all = listOf(next) + filterNot { it.operation == next.operation }
    // Keep the only evidence for both an unknown result and a known result that CMR may
    // still require before switching. Only settled entries count towards the history limit.
    var done = 0
    return all.filter { it.uncertain || it.needsInspection || ++done <= 200 }
}

/** One serialized read-modify-write for every local decision, across all screens and accounts. */
internal class OperationJournal(context: Context) {
    private val store = Vault(context.applicationContext, OPERATION_VAULT)
    private val registrations = Vault(context.applicationContext, "diagnostic-goals")

    // A registration can correlate a receipt with a conversation, never restore authority.
    fun begin(
        id: String, discussion: String, request: String, account: String, resource: String,
        revision: String, grantDigest: String, calls: Int, characters: Int, tokens: Int, millis: Long,
    ) = synchronized(gate) {
        val recent = registrations.load()?.getJSONArray("goals")?.mapObjects { it }.orEmpty()
        check(recent.none { it.getString("id") == id || it.getString("request") == request })
        val item = obj("id" to id, "discussion" to discussion, "request" to request,
            "account" to account, "resource" to resource, "revision" to revision,
            "grantDigest" to grantDigest, "at" to nowSeconds(), "calls" to calls,
            "characters" to characters, "tokens" to tokens, "millis" to millis)
        registrations.save(obj("goals" to JSONArray(listOf(item) + recent.take(199))))
    }

    private fun read(): List<OperationNote> {
        val book = store.load() ?: return emptyList()
        require(book.getInt("schema") == 1)
        return book.getJSONArray("operations").mapObjects(OperationNote::read)
    }

    private fun write(next: List<OperationNote>) {
        store.save(obj("schema" to 1, "operations" to JSONArray(next.map { it.json() })))
    }

    fun list() = synchronized(gate) { read() }

    fun register(note: OperationNote) = synchronized(gate) {
        val prior = read()
        check(prior.none { it.operation == note.operation }) { "此操作已处理" }
        write(prior.record(note))
    }

    fun update(operation: String, change: (OperationNote) -> OperationNote) = synchronized(gate) {
        val all = read()
        val prior = all.single { it.operation == operation }
        val next = change(prior)
        check(next.operation == operation)
        write(all.record(next))
    }

    // Only a new conversation without a live worker can close an unused approval. A worker
    // racing this transaction cannot mark it Pending after Failed and cannot send the command.
    fun closeUnusedApproval(note: OperationNote): OperationNote? = synchronized(gate) {
        val all = read()
        if (note !in all || note.status != Dispatch.Approved) return@synchronized null
        val closed = note.copy(status = Dispatch.Failed)
        write(all.record(closed))
        closed
    }

    fun acknowledge(ids: Set<String>) {
        if (ids.isEmpty()) return
        synchronized(gate) {
            val all = read()
            val next = all.map {
                if (it.operation in ids && it.needsInspection && it.status != Dispatch.Approved)
                    it.copy(synchronizedReceipt = true)
                else it
            }
            if (next != all) write(next)
        }
    }

    companion object { private val gate = Any() }
}
