package dev.serverloom.android

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

// Each round has its own ephemeral thread. Only the visible local transcript
// is restored. An approval can never survive a new round or a process restart.
internal class AssistantTurn(
    private val core: CodexRuntime,
    private val chat: Discussion,
    val prompt: String,
    private val tools: AssistantTools,
    private val allowed: () -> Boolean,
    private val review: suspend (Consent) -> String?,
    private val stream: (String) -> Unit,
    private val progress: (String) -> Unit,
    private val usage: (Long) -> Unit,
) {
    private var threadId = ""
    private var turnId = ""
    private val queue = Channel<JSONObject>(256)
    private val serial = Mutex()
    private val calls = mutableSetOf<String>()
    private val visible = linkedMapOf<String, String>()
    private var complete = false

    fun push(message: JSONObject): Boolean {
        val params = message.optJSONObject("params") ?: return false
        if (threadId.isEmpty() || params.optString("threadId") != threadId) return false
        if (queue.trySend(message).isFailure) queue.close(IllegalStateException("对话事件积压，已停止本轮"))
        return true
    }

    fun disconnect() {
        queue.close(IllegalStateException("Codex 已断开"))
    }

    private fun checkScope() {
        check(allowed() && !complete) { "目标或会话已变化，请重新选择" }
    }

    suspend fun run(): String {
        try {
            checkScope()
            val started =
                core.request(
                    "thread/start",
                    chat.targets.threadParams(core.workspace.absolutePath, chat.options),
                )
            threadId = checkedThread(started)
            checkScope()
            if (chat.turns.isNotEmpty()) {
                core.request(
                    "thread/inject_items",
                    obj("threadId" to threadId, "items" to chat.contextItems()),
                )
            }
            checkScope()
            progress("等待 Codex 回复")
            val turn =
                core
                    .request("turn/start", chat.options.turnParams(threadId, prompt))
                    .getJSONObject("turn")
            turnId = turn.getString("id")
            check(turnId.isNotBlank())
            return withTimeoutOrNull(600_000) { consume() } ?: error("本轮已超过 10 分钟，请核对执行情况")
        } finally {
            queue.close()
            if (threadId.isNotBlank() && core.alive)
                withContext(NonCancellable) {
                    if (!complete && turnId.isNotEmpty())
                        runCatching {
                            core.request(
                                "turn/interrupt",
                                obj("threadId" to threadId, "turnId" to turnId),
                                3000,
                            )
                        }
                    runCatching {
                        core.request("thread/unsubscribe", obj("threadId" to threadId), 3000)
                    }
                }
        }
    }

    private suspend fun consume(): String = coroutineScope {
        val requests = mutableMapOf<String, Job>()
        try {
            while (true) {
                val message = queue.receive()
                checkScope()
                val method = message.getString("method")
                val p = message.getJSONObject("params")
                if (message.has("id")) {
                    val id = message.get("id")
                    val key = id.toString()
                    check(requests.size < 48 && !requests.containsKey(key)) { "本轮工具请求过多或重复" }
                    requests[key] = launch {
                        serial.withLock {
                            checkScope()
                            val response =
                                when {
                                    p.optString("turnId") != turnId -> null
                                    method == "item/tool/call" -> {
                                        val callId = p.optString("callId")
                                        if (
                                            callId.isEmpty() ||
                                                !calls.add(callId) ||
                                                calls.size > 24 ||
                                                !(p.isNull("namespace") ||
                                                    p.optString("namespace") == "functions")
                                        ) {
                                            toolAnswer(false, "请求重复、超限或来源不符")
                                        } else tools.handle(p)
                                    }
                                    method == "item/tool/requestUserInput" -> answerQuestions(p)
                                    method in
                                        listOf(
                                            "item/commandExecution/requestApproval",
                                            "item/fileChange/requestApproval",
                                        ) -> obj("decision" to "decline")
                                    else -> null
                                }
                            ensureActive()
                            checkScope()
                            core.reply(id, response)
                            progress("等待 Codex 回复")
                        }
                    }
                    continue
                }
                if (method == "serverRequest/resolved") {
                    requests.remove(p.optString("requestId"))?.cancel()
                    continue
                }
                if (p.has("turnId") && p.optString("turnId") != turnId) continue
                when (method) {
                    "item/agentMessage/delta",
                    "item/plan/delta" -> {
                        val key = p.getString("itemId")
                        show(key, visible[key].orEmpty() + p.getString("delta"))
                    }
                    "item/completed" -> {
                        val item = p.getJSONObject("item")
                        if (item.optString("type") in listOf("agentMessage", "plan"))
                            show(item.getString("id"), item.optString("text"))
                    }
                    "thread/tokenUsage/updated" ->
                        p.optJSONObject("tokenUsage")?.optJSONObject("last")?.let {
                            usage(it.optLong("totalTokens"))
                        }
                    "turn/completed" -> {
                        val result = p.getJSONObject("turn")
                        if (result.optString("id") != turnId) continue
                        complete = true
                        when (result.getString("status")) {
                            "completed" -> break
                            "interrupted" -> error("本轮已停止")
                            else -> error(coreFailure(result.optJSONObject("error")))
                        }
                    }
                }
            }
            val answer = visible.values.joinToString("\n\n").trim()
            check(answer.isNotEmpty()) { "本轮没有文本回复，请查看操作记录" }
            answer
        } finally {
            requests.values.forEach { it.cancel() }
        }
    }

    private fun show(id: String, text: String) {
        if (text.isBlank() && id !in visible) return
        visible[id] = text
        check(visible.size <= 96 && visible.values.sumOf { it.length } <= 64000) {
            "回复超过显示上限，已停止本轮"
        }
        stream(visible.values.joinToString("\n\n"))
    }

    private suspend fun answerQuestions(p: JSONObject): JSONObject {
        val answers = JSONObject()
        val questions = p.getJSONArray("questions")
        if (questions.length() !in 1..5) return obj("answers" to answers)
        for (index in 0 until questions.length()) {
            val q = questions.getJSONObject(index)
            if (q.optBoolean("isSecret")) continue
            val choices = q.optJSONArray("options").mapObjects { it.getString("label") }.take(6)
            val value =
                review(
                    Consent(
                        ConsentKind.Question,
                        "Codex 需要确认",
                        q.getString("question").take(1400),
                        options = choices,
                    )
                ) ?: break
            answers.put(q.getString("id"), obj("answers" to JSONArray().put(value.take(1500))))
        }
        return obj("answers" to answers)
    }
}
