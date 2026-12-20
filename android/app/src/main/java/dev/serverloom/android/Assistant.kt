package dev.serverloom.android

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class Assistant(private val vm: LoomModel, private val scope: CoroutineScope) {
    private val vault = Vault(vm.app, "assistant")
    private val prefs = vm.app.getSharedPreferences("assistant-options", Context.MODE_PRIVATE)
    private val storage = Mutex()
    private var generation = 0
    private var core: CodexRuntime? = null
    private var config = ""
    private var operation: Job? = null
    private var watcher: Job? = null
    private var loginTimer: Job? = null
    private var previewJob: Job? = null
    private var running: Job? = null
    private var round: AssistantTurn? = null
    private var restored = false
    private var initialized = false

    var book by mutableStateOf(AssistantBook())
        private set

    var chat by mutableStateOf(Discussion())
        private set

    var catalog by mutableStateOf<CoreCatalog?>(null)
        private set

    var account by mutableStateOf<String?>(null)
        private set

    var rememberLogin by mutableStateOf(prefs.getBoolean("rememberLogin", true))
        private set

    var loginRecovery by mutableStateOf(false)
        private set

    var login by mutableStateOf<CoreLogin?>(null)
        private set

    var connected by mutableStateOf(false)
        private set

    var pending by mutableStateOf<Consent?>(null)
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
    var quota by mutableStateOf("")
        private set

    var tokens by mutableLongStateOf(0)
        private set

    var busy by mutableStateOf(false)
        private set

    var streaming by mutableStateOf(false)
        private set

    val canSend
        get() =
            !busy &&
                !streaming &&
                connected &&
                restored &&
                account != null &&
                catalog != null &&
                draft.isNotBlank()

    val needsReset
        get() = chat.targets.targets.any { it.find(vm.inventory.hosts) == null }

    fun open(debugConfig: String = config) {
        if (!vm.interactive || busy) return
        val request = login
        if (request?.expired(SystemClock.elapsedRealtime()) == true) return expireLogin()
        val approved = request?.approved == true
        if (!approved && connected && restored && catalog != null) return
        if (approved) clearLogin()
        action(if (approved) "正在确认网页登录" else "启动 Codex") {
            if (!restored) {
                book = storage.withLock {
                    withContext(Dispatchers.IO) { AssistantBook.read(vault.load()) }
                }
                restored = true
                if (!initialized) chat = chat.copy(options = book.options)
            }
            if (!connected) {
                config = debugConfig
                val saved = if (rememberLogin) SavedLogin(vm.app, config.isNotEmpty()) else null
                loginRecovery = false
                if (saved?.exists == true) phase = "正在恢复登录"
                try {
                    saved.during(SavedLogin.Operation.Start) {
                        val runtime = CodexRuntime.open(vm.app, config, saved)
                        core = runtime
                        watcher = scope.launch { observe(runtime) }
                        refreshAccount(runtime)
                        check(core === runtime && runtime.alive) { "Codex 已停止，请重新连接" }
                        connected = true
                    }
                } catch (e: CancellationException) {
                    saved?.closed()
                    throw e
                } catch (e: Exception) {
                    loginRecovery = saved?.exists == true
                    disconnect()
                    saved?.closed()
                    throw e
                }
            } else if (approved) {
                confirmAccount(checkNotNull(core), "chatgpt")
            } else if (request == null) {
                val runtime = checkNotNull(core)
                runtime.savedLogin.during(SavedLogin.Operation.Use) { refreshAccount(runtime) }
            }
            loadModels()
        }
    }

    private fun action(label: String, block: suspend () -> Unit) {
        if (busy || streaming || vm.locked) return
        val ticket = generation
        busy = true
        phase = label
        message = ""
        operation = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == ticket) message = e.present()
            } finally {
                if (generation == ticket) {
                    busy = false
                    phase = ""
                    operation = null
                    resumeLogin()
                }
            }
        }
    }

    private suspend fun observe(runtime: CodexRuntime) {
        try {
            for (event in runtime.events) {
                if (runtime !== core) return
                val p = event.optJSONObject("params") ?: JSONObject()
                when (event.optString("method")) {
                    "account/login/completed" -> {
                        val request = login ?: continue
                        if (request.expired(SystemClock.elapsedRealtime())) {
                            expireLogin()
                            return
                        }
                        when (request.complete(p)) {
                            true -> {
                                if (!vm.interactive) runtime.savedLogin?.holdCallback()
                                resumeLogin()
                            }
                            false -> {
                                clearLogin()
                                message = "网页登录未完成或已取消，可重新登录"
                            }
                            null -> Unit
                        }
                    }
                    "account/rateLimits/updated" ->
                        if (account != null && !vm.locked) quota = quotaLabel(p)
                    else ->
                        if (round?.push(event) != true && event.has("id"))
                            runtime.reply(event.get("id"), null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            runtime.close()
        } finally {
            if (core === runtime) {
                round?.disconnect()
                stop()
                disconnect()
                if (!vm.locked) message = "Codex 已停止，请重新连接"
            }
        }
    }

    fun remember(value: Boolean) {
        if (
            busy || streaming || account != null || login != null || !vm.interactive ||
                !connected || rememberLogin == value
        ) return
        prefs.edit { putBoolean("rememberLogin", value) }
        rememberLogin = value
        disconnect()
        open(config)
    }

    fun forgetLogin() = action("清除本机登录") {
        if (!loginRecovery || connected) return@action
        SavedLogin(vm.app, config.isNotEmpty()).forget()
        loginRecovery = false
        message = "已清除本机登录，请重新连接"
    }

    private suspend fun confirmAccount(runtime: CodexRuntime, expected: String) {
        try {
            runtime.savedLogin.during(SavedLogin.Operation.Confirm) {
                refreshAccount(runtime, expected)
            }
        } catch (e: Exception) {
            if (core === runtime) disconnect()
            throw e
        }
    }

    private suspend fun refreshAccount(runtime: CodexRuntime, expected: String? = null) {
        val result = runtime.request("account/read", obj("refreshToken" to false))
        val user = result.optJSONObject("account")
        if (expected != null && user?.opt("type") != expected) {
            error(if (expected == "chatgpt") "暂时无法确认 ChatGPT 账号，请重新连接后再试" else "未能载入 API Key")
        }
        val current = accountLabel(user)
        if (current == null && runtime.savedLogin?.exists == true) {
            if (core === runtime && connected) {
                disconnect()
                loginRecovery = true
            }
            error("已保存的登录不可用，请重新连接或清除本机登录后重试")
        }
        account =
            if (
                BuildConfig.DEBUG &&
                    !result.optBoolean("requiresOpenaiAuth", true) &&
                    current == null
            )
                "本地测试"
            else current
    }

    private suspend fun loadModels() {
        val runtime = checkNotNull(core)
        // While the browser is open, a callback may write a new login at any time.
        val loaded =
            if (account == null) runtime.catalog()
            else runtime.savedLogin.during(SavedLogin.Operation.Use) { runtime.catalog() }
        catalog = loaded
        chat = chat.copy(options = loaded.checked(chat.options))
    }

    fun refresh() =
        action("刷新账号") {
            val runtime = checkNotNull(core)
            runtime.savedLogin.during(SavedLogin.Operation.Use) { refreshAccount(runtime) }
            loadModels()
        }

    fun checkQuota() =
        action("查询额度") {
            val runtime = checkNotNull(core)
            quota = runtime.savedLogin.during(SavedLogin.Operation.Use) {
                quotaLabel(runtime.request("account/rateLimits/read")).ifBlank {
                    "当前账户未提供额度数据"
                }
            }
        }

    private fun clearLogin() {
        login = null
        loginTimer?.cancel()
        loginTimer = null
    }

    private fun disconnect() {
        clearLogin()
        watcher?.cancel()
        watcher = null
        core?.close()
        core = null
        connected = false
        account = null
        catalog = null
        quota = ""
    }

    fun browserLogin() {
        if (!vm.interactive || account != null || login != null) return
        action("正在准备网页登录") {
            val runtime = checkNotNull(core)
            try {
                val result = runtime.request("account/login/start", obj("type" to "chatgpt"))
                val pending = CoreLogin.read(result, SystemClock.elapsedRealtime())
                login = pending
                loginTimer = scope.launch {
                    delay(CoreLogin.TIMEOUT_MS)
                    if (login === pending) expireLogin()
                }
            } catch (e: Exception) {
                // A failed start may have left Core waiting on a callback we cannot use.
                if (core === runtime) disconnect()
                throw e
            }
        }
    }

    private fun expireLogin() {
        disconnect()
        message = "网页登录已超时，请重新连接后再试"
    }

    fun launchLogin(pending: CoreLogin, reopen: Boolean = false, launch: (String) -> Unit) {
        if (login !== pending || !vm.interactive || vm.page != Page.Assistant) return
        if (pending.expired(SystemClock.elapsedRealtime())) return expireLogin()
        val url = pending.takeUrl(reopen) ?: return
        try {
            launch(url)
        } catch (_: RuntimeException) {
            cancelLogin("无法打开登录页，请检查默认浏览器后重试")
        }
    }

    // A callback may arrive while the browser is still on top or while the vault is
    // locked. Only refresh the account once this app is active and unlocked again.
    private fun resumeLogin() {
        if (login?.approved == true && vm.interactive) open()
    }

    fun cancelLogin(failure: String = "") =
        action("取消网页登录") {
            val id = login?.id ?: return@action
            clearLogin()
            val runtime = checkNotNull(core)
            try {
                val result = runtime.request("account/login/cancel", obj("loginId" to id), 5_000)
                // A completion racing with cancel must not leave an authenticated Core.
                if (result.opt("status") != "canceled") disconnect()
            } catch (e: Exception) {
                if (core === runtime) disconnect()
                throw e
            }
            message = failure
        }

    fun apiLogin(value: String) =
        action("连接账号") {
            require(
                account == null &&
                    login == null &&
                    value.length in 10..1024 &&
                    value.all { it.code in 33..126 }
            ) {
                "请核对 API Key 格式"
            }
            val runtime = checkNotNull(core)
            try {
                runtime.request("account/login/start", obj("type" to "apiKey", "apiKey" to value))
                confirmAccount(runtime, "apiKey")
            } catch (e: Exception) {
                if (core === runtime) disconnect()
                throw e
            }
            loadModels()
        }

    fun logout() =
        action("退出账号") {
            val runtime = checkNotNull(core)
            try {
                withContext(NonCancellable) {
                    runtime.savedLogin.during(SavedLogin.Operation.Logout) {
                        try {
                            runtime.request("account/logout", timeout = 10_000)
                        } catch (_: Exception) {
                            error("已退出本机账号，未能确认服务端退出状态")
                        }
                    }
                }
            } finally {
                if (core === runtime) {
                    clearChat()
                    disconnect()
                }
            }
        }

    private fun clearChat() {
        hasInspectionDraft = false
        chat = Discussion(options = chat.options)
        draft = ""
        reply = ""
        prompt = ""
        tokens = 0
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
            chat = chat.copy(targets = CoreScope(hosts.map { it.binding() }, Access.Monitor))
        draft = summary
        vm.navigate(Page.Assistant)
    }

    fun choose(target: CoreScope, options: CoreOptions) {
        if (busy || streaming || (chat.turns.isNotEmpty() && target != chat.targets)) return
        if (hasInspectionDraft && target.targets != chat.targets.targets) {
            message = "巡检草稿中的 S1 已绑定主机，请新建对话后更换"
            return
        }
        if (target.targets.any { it.find(vm.inventory.hosts) == null }) {
            message = "目标已变化，请重新选择"
            return
        }
        chat = chat.copy(targets = target, options = catalog?.checked(options) ?: options)
        initialized = true
        message = ""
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
        chat = chat.copy(targets = CoreScope(listOf(host.binding()), Access.Monitor))
        draft = text
        hasInspectionDraft = true
        return true
    }

    fun restore(item: Discussion) {
        if (busy || streaming || item !in book.history) return
        clearChat()
        chat = item.copy(options = catalog?.checked(item.options) ?: item.options)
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

    private suspend fun review(value: Consent): String? {
        check(pending == null && vm.interactive && vm.page == Page.Assistant)
        pending = value
        return try {
            withTimeoutOrNull(120_000L) { value.response.await() }
        } finally {
            if (pending === value) pending = null
            value.response.cancel()
        }
    }

    fun respond(item: Consent, answer: String?) {
        if (item !== pending) return
        if (
            answer != null &&
                (!vm.interactive ||
                    vm.page != Page.Assistant ||
                    vm.writing ||
                    needsReset ||
                    (item.target != null && !vm.current(item.target)))
        ) {
            item.response.complete(null)
            return
        }
        item.response.complete(answer)
    }

    fun send() {
        if (!canSend || !vm.interactive || vm.page != Page.Assistant || vm.writing) return
        val runtime = core ?: return
        val target = chat
        val text = draft.trim()
        if (text.length > 12000) {
            message = "单条消息最多 12000 字"
            return
        }
        if (needsReset) {
            message = "会话中的连接已变化，请新建对话"
            return
        }
        if (target.options != catalog?.checked(target.options)) {
            message = "模型列表已变化，请重新选择"
            return
        }
        if (
            target.targets.targets.any { it.find(vm.inventory.hosts)?.let(vm::available) != true }
        ) {
            message = "请先在目标设置中解锁所有主机"
            return
        }
        val ticket = generation
        fun current() =
            generation == ticket &&
                vm.interactive &&
                vm.page == Page.Assistant &&
                !vm.writing &&
                core === runtime &&
                chat.id == target.id &&
                !needsReset &&
                streaming
        message = ""
        draft = ""
        tokens = 0
        reply = ""
        prompt = text
        streaming = true
        phase = "准备受限会话"
        val progress = { s: String -> if (current()) phase = s }
        val tools =
            AssistantTools(
                vm,
                target.targets.effective(target.options.plan),
                ::current,
                ::review,
                { decision -> save { it.log(decision) } },
                progress,
            )
        val task =
            AssistantTurn(
                runtime,
                target,
                text,
                tools,
                ::current,
                ::review,
                { if (current()) reply = it },
                progress,
                { if (current()) tokens = it },
            )
        round = task
        running = scope.launch {
            try {
                val result = runtime.savedLogin.during(SavedLogin.Operation.Use) { task.run() }
                if (current()) {
                    val next = target.append(text, result)
                    chat = next
                    hasInspectionDraft = false
                    reply = ""
                    prompt = ""
                    try {
                        save { it.save(next) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        message = "回复已显示，本轮未能保存到加密历史"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current()) message = e.present()
            } finally {
                if (round === task) {
                    if (prompt.isNotEmpty() && draft.isEmpty()) draft = prompt
                    prompt = ""
                    reply = ""
                    pending = null
                    streaming = false
                    running = null
                    round = null
                    phase = ""
                }
            }
        }
    }

    fun stop() {
        previewJob?.cancel()
        if (!streaming) return
        running?.cancel()
        pending?.response?.cancel()
        pending = null
        phase = "正在停止"
        message = "本轮已停止。已提交的远端操作可能仍在运行，请先核实。"
    }

    fun changed(hosts: List<Host>) {
        if (chat.targets.targets.any { binding -> hosts.any { it.id == binding.id } }) {
            stop()
            message = "目标已变更，本次授权已失效。请新建对话。"
        }
    }

    fun lock(keepBrowserLogin: Boolean = false) {
        generation++
        loginRecovery = false
        previewJob?.cancel()
        previewJob = null
        running?.cancel()
        pending?.response?.cancel()
        pending = null
        operation?.cancel()
        operation = null
        round = null
        running = null
        busy = false
        streaming = false
        phase = ""
        clearChat()
        book = AssistantBook()
        chat = Discussion()
        initialized = false
        restored = false
        account = null
        catalog = null
        quota = ""
        if (!keepBrowserLogin || login == null) disconnect()
    }
}
