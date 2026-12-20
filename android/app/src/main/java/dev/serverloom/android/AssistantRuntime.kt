package dev.serverloom.android

import android.content.Context
import dev.cmr.sdk.Account
import dev.cmr.sdk.Cmr
import dev.cmr.sdk.CmrException
import dev.cmr.sdk.Connection
import dev.cmr.sdk.Goal
import dev.cmr.sdk.Workspace
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

// An in-memory handle for the screen. Only the application owner holds the SDK attempt.
internal class BrowserSignIn

internal data class AssistantIdentity(
    val type: Account.Type,
    val actor: String?,
    val models: List<String>,
) {
    val label get() = when (type) {
        Account.Type.CHATGPT -> "ChatGPT"
        Account.Type.API_KEY -> "OpenAI API Key"
        Account.Type.CUSTOM -> "Responses"
        Account.Type.NONE -> null
    }
}

internal fun assistantError(code: String) = when (code) {
    "AUTH", "ACCOUNT_CHANGED" -> "账号已失效或发生变化，请重新登录。"
    "LOGIN_TIMEOUT", "LOGIN_STALE" -> "网页登录已过期，请重新登录。"
    "LOGIN_CANCELLED", "LOGIN_DENIED" -> "网页登录已取消或未获授权。"
    "LOGIN_STORAGE" -> "无法安全保存登录，请检查设备存储。"
    "LOGIN_TLS", "LOGIN_PROVIDER", "LOGIN_EXCHANGE", "LOGIN_FORBIDDEN" -> "暂时无法完成网页登录，请检查网络与账号。"
    "MODEL_UNAVAILABLE", "MODEL_CHANGED" -> "当前模型不可用，请刷新列表并重新选择。"
    "RATE_LIMIT" -> "当前账号受到用量限制，请稍后重试。"
    "MODEL_CONTEXT", "LIMIT", "CALL_LIMIT" -> "本轮达到使用上限，请缩小范围后再试。"
    "NETWORK_INTERRUPTED" -> "网络中断，当前目标已暂停。"
    "RECEIPT_REQUIRED" -> "远端结果尚未核实，请打开操作记录。"
    "SCOPE_CHANGED" -> "连接或授权已变化，请重新选择主机。"
    "ENGINE_NOT_EXTRACTED", "ENGINE_ENDED", "ENGINE_IO" -> "移动运行时不可用。请重新连接或核对安装包。"
    else -> "本轮未完成，请核对账号、所选模型和网络。"
}

internal fun Exception.assistantMessage() =
    if (this is CmrException) assistantError(code) else present()

/**
 * Application-owned CMR instance. Opens, account changes and shutdown run in order, even
 * when the screen's scope has already been cancelled. No Activity, URLs or keys are retained.
 */
internal class AssistantRuntime(private val app: Context) {
    private val queue = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @Volatile private var engine: Cmr? = null
    private class PendingLogin(val attempt: Account.Attempt, val token: BrowserSignIn = BrowserSignIn())
    @Volatile private var browser: PendingLogin? = null

    private suspend fun <T> session(block: (Cmr) -> T) =
        queue.async { block(checkNotNull(engine) { "请重新连接助手" }) }.await()

    private fun identity(cmr: Cmr): AssistantIdentity {
        val account = cmr.account()
        val type = account.type()
        if (type == Account.Type.NONE) return AssistantIdentity(type, null, emptyList())
        val models = runCatching { account.models().toList() }.getOrDefault(emptyList())
        return AssistantIdentity(type, account.principal(), models)
    }

    suspend fun open(connection: Connection, visible: () -> Boolean): AssistantIdentity = queue.async {
        val cmr = engine ?: Cmr.open(app, connection).also { engine = it }
        cmr.foreground(visible())
        identity(cmr)
    }.await()

    fun foreground(visible: Boolean) {
        queue.launch { runCatching { engine?.foreground(visible) } }
    }

    suspend fun refresh() = session { cmr ->
        cmr.account().refresh(true)
        identity(cmr)
    }

    suspend fun useApiKey(key: String) = session { cmr ->
        cmr.account().useApiKey(key)
        identity(cmr)
    }

    suspend fun beginLogin() = session { cmr ->
        PendingLogin(cmr.account().browser()).also { browser = it }.token
    }

    private fun pending(token: BrowserSignIn) = checkNotNull(browser?.takeIf { it.token === token })

    fun takeLink(token: BrowserSignIn): String = pending(token).attempt.takeLink().toASCIIString()

    suspend fun awaitLogin(token: BrowserSignIn) {
        val active = pending(token)
        withContext(Dispatchers.IO) { active.attempt.await() }
        session {
            check(browser === active)
            browser = null
        }
    }

    suspend fun logout() = session { cmr ->
        try {
            if (cmr.account().type() != Account.Type.CUSTOM) cmr.account().logout()
        } finally {
            closeCurrent()
        }
    }

    private fun closeCurrent() {
        val instance = engine
        engine = null
        val pending = browser
        browser = null
        try {
            pending?.attempt?.cancel()
        } finally {
            instance?.close()
        }
    }

    fun close() {
        queue.launch { runCatching { closeCurrent() } }
    }

    suspend fun submit(space: Workspace, model: String, text: String, previous: String?): String {
        val started = queue.async {
            val cmr = checkNotNull(engine)
            check(cmr.account().principal() == space.scope.account)
            val id = if (previous == null) cmr.submit(space, model, text)
            else {
                check(cmr.snapshot(previous).model == model) { "请新建对话后更换模型" }
                cmr.follow(previous, space, text, false).also { runCatching { cmr.detach(previous) } }
            }
            cmr to id
        }
        try {
            return started.await().second
        } catch (e: CancellationException) {
            // A lock may land between native submission and delivery of the ID to the screen.
            queue.launch {
                val (cmr, id) = runCatching { started.await() }.getOrNull() ?: return@launch
                runCatching { cmr.invalidate(id) }
                runCatching { cmr.detach(id) }
            }
            throw e
        }
    }

    // Observers only signal a new sequence. Read the authoritative snapshot outside the
    // CMR callback, so synchronous callbacks never wait on UI or re-enter the engine.
    suspend fun observe(id: String, update: (Goal) -> Boolean) = withContext(Dispatchers.IO) {
        val cmr = checkNotNull(engine)
        val signal = Channel<Unit>(Channel.CONFLATED)
        val first = cmr.snapshot(id)
        val subscription = cmr.observe(id, first.sequence) { signal.trySend(Unit) }
        try {
            var snapshot = first
            while (isActive && withContext(Dispatchers.Main.immediate) { update(snapshot) }) {
                signal.receive()
                snapshot = cmr.snapshot(id)
            }
        } finally {
            subscription.close()
            signal.close()
            if (!isActive) runCatching { cmr.detach(id) }
        }
    }

    suspend fun answer(item: Consent, allow: Boolean) = session { cmr ->
        cmr.answer(item.goal, item.review.ticket, allow)
    }

    suspend fun resume(id: String, space: Workspace) = session { it.resume(id, space, false) }

    fun stop(id: String, revoke: Boolean = false) {
        queue.launch {
            val cmr = engine ?: return@launch
            runCatching { if (revoke) cmr.invalidate(id) else cmr.stop(id) }
            runCatching { cmr.detach(id) }
        }
    }

    fun unload(id: String) {
        queue.launch { runCatching { engine?.detach(id) } }
    }

    /** This fresh scope can only attest the one user-checked receipt. It has no tools. */
    suspend fun inspect(note: OperationNote, visible: () -> Boolean) = session { cmr ->
        check(note.needsInspection)
        val executed = note.executed
        val principal = cmr.account().principal()
        // A new login is a different CMR principal. It must never reattach an old goal.
        if (stableDigest(principal) == note.actor && visible()) {
            val scope = Workspace.Scope(principal, note.resource, newId(), newId())
            val reader = object : Workspace.Host {
                override fun current() = scope.takeIf { visible() }
                override fun authorize(call: Workspace.Call, step: Workspace.Step, value: String) =
                    Workspace.Permission.DENY
                override fun perform(call: Workspace.Call) = Workspace.Receipt.rejected()
                override fun allowInspection(operationId: String) =
                    operationId == note.operation && visible()
                override fun lookup(operationId: String): Workspace.Receipt {
                    check(allowInspection(operationId))
                    return if (executed) Workspace.Receipt.confirmed(note.target.revision, "Verified locally")
                    else Workspace.Receipt.rejected()
                }
            }
            val readOnly = Workspace(reader, "只核对本机已有回执。", Workspace.Policy.FOREGROUND,
                Workspace.Limit.standard(), setOf(Workspace.Capability.READ))
            try {
                cmr.inspectReceipts(note.goal, readOnly)
                true
            } finally {
                runCatching { cmr.detach(note.goal) }
            }
        } else false
    }
}
