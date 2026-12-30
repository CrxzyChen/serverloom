package dev.serverloom.android

import android.content.Context
import dev.cmr.sdk.Account
import dev.cmr.sdk.Cmr
import dev.cmr.sdk.CmrException
import dev.cmr.sdk.Connection
import dev.cmr.sdk.Diagnostic
import dev.cmr.sdk.Goal
import dev.cmr.sdk.GoalSession
import dev.cmr.sdk.Inference
import dev.cmr.sdk.RunData
import dev.cmr.sdk.ModelConnections
import dev.cmr.sdk.RuntimeStatus
import dev.cmr.sdk.TaskGrant
import dev.cmr.sdk.Workspace
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

// An in-memory handle for the screen. Only the application owner holds the SDK attempt.
internal class RunReview(val group: RunSelection, val plan: RunData.Plan, val dependencies: Int) {
    val count = plan.entries.size
    val size = plan.bytes
    val threads = plan.nativeThreads
    val ready = plan.ready
}

internal class BrowserSignIn

internal enum class ProbeKind(val label: String, val kind: Diagnostic.Kind) {
    Text("文本", Diagnostic.Kind.TEXT),
    Stream("流式输出", Diagnostic.Kind.STREAM),
    Tools("工具", Diagnostic.Kind.TOOLS),
    Image("图片", Diagnostic.Kind.IMAGE),
}

internal class ModelCheck(val category: ProbeKind, val request: Diagnostic.Request) {
    val summary = "${request.model} · ${category.label} · 最多 ${request.limit.tokens} tokens，${request.limit.millis / 1000} 秒"
}

internal data class AssistantIdentity(
    val type: Account.Type,
    val actor: String?,
    val models: List<String>,
    val selected: String,
    val destination: String?,
    val saved: List<SavedService>,
    val thinking: Map<String, ThinkingMenu>,
) {
    val supportsQuota get() = type == Account.Type.CHATGPT && destination == null && actor != null
    val label get() = when (type) {
        Account.Type.CHATGPT -> "ChatGPT"
        Account.Type.API_KEY -> "OpenAI API Key"
        Account.Type.CUSTOM -> "Responses"
        Account.Type.NONE -> null
    }
}

internal fun assistantError(code: String) = when (code) {
    "CLEARTEXT_BLOCKED" -> "此安装包未放行该私网 IP 的明文连接。请使用 HTTPS 或配置可信地址。"
    "LOCAL_NETWORK_PERMISSION" -> "需要在系统设置中允许巡燕访问本地网络。"
    "PROFILE_CHANGED" -> "地址或密钥已变化，请重新核对接收方和模型。"
    "REQUIRED_CONTEXT" -> "已授权的必需资料无法完整装入，本次请求未发送。"
    "MODEL_OPTIONS_CHANGED" -> "该模型的推理档位或 Fast 已变化，请刷新后重新选择。"
    "RPC_THREAD_PREPAREAPPROVEDPLAN" -> "内核未能完整接收计划，原文已保留。请核对后再决定是否调整。"
    "PLAN_UNAVAILABLE" -> "此连接暂时无法使用原生规划。请刷新模型目录，或新建普通对话。"
    "MODEL_LIST_REQUIRED" -> "模型目录已过期，请刷新后重新选择。"
    "AUTH", "ACCOUNT_CHANGED" -> "账号已失效或发生变化，请重新登录。"
    "LOGIN_TIMEOUT", "LOGIN_STALE" -> "网页登录已过期，请重新登录。"
    "LOGIN_CANCELLED", "LOGIN_DENIED" -> "网页登录已取消或未获授权。"
    "LOGIN_STORAGE" -> "无法安全保存登录，请检查设备存储。"
    "LOGIN_TLS", "LOGIN_PROVIDER", "LOGIN_EXCHANGE", "LOGIN_FORBIDDEN" -> "暂时无法完成网页登录，请检查网络与账号。"
    "MODEL_UNAVAILABLE", "MODEL_CHANGED" -> "当前模型不可用，请刷新列表并重新选择。"
    "RATE_LIMIT" -> "当前账号受到用量限制，请稍后重试。"
    "MODEL_CONTEXT", "LIMIT", "CALL_LIMIT" -> "本轮达到使用上限，请缩小范围后再试。"
    "NETWORK_INTERRUPTED" -> "网络中断，当前目标已暂停。"
    "RECEIPT_REQUIRED" -> "远端结果尚未核实，请先在「操作记录」核对回执。"
    "SWITCH_BUSY" -> "请先结束诊断、审批或模型检查，再切换模型或账号。"
    "NEW_THREAD_REQUIRED" -> "原生会话已失效。当前草稿已保留，请选择独立新对话。"
    "RUN_DATA_CHANGED", "REVIEW_EXPIRED", "RUN_DATA_UNAVAILABLE", "RUN_DATA_ACCESS" ->
        "运行记录、权限或前台状态已经变化。请重新核对。"
    "SCOPE_CHANGED" -> "连接或授权已变化，请重新选择主机。"
    "ENGINE_NOT_EXTRACTED", "ENGINE_ENDED", "ENGINE_IO" -> "移动运行时不可用。请重新连接或核对安装包。"
    else -> "本轮未完成，请核对账号、所选模型和网络。"
}

// CMR rejects these operations before changing the active connection.
internal fun Exception.switchBlocked() =
    this is CmrException && (code == "SWITCH_BUSY" || code == "RECEIPT_REQUIRED")

internal fun Exception.assistantMessage() =
    if (this is CmrException) assistantError(code) else present()

// Native review only. Neither a custom key nor a browser link belongs in saved UI state.
internal class SavedService(val profile: ModelConnections.Profile) {
    val url: String = checkNotNull(profile.baseUrl)
    val model: String get() = profile.model
    val needsKey: Boolean get() = profile.requiresApiKey
}

internal class ServiceReview(address: String, secret: String, val saved: SavedService?) {
    val key = secret.ifEmpty { null }
    val endpoint = Connection.responses(address.trim(), key)
    val url: String = checkNotNull(endpoint.baseUrl())
    val cleartext = endpoint.cleartext()
    val local = endpoint.needsLanPermission()
    init {
        require(saved == null || (saved.url == url && saved.needsKey == endpoint.hasApiKey()))
    }
}

/** Only the application owner can connect, change identity, or launch registered goals. */
internal class AssistantRuntime(app: Context) {
    private val queue = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val connections = ModelConnections(app)
    @Volatile private var engine: Cmr? = null
    private var destination: String? = null
    private class PendingLogin(val attempt: Account.Attempt, val token: BrowserSignIn = BrowserSignIn())
    @Volatile private var browser: PendingLogin? = null

    private suspend fun <T> session(block: (Cmr) -> T) =
        queue.async { block(checkNotNull(engine) { "请重新连接助手" }) }.await()

    // Only read the live directory. Account mutations still go through ModelConnections.
    private fun options(cmr: Cmr, id: String) = cmr.account().capabilities(id).inference

    private fun identity(state: ModelConnections.State): AssistantIdentity = AssistantIdentity(
        state.type, state.principal.ifBlank { null }, state.models, state.model, destination,
        connections.saved().filter { it.baseUrl != null }.map(::SavedService),
        state.models.associateWith { id ->
            val menu = options(checkNotNull(engine), id)
            ThinkingMenu(menu.efforts, menu.defaultEffort, menu.supportsFast)
        },
    )

    suspend fun open(
        connection: Connection,
        visible: () -> Boolean,
        service: ServiceReview? = null,
    ): AssistantIdentity = queue.async {
        if (service != null) {
            check(visible() && connection === service.endpoint)
            // The SDK checks live approvals, pending diagnostics and durable receipts together.
            // close() is for app shutdown/lock and would bypass that check here.
            connections.disconnect()
            clearHandles()
        }
        if (engine == null) {
            val saved = service?.saved
            if (saved == null) connections.connect(connection, true)
            else connections.restore(saved.profile, service.key, true)
            engine = connections.runtime()
            destination = connection.baseUrl()
        }
        checkNotNull(engine).foreground(visible())
        val state = connections.state()
        // A directory outage must never block manual SSH inspection or pick a replacement model.
        identity(if (state.catalogCurrent || state.type == Account.Type.NONE) state
            else runCatching { connections.refresh(false) }.getOrDefault(state))
    }.await()

    fun foreground(visible: Boolean) {
        queue.launch { runCatching { engine?.foreground(visible) } }
    }

    suspend fun refresh() = session {
        val owner = connections.state().principal
        try {
            identity(connections.refresh(destination == null))
        } catch (failure: Exception) {
            val state = connections.state()
            if (failure is CancellationException || owner.isBlank() || owner != state.principal ||
                (failure as? CmrException)?.code in setOf("AUTH", "ACCOUNT_CHANGED")) throw failure
            // Preserve local drafts and manual inspection on a directory outage. No stale send.
            identity(state).copy(models = emptyList(), selected = "")
        }
    }
    suspend fun select(model: String) = session { identity(connections.choose(model)) }

    // Do not serialize a network read ahead of foreground revocation or logout.
    suspend fun quota(owner: String): PlanQuota? = withContext(Dispatchers.IO) {
        val active = engine ?: return@withContext null
        fun current(): Boolean {
            val state = connections.state()
            return engine === active && state.type == Account.Type.CHATGPT &&
                state.principal == owner && !state.signingIn
        }
        if (!current()) return@withContext null
        val sample = connections.readQuota()
        if (!current()) return@withContext null
        fun Account.Quota.Window.window() =
            QuotaWindow(remainingPercent, durationMinutes, resetsAtMillis)
        when (sample.status) {
            Account.Quota.Status.AVAILABLE -> PlanQuota(
                sample.primary?.window(), sample.secondary?.window(), sample.ordinaryUsageAllowed,
            )
            Account.Quota.Status.NOT_REPORTED -> PlanQuota(allowed = sample.ordinaryUsageAllowed)
            Account.Quota.Status.NOT_APPLICABLE -> null
            else -> PlanQuota(unavailable = true)
        }
    }

    // No SSH host, tools, history, credentials or executable grant in the metadata workspace.
    private fun metadata(cmr: Cmr, owner: String, resource: String, authorized: () -> Boolean): Workspace {
        check(connections.state().principal == owner && authorized())
        val scope = Workspace.Scope(owner, resource, "usage", newId())
        val host = object : Workspace.Host {
            override fun current() = scope.takeIf { engine === cmr && authorized() }
            override fun authorize(call: Workspace.Call, step: Workspace.Step, localResult: String) =
                Workspace.Permission.DENY
            override fun perform(call: Workspace.Call) = Workspace.Receipt.rejected()
        }
        return Workspace(host, "Local storage review only", Workspace.Policy.FOREGROUND,
            Workspace.Limit.standard(), emptySet())
    }

    suspend fun reviewRuns(group: RunSelection, owner: String, mayRemove: () -> Boolean, authorized: () -> Boolean) = session { cmr ->
        val space = metadata(cmr, owner, group.resource, authorized)
        val data = cmr.runData()
        val usage = data.inspect(space, group.ids)
        val needed = usage.entries.filter { it.id in group.ids }.flatMap { it.requires }.toSet() - group.ids
        val plan = data.prepareDeletion(space, group.ids) { it in group.ids && authorized() && mayRemove() }
        RunReview(group, plan, needed.size)
    }

    suspend fun removeRuns(review: RunReview, approved: Boolean) = session { cmr ->
        val result = cmr.runData().delete(review.plan, approved)
        result.outcome == RunData.Outcome.DELETED && result.deleted.toSet() == review.group.ids
    }

    suspend fun recordBytes(id: String, owner: String, resource: String, authorized: () -> Boolean) = session { cmr ->
        val space = metadata(cmr, owner, resource, authorized)
        // The SDK also lists other goals in this resource. Return only the requested byte count.
        cmr.runData().inspect(space, listOf(id)).entries.single { it.id == id }.bytes
    }

    suspend fun rememberService() = session {
        check(destination != null)
        connections.remember()
        identity(connections.state())
    }

    suspend fun forget(service: SavedService) = session {
        connections.forget(service.profile)
        identity(connections.state())
    }

    // Login can finish successfully before the directory request fails (for example offline).
    private fun authenticated(run: () -> ModelConnections.State): ModelConnections.State =
        try {
            run()
        } catch (failure: Exception) {
            val state = connections.state()
            if (state.type == Account.Type.NONE || state.signingIn) throw failure
            state
        }

    suspend fun useApiKey(key: String) = session { identity(authenticated { connections.useApiKey(key) }) }

    suspend fun review(kind: ProbeKind) = session {
        val state = connections.state()
        check(state.ready)
        ModelCheck(kind, it.prepareDiagnostic(state.model, kind.kind))
    }

    fun dismissCheck(item: ModelCheck) {
        queue.launch { engine?.cancelDiagnostic(item.request) }
    }

    suspend fun probe(check: ModelCheck, approved: Boolean): String {
        val cmr = session { it }
        val result = withContext(Dispatchers.IO) { cmr.diagnose(check.request, approved) }
        return when (result.status) {
            Diagnostic.Status.PASSED -> "本次合成样例通过 · ${check.category.label} · ${result.tokens} tokens"
            Diagnostic.Status.INCONCLUSIVE -> "本次样例未通过，能力仍未知。请核对服务和模型。"
            else -> "已取消能力检查。"
        }
    }
    suspend fun beginLogin() = session {
        PendingLogin(connections.browser()).also { browser = it }.token
    }

    private fun pending(token: BrowserSignIn) = checkNotNull(browser?.takeIf { it.token === token })
    fun takeLink(token: BrowserSignIn): String = pending(token).attempt.takeLink().toASCIIString()

    suspend fun awaitLogin(token: BrowserSignIn) {
        val active = pending(token)
        withContext(Dispatchers.IO) { authenticated { connections.complete(active.attempt) } }
        session {
            check(browser === active)
            browser = null
        }
    }

    suspend fun logout() = session {
        try {
            connections.logout()
        } catch (failure: Exception) {
            if (!failure.switchBlocked()) closeCurrent()
            throw failure
        }
        clearHandles()
    }

    private var activeGrant: TaskGrant? = null

    private fun clearHandles() {
        activeGrant = null
        engine = null
        destination = null
        browser = null
    }

    private fun closeCurrent() {
        clearHandles()
        connections.close()
    }

    fun close() {
        queue.launch { runCatching { closeCurrent() } }
    }

    private data class Reservation(val engine: Cmr, val id: String, val preview: TaskGrant?)

    private fun validate(cmr: Cmr, space: Workspace, model: String) {
        val snapshot = connections.state()
        val state = if (snapshot.catalogCurrent) snapshot else connections.refresh(false)
        check(state.principal == space.scope.account && state.ready && state.model == model) {
            assistantError("MODEL_LIST_REQUIRED")
        }
        check(options(cmr, model).permits(space.inference)) { assistantError("MODEL_OPTIONS_CHANGED") }
    }

    suspend fun startRegistered(
        space: Workspace,
        model: String,
        text: String,
        previous: String?,
        rebind: DiagnosticAnchor?,
        branch: Boolean,
        objective: Boolean,
        rules: List<TaskGrant.Rule>,
        durationMillis: Long,
        compact: Boolean,
        confirm: suspend (String, TaskGrant?) -> Boolean,
        register: (String) -> Unit,
    ): String {
        val reserved = queue.async {
            val cmr = checkNotNull(engine)
            validate(cmr, space, model)
            val fork = compact || objective && previous != null
            check(!compact || !objective && previous != null && branch)
            check(!fork || branch && space.inference.mode == Inference.Mode.DEFAULT)
            check(!objective || space.inference.mode == Inference.Mode.DEFAULT)
            if (rebind != null) {
                check(rebind.id == previous && stableDigest(space.scope.grant) == rebind.grantDigest)
                val old = rebind.options
                val parentSpace = space.withInference(Inference(old.effort, old.fast,
                    if (old.plan) Inference.Mode.PLAN else Inference.Mode.DEFAULT))
                try {
                    val recovery = cmr.recover(rebind.id, parentSpace)
                    val parent = recovery.goal
                    check(recovery.action in setOf(Cmr.Recovery.Action.ENDED, Cmr.Recovery.Action.CHECK_PROGRESS) &&
                        parent.hasNativeThread && parent.state == Goal.State.FINISHED && parent.pending == 0 &&
                        parent.model == old.model && old.plan == (space.inference.mode == Inference.Mode.PLAN))
                } catch (e: Exception) {
                    runCatching { cmr.detach(rebind.id) }
                    throw IllegalStateException(assistantError("NEW_THREAD_REQUIRED"))
                }
            }
            val id = try {
                when {
                    fork -> {
                        val anchor = checkNotNull(previous)
                        val source = cmr.snapshot(anchor)
                        check(source.state == Goal.State.FINISHED && source.hasNativeThread &&
                            source.pending == 0 && source.model == model && source.inference.mode == Inference.Mode.DEFAULT)
                        if (compact) cmr.createCompactedFollowUp(anchor, space, text)
                        else cmr.createObjectiveFrom(anchor, space, text)
                    }
                    objective -> cmr.createObjective(space, model, text)
                    previous == null -> cmr.createGoal(space, model, text)
                    else -> cmr.createFollowUp(previous, space, text, branch, model)
                }
            } finally {
                if (rebind != null) runCatching { cmr.detach(rebind.id) }
            }
            try {
                register(id)
                val preview = if (rules.isEmpty()) null
                    else cmr.prepareGrant(id, durationMillis, *rules.toTypedArray())
                Reservation(cmr, id, preview)
            } catch (e: Exception) {
                runCatching { cmr.stop(id) }
                runCatching { cmr.detach(id) }
                throw e
            }
        }
        try {
            val (cmr, id, preview) = reserved.await()
            // Return to the main coroutine to review. Never park the owner queue on a dialog.
            val accepted = (!objective && preview == null) || confirm(id, preview)
            return session { live ->
                check(live === cmr)
                if (accepted) validate(cmr, space, model)
                if (preview == null) {
                    check(accepted) { "已取消，未发送请求。" }
                    cmr.start(id, space)
                } else {
                    cmr.startApproved(preview, accepted)
                    check(accepted) { "已取消本轮委托，未发送请求。" }
                }
                activeGrant = preview
                if (previous != null) runCatching { cmr.detach(previous) }
                id
            }
        } catch (e: Exception) {
            // Cancellation can race either reservation or handoff. Never leave it resumable.
            queue.launch {
                val hold = runCatching { reserved.await() }.getOrNull() ?: return@launch
                runCatching { hold.engine.revokeGrant(hold.preview) }
                runCatching { hold.engine.stop(hold.id) }
                runCatching { hold.engine.detach(hold.id) }
                if (activeGrant === hold.preview) activeGrant = null
            }
            throw e
        }
    }

    // Consume authoritative snapshots. A conflated UI update cannot authorize a stale review.
    suspend fun watch(id: String, audit: (GoalSession.Update) -> Unit, update: (GoalSession.Update, RuntimeStatus.Approval?) -> Boolean) =
        withContext(Dispatchers.IO) {
            val cmr = checkNotNull(engine)
            val channel = Channel<GoalSession.Update>(Channel.CONFLATED)
            val watch = cmr.watch(id, 0) {
                // Audit confirmed disclosures before coalescing UI snapshots.
                try {
                    audit(it)
                    channel.trySend(it)
                } catch (failure: Exception) {
                    channel.close(failure)
                }
            }
            try {
                for (batch in channel) {
                    val approval = if (batch.goal.review == null) null else
                        cmr.status().approvals.firstOrNull {
                            it.goalId == id && it.review === batch.goal.review
                        }
                    if (!withContext(Dispatchers.Main.immediate) { update(batch, approval) }) break
                }
            } finally {
                watch.close()
                channel.close()
                if (!isActive) runCatching { cmr.detach(id) }
            }
        }

    suspend fun answer(item: Consent, allow: Boolean) = session { it.answer(item.approval, allow) }

    suspend fun respond(prompt: DiagnosticQuestion, answers: Map<String, String>) = session { cmr ->
        cmr.respond(prompt.goal, prompt.ticket, answers)
    }

    suspend fun steer(frame: Goal, text: String) = session { cmr -> cmr.steer(frame, text) }

    suspend fun tune(frame: Goal, next: AssistantOptions): Boolean = session { cmr ->
        val state = connections.state()
        if (!state.ready || !state.catalogCurrent || state.model != frame.model || next.model != frame.model ||
            next.plan != (frame.inference.mode == Inference.Mode.PLAN) || activeGrant?.goalId == frame.id) return@session false
        val current = options(cmr, frame.model)
        val value = Inference(next.effort, next.fast, frame.inference.mode)
        if (!current.permits(value) || next.effort.isEmpty() && current.defaultEffort.isEmpty()) return@session false
        cmr.updateTurnInference(frame, value)
    }

    suspend fun turns(ref: DiagnosticAnchor, space: Workspace, attached: Boolean, end: Int,
                      item: Discussion, index: Int) = session { cmr ->
        check(stableDigest(space.scope.grant) == ref.grantDigest)
        try {
            val g = if (attached) cmr.snapshot(ref.id) else cmr.recover(ref.id, space).goal
            check(g.state.terminal() && g.pending == 0 && g.hasNativeThread && g.model == ref.options.model)
            val headers = if (g.coreTurns == 0) emptyList()
                else cmr.turns(ref.id, space, if (end > 0) end else g.coreTurns, 20)
            RunPage(item, index, g.model, "累计 " + g.tokens + " tokens · " + g.usageSummary(),
                headers.map { t ->
                    val status = when (t.status) {
                        Goal.Turn.Status.COMPLETED -> "完成"
                        Goal.Turn.Status.INTERRUPTED -> "中断"
                        else -> "失败"
                    }
                    "第 ${t.number} 轮 · $status" + (t.durationMillis?.let { " · $it 毫秒" } ?: "")
                }, (headers.lastOrNull()?.number ?: 1) - 1)
        } finally {
            if (!attached) runCatching { cmr.detach(ref.id) }
        }
    }

    suspend fun resume(id: String, space: Workspace) = session { cmr ->
        val plan = cmr.recover(id, space)
        check(plan.action == Cmr.Recovery.Action.ASK_TO_RESUME)
        val snapshot = connections.state()
        val state = if (snapshot.catalogCurrent) snapshot else connections.refresh(false)
        check(state.ready && state.model == plan.goal.model)
        check(space.inference.effort == plan.goal.inference.effort &&
            space.inference.fast == plan.goal.inference.fast && space.inference.mode == plan.goal.inference.mode)
        validate(cmr, space, plan.goal.model)
        activeGrant = null
        cmr.resume(id, space, false)
    }

    fun stop(id: String, revoke: Boolean = false) {
        queue.launch {
            val cmr = engine ?: return@launch
            activeGrant?.takeIf { it.goalId == id }?.let {
                activeGrant = null
                runCatching { cmr.revokeGrant(it) }
            }
            runCatching { if (revoke) cmr.invalidate(id) else cmr.stop(id) }
            runCatching { cmr.detach(id) }
        }
    }

    fun unload(id: String) {
        queue.launch {
            if (activeGrant?.goalId == id) activeGrant = null
            runCatching { engine?.detach(id) }
        }
    }

    /** The reader can attest one checked receipt. It has no SSH workspace or execution tools. */
    suspend fun inspect(note: OperationNote, visible: () -> Boolean) = session { cmr ->
        check(note.needsInspection)
        val principal = connections.state().principal
        if (principal.isBlank() || stableDigest(principal) != note.actor || !visible()) return@session false
        val reader = object : Cmr.ReceiptReader {
            override fun allowed(operationId: String) = operationId == note.operation && visible() &&
                engine === cmr && connections.state().principal == principal
            override fun lookup(operationId: String): Workspace.Receipt {
                check(allowed(operationId))
                return if (note.executed) Workspace.Receipt.confirmed(note.target.revision, "Verified locally")
                else Workspace.Receipt.rejected()
            }
        }
        try {
            cmr.inspectReceipts(note.goal, principal, note.resource, reader)
            true
        } finally {
            runCatching { cmr.detach(note.goal) }
        }
    }
}
