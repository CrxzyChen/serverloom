package dev.serverloom.android

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal data class Exchange(val prompt: String, val answer: String, val receipt: String = "", val origin: String = "") {
    fun json() = obj("prompt" to prompt, "answer" to answer, "receipt" to receipt, "origin" to origin)
}

internal data class Discussion(
    val id: String = newId(),
    val targets: DiagnosticTargets = DiagnosticTargets(),
    val options: AssistantOptions = AssistantOptions(),
    val turns: List<Exchange> = emptyList(),
    val at: Long = nowSeconds(),
    val limits: DiagnosticLimits = DiagnosticLimits(),
) {
    val title
        get() = turns.firstOrNull()?.prompt?.lineSequence()?.firstOrNull()?.take(48).orEmpty()

    fun append(prompt: String, answer: String, receipt: String = "", origin: String = ""): Discussion {
        val recent = (turns + Exchange(prompt, answer, receipt, origin)).takeLast(20)
        var size = 0
        val keep =
            recent
                .asReversed()
                .takeWhile {
                    size += it.prompt.length + it.answer.length
                    size <= 96_000 || it === recent.last()
                }
                .asReversed()
        return copy(turns = keep, at = nowSeconds())
    }

    fun json() =
        obj(
            "id" to id,
            "at" to at,
            "mode" to targets.access.name,
            "targets" to
                JSONArray(targets.targets.map { obj("id" to it.id, "revision" to it.revision) }),
            "model" to options.model,
            "plan" to options.plan,
            "thinking" to options.effort,
            "priority" to options.fast,
            "ordinary" to options.ordinary,
            "calls" to limits.calls, "toolSeconds" to limits.toolSeconds,
            "decisionSeconds" to limits.approvalSeconds, "allowWait" to limits.allowWait,
            "turns" to JSONArray(turns.map { it.json() }),
        )

    companion object {
        fun read(o: JSONObject): Discussion {
            val targets =
                o.getJSONArray("targets").mapObjects {
                    Binding(it.getString("id"), it.getString("revision"))
                }
            return Discussion(
                o.getString("id"),
                DiagnosticTargets(targets, Access.valueOf(o.getString("mode"))),
                AssistantOptions(o.getString("model"), o.getBoolean("plan"),
                    o.optString("thinking"), o.optBoolean("priority"), o.optString("ordinary")),
                o.getJSONArray("turns").mapObjects {
                    Exchange(it.getString("prompt"), it.getString("answer"), it.optString("receipt"), it.optString("origin"))
                },
                o.getLong("at"),
                DiagnosticLimits(o.optInt("calls", 24), o.optInt("toolSeconds", 30),
                    o.optInt("decisionSeconds", 120), o.optBoolean("allowWait")),
            )
        }
    }
}

internal data class Decision(
    val at: Long,
    val target: Binding,
    val action: String,
    val outcome: String,
    val digest: String,
) {
    fun json() =
        obj(
            "at" to at,
            "id" to target.id,
            "revision" to target.revision,
            "action" to action,
            "outcome" to outcome,
            "digest" to digest,
        )

    companion object {
        fun of(target: Host, action: String, outcome: String, body: String): Decision {
            val sha = MessageDigest.getInstance("SHA-256").digest(body.toByteArray())
            return Decision(
                nowSeconds(),
                target.binding(),
                action,
                outcome,
                sha.joinToString("") { "%02x".format(it) },
            )
        }

        fun read(o: JSONObject) =
            Decision(
                o.getLong("at"),
                Binding(o.getString("id"), o.getString("revision")),
                o.getString("action"),
                o.getString("outcome"),
                o.getString("digest"),
            )
    }
}

internal data class AssistantBook(
    val history: List<Discussion> = emptyList(),
    val audit: List<Decision> = emptyList(),
    val options: AssistantOptions = AssistantOptions(),
) {
    fun save(chat: Discussion): AssistantBook {
        var size = 0
        val recent =
            (listOf(chat) + history.filter { it.id != chat.id }).take(30).takeWhile { c ->
                size += c.turns.sumOf { it.prompt.length + it.answer.length }
                size <= 600_000
            }
        return copy(history = recent, options = chat.options)
    }

    fun log(decision: Decision) = copy(audit = (listOf(decision) + audit).take(200))

    fun json() =
        obj(
            "schema" to 1,
            "history" to JSONArray(history.map { it.json() }),
            "audit" to JSONArray(audit.map { it.json() }),
            "model" to options.model,
            "plan" to options.plan,
            "thinking" to options.effort,
            "priority" to options.fast,
            "ordinary" to options.ordinary,
        )

    companion object {
        fun read(o: JSONObject?): AssistantBook {
            if (o == null) return AssistantBook()
            require(o.getInt("schema") == 1)
            return AssistantBook(
                o.getJSONArray("history").mapObjects(Discussion::read),
                o.getJSONArray("audit").mapObjects(Decision::read),
                AssistantOptions(o.optString("model"), o.optBoolean("plan"),
                    o.optString("thinking"), o.optBoolean("priority"), o.optString("ordinary")),
            )
        }
    }
}
