package dev.serverloom.android

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class Assistant(private val vm: LoomModel, private val scope: CoroutineScope) {
    private val vault = Vault(vm.app, "assistant")
    private val storage = Mutex()
    private var generation = 0
    private var core: CodexRuntime? = null
    private var operation: Job? = null
    private var watcher: Job? = null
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

    fun open(debugConfig: String = "") {
        if (vm.locked || !vm.ready || busy || (connected && restored && catalog != null)) return
        action("启动 Codex") {
            if (!restored) {
                book = storage.withLock {
                    withContext(Dispatchers.IO) { AssistantBook.read(vault.load()) }
                }
                restored = true
                if (!initialized) chat = chat.copy(options = book.options)
            }
            if (!connected) {
                val runtime = CodexRuntime.open(vm.app, debugConfig)
                core = runtime
                connected = true
                watcher = scope.launch { observe(runtime) }
            }
            refreshAccount(checkNotNull(core))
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
                        val request = login
                        if (request != null && request.id == p.optString("loginId")) {
                            login = null
                            if (p.optBoolean("success")) {
                                if (!vm.locked) refresh()
                            } else message = "设备登录未完成或已取消，可重新登录"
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
                core = null
                connected = false
                account = null
                catalog = null
                login = null
                quota = ""
                if (!vm.locked) message = "Codex 已停止，请重新连接"
            }
        }
    }

    private suspend fun refreshAccount(runtime: CodexRuntime) {
        val result = runtime.request("account/read", obj("refreshToken" to false))
        val current = accountLabel(result.optJSONObject("account"))
        account =
            if (
                BuildConfig.DEBUG &&
                    !result.optBoolean("requiresOpenaiAuth", true) &&
                    current == null
            )
                "本地测试"
            else current
        if (account != null) login = null
    }

    private suspend fun loadModels() {
        val loaded = checkNotNull(core).catalog()
        catalog = loaded
        chat = chat.copy(options = loaded.checked(chat.options))
    }

    fun refresh() =
        action("刷新账号") {
            refreshAccount(checkNotNull(core))
            loadModels()
        }

    fun checkQuota() =
        action("查询额度") {
            quota =
                quotaLabel(checkNotNull(core).request("account/rateLimits/read")).ifBlank {
                    "当前账户未提供额度数据"
                }
        }

    fun deviceLogin() =
        action("申请设备码") {
            val runtime = checkNotNull(core)
            check(account == null && login == null)
            val result = runtime.request("account/login/start", obj("type" to "chatgptDeviceCode"))
            try {
                login = CoreLogin.read(result)
            } catch (e: Exception) {
                runtime.close()
                throw e
            }
        }

    fun cancelLogin() =
        action("取消设备登录") {
            val id = login?.id ?: return@action
            login = null
            val runtime = checkNotNull(core)
            try {
                runtime.request("account/login/cancel", obj("loginId" to id))
                refreshAccount(runtime)
            } catch (e: Exception) {
                runtime.close()
                throw e
            }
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
            runtime.request("account/login/start", obj("type" to "apiKey", "apiKey" to value))
            refreshAccount(runtime)
            check(account != null) { "未能载入 API Key" }
            loadModels()
        }

    fun logout() =
        action("退出账号") {
            val runtime = checkNotNull(core)
            try {
                runtime.request("account/logout", timeout = 10_000)
            } finally {
                account = null
                login = null
                quota = ""
                clearChat()
                core = null
                connected = false
                catalog = null
                watcher?.cancel()
                runtime.close()
            }
        }

    private fun clearChat() {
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
        if (target.targets.any { it.find(vm.inventory.hosts) == null }) {
            message = "目标已变化，请重新选择"
            return
        }
        chat = chat.copy(targets = target, options = catalog?.checked(options) ?: options)
        initialized = true
        message = ""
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
                val result = task.run()
                if (current()) {
                    val next = target.append(text, result)
                    chat = next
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

    fun lock(keepDeviceFlow: Boolean = false) {
        generation++
        running?.cancel()
        pending?.response?.cancel()
        pending = null
        operation?.cancel()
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
        if (!keepDeviceFlow || login == null) {
            watcher?.cancel()
            core?.close()
            core = null
            login = null
            connected = false
        }
    }
}
