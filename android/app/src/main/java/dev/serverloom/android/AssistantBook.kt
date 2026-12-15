package dev.serverloom.android

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal data class Exchange(val prompt: String, val answer: String) {
    fun json() = obj("prompt" to prompt, "answer" to answer)
}

internal data class Discussion(
    val id: String = newId(),
    val targets: CoreScope = CoreScope(),
    val options: CoreOptions = CoreOptions(),
    val turns: List<Exchange> = emptyList(),
    val at: Long = nowSeconds(),
) {
    val title
        get() = turns.firstOrNull()?.prompt?.lineSequence()?.firstOrNull()?.take(48).orEmpty()

    fun append(prompt: String, answer: String): Discussion {
        val recent = (turns + Exchange(prompt, answer)).takeLast(20)
        var size = 0
        val keep =
            recent
                .asReversed()
                .takeWhile {
                    size += it.prompt.length + it.answer.length
                    size <= 96_000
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
            "effort" to options.effort,
            "plan" to options.plan,
            "turns" to JSONArray(turns.map { it.json() }),
        )

    // Restore only visible user/assistant text, never tool calls, credentials,
    // system messages, question answers or an earlier approval.
    fun contextItems(): JSONArray =
        JSONArray().apply {
            turns.forEach { turn ->
                put(
                    obj(
                        "type" to "message",
                        "role" to "user",
                        "content" to
                            JSONArray().put(obj("type" to "input_text", "text" to turn.prompt)),
                    )
                )
                put(
                    obj(
                        "type" to "message",
                        "role" to "assistant",
                        "content" to
                            JSONArray().put(obj("type" to "output_text", "text" to turn.answer)),
                    )
                )
            }
        }

    companion object {
        fun read(o: JSONObject): Discussion {
            val targets =
                o.getJSONArray("targets").mapObjects {
                    Binding(it.getString("id"), it.getString("revision"))
                }
            return Discussion(
                o.getString("id"),
                CoreScope(targets, Access.valueOf(o.getString("mode"))),
                CoreOptions(o.getString("model"), o.getString("effort"), o.getBoolean("plan")),
                o.getJSONArray("turns").mapObjects {
                    Exchange(it.getString("prompt"), it.getString("answer"))
                },
                o.getLong("at"),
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
    val options: CoreOptions = CoreOptions(),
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
            "effort" to options.effort,
            "plan" to options.plan,
        )

    companion object {
        fun read(o: JSONObject?): AssistantBook {
            if (o == null) return AssistantBook()
            require(o.getInt("schema") == 1)
            return AssistantBook(
                o.getJSONArray("history").mapObjects(Discussion::read),
                o.getJSONArray("audit").mapObjects(Decision::read),
                CoreOptions(o.optString("model"), o.optString("effort"), o.optBoolean("plan")),
            )
        }
    }
}
