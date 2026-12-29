package dev.serverloom.android

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit
import dev.cmr.sdk.CmrException
import dev.cmr.sdk.Connection
import dev.cmr.sdk.Goal
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val ASSISTANT_PREFERENCES = "diagnostic-options"

internal class Assistant(private val vm: LoomModel, private val scope: CoroutineScope) {
    private val runtime = (vm.app as LoomApp).assistantRuntime
    private val vault = Vault(vm.app, "assistant")
    private val journal = OperationJournal(vm.app)
    private val prefs = vm.app.getSharedPreferences(ASSISTANT_PREFERENCES, Context.MODE_PRIVATE)
    private val storage = Mutex()
    @Volatile private var generation = 0
    private var operation: Job? = null
    private var loginWait: Job? = null
    private var previewJob: Job? = null
    private var running: Job? = null
    private var decision: Job? = null
    private var previous by mutableStateOf<String?>(null)
    var usageVersion by mutableIntStateOf(0)
        private set
    private var activeId: String? = null
    private var admission: CompletableDeferred<Boolean>? = null
    var menus by mutableStateOf(emptyMap<String, ThinkingMenu>())
        private set
    var inspection by mutableStateOf<InspectionRequest?>(null)
        private set
    var preview by mutableStateOf<InspectionPreview?>(null)
        private set
    var proposal by mutableStateOf<DiagnosticPlan?>(null)
        private set
    var planRoot by mutableStateOf(false)
        private set
    private var grant: DiagnosticGrant? = null
    private var rebind: DiagnosticAnchor? = null
    private var branch = false
    private var quotes = emptyList<Exchange>()
    private var quoteRecipient: String? = null
    private fun recipient() = stableDigest(actor.orEmpty(), destination.orEmpty(), selectedModel)
    private var textOnlyStart = false
    var reviewThread by mutableStateOf<Discussion?>(null)
        private set
    var question by mutableStateOf<DiagnosticQuestion?>(null)
        private set
    var adding by mutableStateOf(false)
        private set
    var activeTurn by mutableStateOf(false)
        private set
    var supplement by mutableStateOf("")
    var runReview by mutableStateOf<RunReview?>(null)
        private set
    var runGroups by mutableStateOf<List<RunSelection>>(emptyList())
        private set
    private var workspace: OperationsWorkspace? = null
    @Volatile private var actor: String? = null
    private var launched = false
    private var callbackReady = false
    private var initialized = false
    private var restored = false

    var book by mutableStateOf(AssistantBook())
        private set
    var records by mutableStateOf(emptyList<OperationNote>())
        private set
    var chat by mutableStateOf(Discussion())
        private set
    var catalog by mutableStateOf(emptyList<String>())
        private set
    var destination by mutableStateOf<String?>(null)
        private set
    var services by mutableStateOf(emptyList<SavedService>())
        private set
    var selectedModel by mutableStateOf("")
        private set
    var account by mutableStateOf<String?>(null)
        private set
    var chatGptUsage by mutableStateOf(false)
        private set
    var rememberLogin by mutableStateOf(prefs.getBoolean("remember", false))
        private set
    var loginRecovery by mutableStateOf(false)
        private set
    var login by mutableStateOf<BrowserSignIn?>(null)
        private set
    var connected by mutableStateOf(false)
        private set
    var pending by mutableStateOf<Consent?>(null)
        private set
    var deciding by mutableStateOf(false)
        private set
    var paused by mutableStateOf(false)
        private set
    var phase by mutableStateOf("")
        private set
    var reply by mutableStateOf("")
        private set
    var prompt by mutableStateOf("")
        private set
    var draft by mutableStateOf("")
    var hasInspectionDraft by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var receiptRequired by mutableStateOf(false)
        private set
    var checkRequest by mutableStateOf<ModelCheck?>(null)
        private set
    var steps by mutableStateOf(emptyList<String>())
        private set
    var progress by mutableStateOf("")
        private set
    var tokens by mutableLongStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var streaming by mutableStateOf(false)
        private set
    val canSend get() =
        !busy && !streaming && connected && restored && account != null &&
            selectedModel == chat.options.model && selectedModel in catalog && draft.isNotBlank()
    val needsReset get() = chat.targets.targets.any { it.find(vm.inventory.hosts) == null }
    private fun visible() = vm.interactive && vm.page == Page.Assistant

    private fun action(label: String, block: suspend () -> Unit) {
        if (busy || streaming || !vm.interactive) return
        val ticket = generation
        busy = true
        phase = label
        message = ""
        receiptRequired = false
        operation = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == ticket) {
                    receiptRequired = e is CmrException && e.code == "RECEIPT_REQUIRED"
                    message = e.assistantMessage()
                }
            } finally {
                if (generation == ticket) {
                    phase = ""
                    busy = false
                    operation = null
                }
            }
        }
    }

    private suspend fun loadRecords() {
        val ticket = generation
        val items = withContext(Dispatchers.IO) { journal.list() }
        if (generation == ticket && restored && vm.interactive) records = items
        loadGroups()
    }

    private suspend fun loadGroups() {
        val owner = actor
        val groups = withContext(Dispatchers.IO) { if (owner == null) emptyList() else journal.groups(owner) }
        if (actor == owner && restored && visible()) runGroups = groups
    }

    private fun choiceKey(model: String) =
        "choice-" + stableDigest(actor.orEmpty(), destination.orEmpty(), model)

    fun remembered(model: String, plan: Boolean): AssistantOptions {
        val key = choiceKey(model)
        val menu = menus[model] ?: ThinkingMenu()
        val saved = AssistantOptions(model, plan, prefs.getString(key, "").orEmpty(),
            prefs.getBoolean("$key-fast", false), prefs.getString("$key-last", "").orEmpty())
        return saved.copy(ordinary = saved.ordinary.takeIf { it != "persistent" && it in menu.efforts }.orEmpty())
    }

    private fun identity(info: AssistantIdentity) {
        usageVersion++
        if (actor != null && info.actor != actor) clearChat()
        account = info.label
        chatGptUsage = info.supportsQuota
        actor = info.actor
        runGroups = emptyList()
        scope.launch { runCatching { loadGroups() } }
        connected = true
        catalog = info.models
        menus = info.thinking
        destination = info.destination
        services = info.saved
        selectedModel = info.selected
        loginRecovery = false
        if (info.actor != null) {
            when {
                catalog.isEmpty() -> message = "模型列表暂不可用，请在账号面板刷新。"
                selectedModel.isNotEmpty() -> {
                    val options = remembered(selectedModel, chat.options.plan)
                    if (options != chat.options) proposal = null
                    chat = chat.copy(options = options)
                    if (menus[selectedModel]?.permits(options) != true)
                        message = assistantError("MODEL_OPTIONS_CHANGED")
                }
                else -> message = "请在「模型与目标」中确认本次使用的模型。"
            }
        }
    }

    fun connect(service: ServiceReview) {
        if (!visible() || busy || streaming || login != null || (account != null && draft.isNotBlank())) {
            message = "请先处理当前草稿或任务再切换接收方。"
            return
        }
        action("读取自建服务模型目录") {
            val info = try {
                runtime.open(service.endpoint, ::visible, service)
            } catch (failure: Exception) {
                if (failure !is CancellationException && !failure.switchBlocked()) {
                    val unsent = draft
                    clearChat()
                    draft = unsent
                    disconnect()
                }
                throw failure
            }
            val unsent = draft
            clearChat()
            identity(info)
            draft = unsent
        }
    }

    val hasRunUsage get() = previous != null && !streaming && !needsReset

    suspend fun readQuota(): PlanQuota? {
        val owner = actor ?: return null
        val version = usageVersion
        if (!visible() || !chatGptUsage || busy || streaming) return null
        val sample = runtime.quota(owner)
        return sample.takeIf { visible() && chatGptUsage && version == usageVersion && actor == owner }
    }

    suspend fun lastRunBytes(): Long? {
        val id = previous ?: return null
        val access = grant ?: return null
        if (!visible() || !hasRunUsage || busy || access.current() == null) return null
        val bytes = runtime.recordBytes(id, access.scope.account, access.scope.resource) {
            access.current() != null
        }
        return bytes.takeIf { visible() && previous == id && access.current() != null }
    }

    fun reviewModel(kind: ProbeKind) = action("准备能力检查") {
        if (visible() && selectedModel.isNotEmpty()) {
            val review = runtime.review(kind)
            if (visible()) checkRequest = review else runtime.dismissCheck(review)
        }
    }

    fun testModel(item: ModelCheck, agree: Boolean) {
        if (checkRequest !== item || !visible() || busy || streaming) return
        checkRequest = null
        action("检查模型能力") { message = runtime.probe(item, agree) }
    }

    fun saveService() = action("保存自建服务") {
        check(visible() && destination != null && selectedModel.isNotEmpty())
        identity(runtime.rememberService())
        message = "已保存地址和模型。自建密钥仅在当前进程中使用。"
    }

    fun forgetService(service: SavedService) = action("移除接收方") {
        check(visible() && service in services)
        identity(runtime.forget(service))
        message = "已移除这条连接配置。"
    }

    fun open(connection: Connection = Connection.openAI(rememberLogin)) {
        if (!vm.interactive) return
        runtime.foreground(visible())
        if (busy || streaming) return
        if (login != null && !callbackReady) {
            connected = true
            return
        }
        if (connected && restored && !callbackReady) {
            scope.launch { runCatching { loadRecords() } }
            return
        }
        action(if (callbackReady) "正在确认网页登录" else "连接移动运行时") {
            if (!restored) {
                book = storage.withLock {
                    withContext(Dispatchers.IO) { AssistantBook.read(vault.load()) }
                }
                restored = true
                loadRecords()
                if (!initialized) chat = chat.copy(options = book.options)
            }
            try {
                val info = runtime.open(connection, ::visible)
                login = null
                callbackReady = false
                identity(info)
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    disconnect()
                    loginRecovery = rememberLogin
                }
                throw e
            }
        }
    }

    private fun disconnect() {
        usageVersion++
        receiptRequired = false
        loginWait?.cancel()
        loginWait = null
        login = null
        callbackReady = false
        connected = false
        actor = null
        account = null
        chatGptUsage = false
        catalog = emptyList()
        menus = emptyMap()
        destination = null
        runGroups = emptyList()
        services = emptyList()
        selectedModel = ""
        runtime.close()
    }

    fun remember(value: Boolean) {
        if (!visible() || busy || streaming || login != null || account != null || rememberLogin == value) return
        rememberLogin = value
        prefs.edit { putBoolean("remember", value) }
        disconnect()
        open()
    }

    fun forgetLogin() {
        if (!loginRecovery || busy || streaming || !visible()) return
        // Opening an official connection without persistence is CMR's explicit forget operation.
        rememberLogin = false
        prefs.edit { putBoolean("remember", false) }
        loginRecovery = false
        disconnect()
        open()
    }

    fun refresh() = action("刷新账号和模型") {
        try {
            identity(runtime.refresh())
        } catch (e: Exception) {
            if (e !is CancellationException) {
                clearChat()
                disconnect()
                loginRecovery = rememberLogin
            }
            throw e
        }
    }

    fun browserLogin() {
        if (!visible() || account != null || login != null) return
        action("正在准备网页登录") {
            val attempt = runtime.beginLogin()
            launched = false
            login = attempt
            loginWait = scope.launch {
                try {
                    runtime.awaitLogin(attempt)
                    if (login === attempt) {
                        callbackReady = true
                        if (visible()) open()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (login === attempt) {
                        disconnect()
                        message = e.assistantMessage()
                    }
                }
            }
        }
    }

    fun launchLogin(attempt: BrowserSignIn, launch: (String) -> Unit) {
        if (login !== attempt || !visible() || launched || callbackReady) return
        launched = true
        try {
            launch(runtime.takeLink(attempt))
        } catch (_: RuntimeException) {
            cancelLogin("无法打开登录页，请检查默认浏览器后重试")
        }
    }

    fun cancelLogin(failure: String = "") {
        if (login == null || busy) return
        loginWait?.cancel()
        login = null
        callbackReady = false
        val ticket = generation
        action("取消网页登录") {
            try {
                runtime.logout()
            } finally {
                if (generation == ticket) {
                    disconnect()
                    message = failure
                }
            }
        }
    }

    fun apiLogin(value: String) = action("连接账号") {
        require(visible() && account == null && login == null &&
            value.length in 10..1024 && value.all { it.code in 33..126 }) { "请核对 API Key 格式" }
        try {
            identity(runtime.useApiKey(value))
        } catch (e: Exception) {
            if (e !is CancellationException) disconnect()
            throw e
        }
    }

    fun logout() = action("退出账号") {
        val ticket = generation
        try {
            runtime.logout()
        } catch (failure: Exception) {
            if (generation == ticket && !failure.switchBlocked()) {
                clearChat()
                disconnect()
            }
            throw failure
        }
        if (generation == ticket) {
            clearChat()
            disconnect()
        }
    }

    private fun releaseConversation() {
        proposal = null
        inspection = null
        rebind = null
        branch = false
        quotes = emptyList()
        quoteRecipient = null
        textOnlyStart = false
        reviewThread = null
        grant?.revoke()
        grant = null
        previous?.let(runtime::unload)
        previous = null
    }

    private fun clearChat() {
        releaseConversation()
        hasInspectionDraft = false
        supplement = ""
        planRoot = false
        chat = Discussion(options = chat.options)
        draft = ""
        reply = ""
        prompt = ""
        tokens = 0
        progress = ""
        message = ""
        initialized = true
    }

    fun newChat() {
        if (!streaming && !busy) clearChat()
    }

    fun start(host: Host? = null, summary: String = "") =
        startComparison(listOfNotNull(host), summary)

    fun startComparison(hosts: List<Host>, summary: String) {
        if (streaming || busy) {
            vm.error = "请先完成当前助手操作"
            return
        }
        if (
            hosts.size > 8 ||
                hosts.distinctBy { it.id }.size != hosts.size ||
                hosts.any { !vm.current(it) }
        ) {
            vm.error = "连接已变化，请重新选择"
            return
        }
        if (draft.isNotBlank() && (summary.isNotBlank() || hosts.isNotEmpty())) {
            vm.error = "助手里还有未发送的草稿，请先处理草稿"
            return
        }
        clearChat()
        if (hosts.isNotEmpty())
            chat = chat.copy(targets = DiagnosticTargets(hosts.map { it.binding() }, Access.Monitor))
        draft = summary
        vm.navigate(Page.Assistant)
    }

    fun choose(target: DiagnosticTargets, options: AssistantOptions, request: InspectionRequest? = null) {
        if (busy || streaming) return
        if (chat.turns.isNotEmpty() && (target != chat.targets || options.plan != chat.options.plan)) {
            message = "主机、权限或规划模式发生变化，请新建对话。"
            return
        }
        if (hasInspectionDraft && target.targets != chat.targets.targets) {
            message = "巡检草稿中的 S1 已绑定主机，请新建对话后更换"
            return
        }
        if (target.targets.any { it.find(vm.inventory.hosts) == null }) {
            message = "目标已变化，请重新选择"
            return
        }
        if (options.model !in catalog) {
            message = "模型不可用，请重新选择"
            return
        }
        if (request?.objective == true && (options.plan || chat.turns.isNotEmpty() || target.access != Access.Monitor)) {
            message = "持续巡检需在单台主机的空白只读对话中单独开启。"
            return
        }
        if (request != null && !request.valid(target)) {
            message = "请重新选择本轮巡检的主机、指标和时间。"
            return
        }
        fun applySelection() {
            if (menus[options.model]?.permits(options) != true) {
                message = assistantError("MODEL_OPTIONS_CHANGED")
                return
            }
            val key = choiceKey(options.model)
            prefs.edit {
                putString(key, options.effort)
                putBoolean("$key-fast", options.fast)
                putString("$key-last", options.ordinary)
            }
            // A model-only change preserves the live parent and its exact grant. A new turn
            // still creates a fresh tool host and cannot reuse an approval from a previous one.
            if (target != chat.targets || options.plan != chat.options.plan) releaseConversation()
            if (options != chat.options) proposal = null
            if (chat.turns.isEmpty()) planRoot = options.plan
            inspection = request
            chat = chat.copy(targets = target, options = options)
            initialized = true
            message = ""
        }
        if (selectedModel == options.model) return applySelection()
        val owner = actor
        action("确认本次模型") {
            val info = runtime.select(options.model)
            identity(info)
            if (info.actor != null && owner == info.actor && info.selected == options.model) {
                applySelection()
            } else {
                message = "账号或模型已变化，请重新选择。"
            }
        }
    }

    private fun canInspect(source: Discussion, host: Host) =
        !busy && !streaming && connected && account != null && restored &&
            vm.interactive && vm.page == Page.Assistant && !vm.writing && chat == source &&
            source.targets.access == Access.Isolated && vm.current(host) && vm.available(host)

    // A manual request from the local picker. The isolated thread never gets tools,
    // a list of hosts, or any inspection output.
    suspend fun previewInspection(source: Discussion, host: Host): Status {
        check(previewJob == null && canInspect(source, host)) { "连接或对话已变化，请重新选择" }
        val job = currentCoroutineContext().job
        previewJob = job
        try {
            save { it.log(Decision.of(host, "手动巡检", "请求本机预览", "status")) }
            job.ensureActive()
            check(canInspect(source, host)) { "连接或对话已变化，请重新选择" }
            val result = vm.readStatus(host)
            job.ensureActive()
            check(canInspect(source, host)) { "连接或对话已变化，请重新选择" }
            return result
        } finally {
            if (previewJob === job) previewJob = null
        }
    }

    fun useInspection(source: Discussion, host: Host, text: String): Boolean {
        if (previewJob != null || !canInspect(source, host) || text.length !in 1..12000)
            return false
        clearChat()
        chat = chat.copy(targets = DiagnosticTargets(listOf(host.binding()), Access.Monitor))
        draft = text
        hasInspectionDraft = true
        return true
    }

    fun restore(item: Discussion, selected: Set<Int> = emptySet()) {
        if (busy || streaming || !visible() || item !in book.history || selected.any { it !in item.turns.indices }) return
        if (selected.isNotEmpty() && (actor == null || selectedModel !in catalog)) {
            message = "请先确认模型接收方，再选择要引用的文字。"
            return
        }
        val requested = item.turns.filterIndexed { index, _ -> index in selected }
        if (quoteText(requested).length > 30_000) {
            message = "所选文字过长，请减少引用轮次。没有截取或发送。"
            return
        }
        clearChat()
        chat = chat.copy(turns = item.turns, at = item.at)
        quotes = requested
        quoteRecipient = if (requested.isEmpty()) null else recipient()
        textOnlyStart = true
        message = if (quotes.isEmpty()) "仅查看本机历史。下次提问独立发送，不会附带旧文字。"
            else "下次独立提问将引用所选 ${quotes.size} 轮文字。未恢复主机或操作许可。"
    }

    fun dismissThread() { reviewThread = null }

    fun startIndependent() {
        if (busy || streaming || reviewThread == null) return
        val text = draft
        clearChat()
        draft = text
        message = "已保留草稿。请核对后发送，未带入历史或主机。"
    }

    fun resumeNative(item: Discussion, fork: Boolean) {
        if (!visible() || busy || streaming || item !in book.history || !connected || needsReset && chat == item) return
        val owner = actor ?: return
        val ticket = generation
        val currentDraft = if (item.id == chat.id) draft else ""
        reviewThread = null
        action("核对原生会话") {
            val ref = withContext(Dispatchers.IO) { journal.anchor(item, owner) }
            if (!visible() || ticket != generation || owner != actor || item !in book.history) return@action
            if (ref == null) {
                message = "当前账号没有可核对的原生会话。可选择查看文字或独立新建。"
                return@action
            }
            if (item.targets.targets.any { it.find(vm.inventory.hosts)?.let(vm::available) != true }) {
                message = "主机、身份或版本已变化，不能继续原会话。"
                return@action
            }
            if (selectedModel !in catalog) {
                message = "请先选择当前可用模型。"
                return@action
            }
            clearChat()
            chat = item.copy(id = if (fork) newId() else item.id, options = remembered(selectedModel, item.options.plan))
            planRoot = ref.planRoot
            draft = currentDraft
            rebind = ref
            branch = fork
            message = if (fork) "发送时从核对的原生线程分支，审批重新确认。"
                else "发送时核对原生线程。先前的巡检许可、计划确认和审批均不沿用。"
        }
    }

    fun previewRuns(group: RunSelection) {
        val owner = actor ?: return
        if (!visible() || group !in runGroups || busy || streaming) return
        val ticket = generation
        action("检查运行记录") {
            val review = runtime.reviewRuns(group, owner, { journal.mayRemove(group.ids) }) {
                actor == owner && generation == ticket && visible()
            }
            if (actor == owner && generation == ticket && visible()) runReview = review
        }
    }

    fun decideRuns(review: RunReview, approve: Boolean) {
        if (review !== runReview || !visible() || busy || streaming) return
        runReview = null
        val owner = actor ?: return
        action("核对运行记录") {
            val g = review.group
            if (!approve) { runtime.removeRuns(review, false); return@action }
            val valid = withContext(Dispatchers.IO) { g in journal.groups(owner) && journal.mayRemove(g.ids) }
            if (!review.ready || !valid || !visible() || owner != actor || !runtime.removeRuns(review, true)) {
                message = "运行记录仍受保护，请重新核对。"
                return@action
            }
            if (previous in g.ids || rebind?.id in g.ids) releaseConversation()
            withContext(Dispatchers.IO) { journal.forgetRuns(g.ids) }
            loadGroups()
            message = "运行记录已移除。保留本机对话文字和独立操作记录。"
        }
    }

    private suspend fun save(change: (AssistantBook) -> AssistantBook) {
        val session = generation
        storage.withLock {
            check(restored && generation == session && !vm.locked) { "助手历史未解锁" }
            val next = change(book)
            withContext(Dispatchers.IO) { vault.save(next.json()) }
            if (generation == session) book = next
        }
    }

    fun forget(item: Discussion) =
        action("移除记录") {
            save { data -> data.copy(history = data.history.filterNot { it.id == item.id }) }
            if (chat.id == item.id) clearChat()
        }

    fun respond(item: Consent, allow: Boolean, edited: String? = null) {
        val tools = workspace ?: return
        if (item !== pending || deciding || activeId != item.goal || !visible() ||
            vm.writing || needsReset || !vm.current(item.target) || !vm.available(item.target)) return
        val prepared = edited?.let(::reviewedDraft)
        if (edited != null && (allow || item.kind != ConsentKind.Share || prepared == null ||
                draft.isNotBlank())) return
        deciding = true
        decision = scope.launch {
            try {
                withContext(Dispatchers.IO) { tools.decide(item, allow, edited != null) }
                if (item !== pending || !visible() || vm.writing || needsReset) return@launch
                val accepted = runtime.answer(item, allow)
                if (accepted && prepared != null) {
                    draft = prepared
                    message = "原结果已拒绝回传。修改版已放入草稿，请核对后另行发送。"
                }
                if (!accepted) message = "本次审批已过期，没有沿用到其他操作。"
                if (pending === item) pending = null
                loadRecords()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (pending === item) {
                    runCatching { runtime.answer(item, false) }
                    pending = null
                    message = "操作记录未能安全写入，已拒绝本次请求。请先核对操作记录。"
                }
            } finally {
                if (decision === currentCoroutineContext().job) {
                    deciding = false
                    decision = null
                }
            }
        }
    }

    // The encrypted business receipt is durable before we tell CMR. A crash at either
    // boundary can only trigger another read-only inspection, never another SSH action.
    private suspend fun reconcile(note: OperationNote, current: () -> Boolean): Boolean {
        if (!current() || !note.needsInspection) return false
        val receipt = if (note.status == Dispatch.Approved) {
            withContext(Dispatchers.IO) { journal.closeUnusedApproval(note) } ?: return false
        } else note
        return try {
            if (runtime.inspect(receipt, current)) {
                withContext(Dispatchers.IO) { journal.acknowledge(setOf(receipt.operation)) }
                true
            } else false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // CMR may already have the receipt. Never remove a runtime guard on failure.
            false
        }
    }

    // The SDK can block selection before the first send after process death. Let the same
    // principal replay only a durable local fact, even when no model is currently selected.
    fun canReconcile(note: OperationNote): Boolean =
        note.needsInspection && actor?.let { stableDigest(it) } == note.actor

    fun reconcileSaved(note: OperationNote) {
        if (!visible() || note !in records || !canReconcile(note)) return
        val ticket = generation
        action("核对本机回执") {
            val synced = reconcile(note) {
                visible() && ticket == generation && note in records && canReconcile(note)
            }
            loadRecords()
            message = if (synced) "已核对本机回执，没有重新执行命令。"
                else "暂时无法核对回执。请确认使用原账号，稍后重试。"
        }
    }

    fun resolve(note: OperationNote, executed: Boolean) {
        if (!visible() || !note.uncertain || note !in records || actor == null) return
        val ticket = generation
        action("核对远端回执") {
            val checked = note.copy(status = if (executed) Dispatch.Checked else Dispatch.NotRun,
                checkedAt = nowSeconds())
            withContext(Dispatchers.IO) {
                journal.update(note.operation) {
                    check(it == note && ticket == generation && visible()) { "记录已更新，请重新核对" }
                    checked
                }
            }
            val shared = reconcile(checked) { visible() && ticket == generation }
            loadRecords()
            message = if (shared) "核对结果已记录。原目标不会恢复，也未重新发送命令。"
                else "人工核对结果已记入本机。原目标未恢复，未重发命令。"
        }
    }

    fun answerPreview(item: InspectionPreview, allow: Boolean) {
        if (item !== preview || !streaming || !visible()) return
        admission?.complete(allow && !vm.writing && !needsReset &&
            vm.current(item.host) && vm.available(item.host))
    }

    private suspend fun confirmInspection(item: InspectionPreview): Boolean {
        val decision = CompletableDeferred<Boolean>()
        admission = decision
        preview = item
        phase = "核对本轮委托"
        try {
            return withTimeoutOrNull(119_000) { decision.await() } == true &&
                visible() && !vm.writing && !needsReset && grant?.current() != null
        } finally {
            if (admission === decision) {
                preview = null
                admission = null
            }
        }
    }

    fun send() {
        if (!canSend) return
        if (chat.turns.isNotEmpty() && previous == null && rebind == null && !textOnlyStart) {
            // Model controls may have changed after the saved exchange. Only the exact
            // stored exchange can be the recovery anchor, never a newer or older answer.
            reviewThread = book.history.singleOrNull { it.id == chat.id && it.turns == chat.turns &&
                it.targets == chat.targets && it.options.plan == chat.options.plan } ?: chat
            return
        }
        startTurn(null)
    }

    fun answerQuestion(item: DiagnosticQuestion, values: Map<String, String>) {
        if (question !== item || deciding || !visible() || activeId != item.goal || grant?.current() == null) return
        val reply = values.toMap()
        if (reply.keys != item.fields.map { it.id }.toSet() || item.fields.any {
                val value = reply[it.id].orEmpty()
                value.isBlank() || value.length > 4096 || (!it.other && value !in it.options)
            }) return
        deciding = true
        decision = scope.launch {
            try {
                val ok = runCatching { runtime.respond(item, reply) }.getOrDefault(false)
                if (question === item) {
                    if (ok) question = null else message = "问题已失效或回答未被接收。"
                }
            } finally {
                if (decision === currentCoroutineContext().job) { decision = null; deciding = false }
            }
        }
    }

    fun steer() {
        val id = activeId ?: return
        val input = supplement
        if (input.isBlank() || input.length > 4096 || adding || !activeTurn || deciding || !visible() ||
            question != null || pending != null || grant?.current() == null) return
        adding = true
        val ticket = generation
        scope.launch {
            try {
                val accepted = runCatching { runtime.steer(id, input) }.getOrDefault(false)
                if (ticket != generation || activeId != id) return@launch
                if (accepted && supplement == input) supplement = ""
                message = if (accepted) "已向当前轮次追加指令。" else "未确认追加，保留草稿。不会自动重发。"
            } finally { if (generation == ticket) adding = false }
        }
    }

    fun executePlan(item: DiagnosticPlan) {
        if (item !== proposal || item.parent != previous || item.discussion != chat ||
            !chat.options.plan || !planRoot || streaming || busy || draft.isNotBlank() ||
            !connected || account == null || selectedModel != chat.options.model ||
            !visible() || grant?.current() == null) return
        startTurn(item)
    }

    private fun startTurn(plan: DiagnosticPlan?) {
        if (!visible() || vm.writing) return
        val owner = actor ?: return
        val target = if (plan == null) chat else chat.copy(options = chat.options.copy(plan = false))
        val text = if (plan == null) draft.trim() else
            "按刚才核对的完整计划执行。只使用已授权的工具，遇到审批、缺失信息或未决操作时停下。"
        if (menus[target.options.model]?.permits(target.options) != true) {
            message = assistantError("MODEL_OPTIONS_CHANGED")
            return
        }
        if (text.length > 12_000) {
            message = "单条消息最多 12000 字"
            return
        }
        val selected = target.targets
        if (target.options.plan) planRoot = true
        val hosts = selected.targets.mapNotNull { it.find(vm.inventory.hosts) }
        if (hosts.size != selected.targets.size || hosts.any { !vm.available(it) }) {
            message = "连接已变化或需要解锁，请先核对所有主机。"
            return
        }
        val ticket = generation
        val prior = rebind
        val fork = branch
        if (quotes.isNotEmpty() && quoteRecipient != recipient()) {
            message = "接收方或模型已变更。请重新选择要引用的历史，当前问题没有发出。"
            return
        }
        val attached = quotes
        val requested = inspection
        if (requested?.objective == true && (target.turns.isNotEmpty() || target.options.plan ||
                text.codePointCount(0, text.length) > 4000 || !requested.valid(selected))) {
            message = "请在空白只读对话里描述单台主机的持续巡检，最多 4000 字。"
            return
        }
        val authorization = grant ?: DiagnosticGrant(owner, selected, hosts, prior?.binding ?: newId(), planRoot) {
            generation == ticket && actor == owner && visible() && !vm.writing &&
                hosts.all { vm.current(it) && vm.available(it) }
        }.also { grant = it }
        if (authorization.current() == null) {
            releaseConversation()
            message = "工作空间已失效，请再次核对目标。"
            return
        }
        message = ""
        draft = ""
        tokens = 0
        reply = ""
        prompt = text
        streaming = true
        progress = ""
        phase = "准备诊断目标"
        val earlier = prior?.id ?: previous
        inspection = null
        proposal = null
        rebind = null
        textOnlyStart = false
        branch = false
        quotes = emptyList()
        quoteRecipient = null
        running = scope.launch {
            var id: String? = null
            var finished = false
            var uncertain = false
            try {
                loadRecords()
                if (selected.access == Access.Confirm && (earlier == null || prior != null)) {
                    val principal = stableDigest(owner)
                    val unsynced = records.filter { note ->
                        note.actor == principal && note.needsInspection &&
                            note.resource == authorization.scope.resource
                    }
                    for (note in unsynced) reconcile(note) { authorization.current() != null }
                    if (unsynced.isNotEmpty()) loadRecords()
                }
                val tools = OperationsWorkspace(
                    authorization, selected, target.options, journal, HostOperations(vm),
                    records.filter { it.uncertain }, attached, requested,
                )
                workspace = tools
                val space = tools.workspace()
                val request = newId()
                id = runtime.startRegistered(space, target.options.model, text, earlier, prior, fork,
                    requested?.objective == true,
                    tools.rules(requested), { confirmInspection(tools.preview(it)) }) { goalId ->
                    tools.register(goalId, target.id, request, space)
                }
                activeId = id
                previous = null
                var last: Goal? = null
                runtime.watch(id, tools::audit) { update, approval ->
                    val goal = update.goal
                    if (goal.rootId == null || authorization.current() == null) {
                        pending = null
                        error("本轮授权已失效")
                    }
                    if (update.reset) { pending = null; question = null }
                    last = goal
                    tokens = goal.tokens.toLong()
                    val report = goal.context
                    val received = tools.returnedCount
                    progress = buildList {
                        if (report != null) {
                            add("输入估算 ${report.estimatedTokens} tokens")
                            if (report.entries.isNotEmpty()) {
                                val included = report.entries.count { it.status == dev.cmr.sdk.ContextReport.Status.INCLUDED }
                                val excerpts = report.entries.count { it.status == dev.cmr.sdk.ContextReport.Status.EXCERPTED }
                                add("资料完整 $included · 摘录 $excerpts · 跳过 ${report.entries.size - included - excerpts}")
                            }
                        }
                        if (goal.calls > 0) add("收到回执 $received · 待核对 ${goal.pending}")
                        if (goal.coreTurns > 0 || goal.objective) add(goal.coreSummary())
                        val delegated = goal.decisions.count { it.allowed && it.source == Goal.Decision.Source.TASK }
                        if (delegated > 0) add("委托准入 $delegated 次")
                    }.joinToString(" · ")
                    reply = goal.answer
                    steps = goal.plan.map { it.displayStep() }
                    pending = when {
                        approval == null -> null
                        pending?.review === approval.review -> pending
                        else -> tools.consent(approval)
                    }
                    activeTurn = goal.state == Goal.State.ACTIVE
                    question = goal.prompt?.let { p ->
                        question?.takeIf { it.ticket == p.ticket } ?: DiagnosticQuestion(goal.id, p.ticket, p.questions.map {
                            QuestionField(it.id, it.header, it.text, it.options, it.descriptions, it.allowOther)
                        })
                    }
                    paused = goal.state == Goal.State.PAUSED
                    phase = when (goal.state) {
                        Goal.State.AWAITING_INPUT -> "等待回答问题"
                        Goal.State.AWAITING_APPROVAL ->
                            if (pending?.kind == ConsentKind.Share) "等待回传决定" else "等待本机批准"
                        Goal.State.PAUSED -> assistantError(goal.reason)
                        else -> "诊断中 · ${goal.calls} 次工具请求 · ${goal.tokens} tokens" +
                            if (goal.budget.lowCalls || goal.budget.lowTime || goal.budget.lowTokens)
                                " · 余额较低" else ""
                    }
                    !goal.state.terminal() && goal.state != Goal.State.UNCERTAIN
                }
                val result = checkNotNull(last)
                uncertain = result.state == Goal.State.UNCERTAIN || result.pending > 0
                val settled = result.operations.filter { it.status != Goal.Operation.Status.PENDING }
                if (settled.isNotEmpty()) withContext(Dispatchers.IO) {
                    journal.acknowledge(settled.map { it.id }.toSet())
                }
                if (result.state == Goal.State.FINISHED && authorization.current() != null) {
                    finished = true
                    previous = id.takeIf { result.hasNativeThread }
                    val next = target.append(text, result.answer, result.receiptSummary())
                    if (result.hasNativeThread) withContext(Dispatchers.IO) { journal.completed(id, next) }
                    else runtime.unload(id)
                    chat = next
                    hasInspectionDraft = false
                    if (target.options.plan && result.proposedPlan && result.pending == 0 &&
                        result.answer.isNotBlank() && result.answer.length <= space.budget.characters / 2) {
                        proposal = DiagnosticPlan(id, result.answer, next)
                    }
                    if (tools.explanation.isNotEmpty()) message = tools.explanation
                    else if (target.options.plan && result.proposedPlan && proposal == null)
                        message = "计划过长或仍有待核对操作，无法直接执行。请缩小范围，重新规划。"
                    else if (proposal != null && hosts.isNotEmpty() && !result.businessVerified)
                        message = "计划已生成，尚未现场核实。"
                    else if (result.delivery?.status == Goal.Verification.PARTIAL && message.isEmpty())
                        message = "本轮有未完成、未回传或缺测项，请核对操作记录。"
                    try {
                        save { it.save(next) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        message = "回复已显示，本轮未能保存到加密历史。"
                    }
                } else {
                    message = if (uncertain) assistantError("RECEIPT_REQUIRED") else tools.explanation.ifEmpty { assistantError(result.reason) }
                    if (plan == null && result.calls == 0 && draft.isEmpty()) draft = text
                }
                loadRecords()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.assistantMessage()
                if (plan == null && id == null && draft.isBlank()) draft = text
            } finally {
                if (running === currentCoroutineContext().job) {
                    if (!finished) {
                        releaseConversation()
                        id?.let { if (uncertain) runtime.unload(it) else runtime.stop(it) }
                    }
                    resetGoal()
                }
            }
        }
    }

    fun resume() {
        val id = activeId ?: return
        val tools = workspace ?: return
        if (!paused || !visible() || needsReset || !streaming) return
        paused = false
        phase = "恢复当前目标"
        scope.launch {
            try {
                runtime.resume(id, tools.workspace())
            } catch (e: Exception) {
                if (activeId == id) {
                    stop()
                    message = "无法继续原目标，请核对权限与操作记录。"
                }
            }
        }
    }

    private fun resetGoal() {
        admission?.cancel()
        admission = null
        preview = null
        activeId = null
        activeTurn = false
        question = null
        steps = emptyList()
        pending = null
        workspace = null
        paused = false
        deciding = false
        running = null
        reply = ""
        prompt = ""
        streaming = false
        phase = ""
    }

    fun stop(revoke: Boolean = false) {
        previewJob?.cancel()
        if (!streaming) return
        grant?.revoke()
        decision?.cancel()
        decision = null
        running?.cancel()
        activeId?.let { runtime.stop(it, revoke) }
        releaseConversation()
        resetGoal()
        message = "已停止本轮。已交付的命令可能仍在运行，请核对操作记录。"
        if (restored && visible()) scope.launch { runCatching { loadRecords() } }
    }

    fun leave() {
        usageVersion++
        runReview = null
        checkRequest?.let(runtime::dismissCheck)
        checkRequest = null
        stop(true)
        releaseConversation()
        runtime.foreground(false)
    }

    fun changed(hosts: List<Host>) {
        if (chat.targets.targets.any { target -> hosts.any { it.id == target.id } }) {
            stop(true)
            releaseConversation()
            message = "目标已变更，本次授权已失效。请新建对话。"
        }
    }

    fun lock(keepBrowserLogin: Boolean = false) {
        generation++
        restored = false
        leave()
        loginRecovery = false
        previewJob = null
        operation?.cancel()
        operation = null
        busy = false
        phase = ""
        clearChat()
        book = AssistantBook()
        records = emptyList()
        runGroups = emptyList()
        supplement = ""
        adding = false
        chat = Discussion()
        initialized = false
        account = null
        chatGptUsage = false
        actor = null
        connected = false
        catalog = emptyList()
        menus = emptyMap()
        if (!keepBrowserLogin || login == null || callbackReady) disconnect()
    }
}

internal fun Goal.coreSummary(): String {
    val status = when (coreStatus) {
        Goal.CoreStatus.ACTIVE -> "运行中"
        Goal.CoreStatus.PAUSED -> "暂停"
        Goal.CoreStatus.BLOCKED -> "受阻"
        Goal.CoreStatus.USAGE_LIMITED -> "额度受限"
        Goal.CoreStatus.BUDGET_LIMITED -> "预算已用尽"
        Goal.CoreStatus.COMPLETE -> "已完成"
        else -> "单轮对话"
    }
    return "Codex · $status · $coreTurns 轮"
}

internal fun Goal.PlanStep.displayStep(): String = when (status) {
    Goal.PlanStep.Status.COMPLETED -> "已做 · $step"
    Goal.PlanStep.Status.IN_PROGRESS -> "进行中 · $step"
    else -> "待处理 · $step"
}

internal fun Goal.receiptSummary() = buildList {
    if (objective || coreTurns > 0) add(coreSummary())
    val result = delivery ?: return@buildList
    when (result.status) {
        Goal.Verification.PARTIAL -> add("部分完成")
        Goal.Verification.NEEDS_CONFIRMATION -> add("结论待确认")
        Goal.Verification.UNVERIFIABLE -> add("无法核实")
        Goal.Verification.VERIFIED -> add("已核对本轮巡检读数")
        else -> Unit
    }
    if (result.confirmed.isNotBlank()) add(result.confirmed)
    if (result.remaining.isNotBlank()) add(result.remaining)
}.joinToString("\n")
