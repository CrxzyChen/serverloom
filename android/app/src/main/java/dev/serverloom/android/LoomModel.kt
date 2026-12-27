package dev.serverloom.android

import android.app.Application
import android.app.KeyguardManager
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import mobilecore.Link
import mobilecore.Mobilecore
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun <T> Link.io(call: Link.() -> T): T =
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { close() }
            if (continuation.isActive) continuation.resumeWith(runCatching { call() })
        }
    }

internal fun Exception.present(): String =
    when (this) {
        is android.system.ErrnoException,
        is java.io.IOException -> "文件读写失败，请核对文件权限和剩余空间"
        is java.security.GeneralSecurityException -> "系统未能解锁凭据，原有数据已保留"
        is org.json.JSONException -> "无法识别数据格式"
        else ->
            message?.takeIf { it.length <= 180 && it.any { c -> c.code in 0x4e00..0x9fff } }
                ?: "操作未完成，请检查连接和配置"
    }

internal class LoomModel(val app: Application) : AndroidViewModel(app) {
    val updates = AndroidUpdates(app, viewModelScope)
    val vault = Vault(app, "inventory")
    private val snapshots = Vault(app, "snapshots")
    private val cacheAccess = Mutex()
    var inventory by mutableStateOf(Inventory())
        private set

    var ready by mutableStateOf(false)
        private set

    var storageError by mutableStateOf("")
        private set

    private fun privateData() =
        vault.exists ||
            Vault(app, "notifications").exists ||
            Vault(app, "assistant").exists ||
            Vault(app, OPERATION_VAULT).exists ||
            app.getSharedPreferences(ASSISTANT_PREFERENCES, android.content.Context.MODE_PRIVATE)
                .getBoolean("remember", false) ||
            Vault(app, FILE_DRAFTS).exists ||
            Vault(app, JOURNAL).exists ||
            Vault(app, "patrol").exists ||
            Vault(app, SERVICE_VAULT).exists

    var locked by mutableStateOf(privateData() && secured())
        private set

    var page by mutableStateOf(Page.Fleet)
        private set

    var targetId by mutableStateOf<String?>(null)
        private set

    val target
        get() = inventory.hosts.firstOrNull { it.id == targetId }

    var group by mutableStateOf<String?>(null)
    var search by mutableStateOf("")
    var favoritesOnly by mutableStateOf(false)
    var error by mutableStateOf("")
    var notice by mutableStateOf("")
    var writing by mutableStateOf(false)
        private set

    var incoming by mutableStateOf<Uri?>(null)
    var preview by mutableStateOf<List<ImportRow>>(emptyList())
        private set

    var previewBusy by mutableStateOf(false)
        private set

    var scanning by mutableStateOf(false)
        private set
    var pairingCode by mutableStateOf("")
        private set
    private var lanReceiver: mobilecore.LanReceiver? = null

    var previewAt = 0L
        private set

    var importSnapshot: Inventory? = null
        private set

    var unlockId by mutableStateOf<String?>(null)
    var intended: (() -> Unit)? = null
    private val passwords = mutableStateMapOf<String, CharArray>()
    val statuses = mutableStateMapOf<String, Status>()
    val checking = mutableStateListOf<String>()
    var groupRunning by mutableStateOf(false)
        private set

    private var inspection: Job? = null
    private var review: Job? = null
    private var expire: Job? = null
    private var background: Job? = null
    private var chartJob: Job? = null
    private var lockPending = false
    @Volatile private var isForeground = true
    val interactive
        get() = isForeground && ready && !locked

    var chart by mutableStateOf<Curve?>(null)
        private set

    var chartTarget by mutableStateOf<ChartTarget?>(null)
        private set

    var chartMessage by mutableStateOf("")
        private set

    var chartBusy by mutableStateOf(false)
        private set

    var historicalInterfaces by mutableStateOf<List<String>>(emptyList())
        private set

    val files = RemoteFiles(this, viewModelScope)
    val shell = Terminals(this, viewModelScope)
    val alerts = Alerts(this, viewModelScope)
    val services = ServiceMonitor(this, viewModelScope)
    val assistant = Assistant(this, viewModelScope)
    val visibleHosts
        get() =
            inventory.hosts.filter {
                (group == null || it.group == group) &&
                    (search.isBlank() ||
                        listOf(it.name, it.group, it.address).any { text ->
                            text.contains(search.trim(), ignoreCase = true)
                        })
            }

    init {
        if (!locked) load()
    }

    fun secured() = app.getSystemService(KeyguardManager::class.java).isDeviceSecure

    fun authenticated() {
        if (locked) {
            locked = false
            load()
        }
    }

    private fun load() {
        storageError = ""
        viewModelScope.launch {
            try {
                val (data, cached) =
                    withContext(Dispatchers.IO) {
                        val saved = vault.load()
                        val data = saved?.let(Inventory::read) ?: Inventory()
                        if (saved?.optInt("schema") == 1) vault.save(data.json())
                        data to
                            cacheAccess.withLock {
                                runCatching { readSnapshots(data.hosts, snapshots.load()) }
                                    .getOrDefault(emptyMap())
                            }
                    }
                if (locked) return@launch
                inventory = data
                statuses.putAll(cached)
                ready = true
                if (page == Page.Assistant) assistant.open()
                services.follows.load()
                alerts.refresh()
                withContext(Dispatchers.IO) {
                    runCatching { Patrol.reconcile(app) }
                    runCatching { ServiceMonitoring.reconcile(app) }
                }
            } catch (_: Exception) {
                storageError = "无法解密或读取台账。已停用写入，原文件已保留。"
            }
        }
    }

    fun retryLoad() {
        if (!locked && !ready) load()
    }

    private fun persistSnapshots() {
        if (!ready || locked) return
        val hosts = inventory.hosts
        val values = statuses.toMap()
        viewModelScope.launch {
            try {
                cacheAccess.withLock {
                    withContext(Dispatchers.IO) { snapshots.save(encodeSnapshots(hosts, values)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!locked) notice = "离线读数未保存，请核对可用空间"
            }
        }
    }

    fun pause() {
        if (lanReceiver != null) clearImport()
        services.close()
        services.follows.pause()
        isForeground = false
        alerts.cancelProbe()
        assistant.leave()
        files.drafts.flush()
        if (files.changing || files.following) files.cancel()
        stopGroup()
        chartJob?.cancel()
        chartBusy = false
        background?.cancel()
        background = viewModelScope.launch {
            delay(60_000)
            lock(keepBrowserLogin = true)
        }
    }

    fun resume() {
        isForeground = true
        background?.cancel()
        if (ready && !locked) {
            if (page == Page.Assistant || assistant.login != null) assistant.open()
            alerts.refresh()
        }
    }

    fun lock() = lock(keepBrowserLogin = false)

    private fun lock(keepBrowserLogin: Boolean) {
        services.close()
        services.follows.pause()
        updates.close()
        alerts.cancelProbe()
        assistant.lock(keepBrowserLogin)
        if (writing) {
            lockPending = true
            return
        }
        stopGroup()
        resetHistory()
        clearImport()
        files.close()
        shell.closeAll()
        unlockId = null
        intended = null
        passwords.values.forEach { it.fill(' ') }
        passwords.clear()
        targetId = null
        if (page != Page.Assistant || assistant.login == null) page = Page.Fleet
        statuses.clear()
        error = ""
        notice = ""
        search = ""
        favoritesOnly = false
        group = null
        alerts.hide()
        if (secured() && privateData()) {
            services.follows.hide()
            inventory = Inventory()
            ready = false
            locked = true
        }
    }

    fun navigate(next: Page, host: Host? = null) {
        services.close()
        if (next != Page.Events) alerts.focusNotice()
        if (page == Page.Assistant && next != Page.Assistant) assistant.leave()
        if (page != next) notice = ""
        if (page == Page.Files && next != Page.Files) files.close()
        if (page == Page.Import && next != Page.Import) clearImport()
        if (page == Page.Updates && next != Page.Updates) updates.close()
        if (page == Page.Overview && next != Page.Overview) resetHistory()
        if (next == Page.Edit || next == Page.Import || host != null) targetId = host?.id
        if (next in listOf(Page.Fleet, Page.Events, Page.Sessions, Page.Settings, Page.Assistant))
            targetId = null
        page = next
        // A lock and rapid return can occur in the same Compose frame. In that case
        // the old screen never leaves composition and a launch effect would not rerun.
        if (next == Page.Assistant) assistant.open()
        if (next == Page.Updates) updates.restore()
        if (next == Page.Events || next == Page.Patrol) alerts.refresh()
    }

    fun back() {
        when (page) {
            Page.Files -> if (!files.back()) navigate(Page.Overview, target)
            Page.Terminal -> navigate(Page.Sessions)
            Page.Edit,
            Page.Import ->
                if (target == null) navigate(Page.Fleet) else navigate(Page.Overview, target)
            Page.Pair -> navigate(Page.Events)
            Page.Export, Page.Updates -> navigate(Page.Settings)
            Page.Patrol -> navigate(Page.Events)
            else -> navigate(Page.Fleet)
        }
    }

    fun openOverview(h: Host) {
        navigate(Page.Overview, h)
        if (
            available(h) &&
                !groupRunning &&
                !checking.contains(h.id) &&
                statuses[h.id]?.expired(nowSeconds()) != false
        )
            inspect(listOf(h))
    }

    private fun write(next: Inventory, after: () -> Unit) {
        if (!ready || locked || writing) return
        writing = true
        viewModelScope.launch {
            try {
                check(next.hosts.distinctBy { it.endpoint }.size == next.hosts.size) {
                    "主机、端口和用户相同的连接已存在"
                }
                check(next.hosts.size <= 500) { "本机台账最多 500 台" }
                val endpoints = next.hosts.groupBy { it.host to it.port }
                check(
                    endpoints.values.none { same ->
                        same.any { a -> same.any { a.conflictsWith(it) } }
                    }
                ) {
                    "同一主机与端口绑定了冲突的指纹，请先核实"
                }
                withContext(Dispatchers.IO) {
                    Patrol.writeInventory(app, next) { vault.save(next.json()) }
                }
                val invalidated =
                    inventory.hosts.filter { old ->
                        next.hosts.none { it.id == old.id && it.revision == old.revision }
                    }
                if (invalidated.isNotEmpty()) {
                    services.close()
                    alerts.cancelProbe()
                    stopGroup()
                    assistant.changed(invalidated)
                    invalidated.forEach { old ->
                        statuses.remove(old.id)
                        passwords.remove(old.id)?.fill(' ')
                        shell.closeHost(old.id)
                        if (old.id == files.host?.id) files.close()
                    }
                }
                inventory = next
                if (invalidated.isNotEmpty()) services.follows.prune()
                if (invalidated.isNotEmpty()) persistSnapshots()
                if (group != null && next.hosts.none { it.group == group }) group = null
                after()
            } catch (e: Exception) {
                error = e.present()
            } finally {
                writing = false
                if (lockPending) {
                    lockPending = false
                    lock()
                }
            }
        }
    }

    fun saveHost(host: Host, passphrase: String) {
        val next =
            if (inventory.hosts.any { it.id == host.id })
                inventory.hosts.map { if (it.id == host.id) host else it }
            else inventory.hosts + host
        write(inventory.copy(hosts = next)) {
            if (host.encrypted && passphrase.isNotEmpty())
                passwords.put(host.id, passphrase.toCharArray())?.fill(' ')
            navigate(Page.Overview, host)
            notice = "连接已保存在本机"
        }
    }

    fun remove(h: Host) {
        if (!current(h)) return
        write(inventory.copy(hosts = inventory.hosts.filterNot { it.id == h.id })) {
            navigate(Page.Fleet)
            notice = "已删除本机连接「${h.name}」"
        }
    }

    fun setLimits(metrics: List<Metric>) {
        if (metrics.all { it.validate() })
            write(inventory.copy(metrics = metrics)) { notice = "手动巡检阈值已更新" }
    }

    fun clearImport() {
        review?.cancel()
        review = null
        expire?.cancel()
        lanReceiver?.close()
        lanReceiver = null
        pairingCode = ""
        scanning = false
        previewBusy = false
        preview = emptyList()
        incoming = null
        importSnapshot = null
    }

    fun reviewImport(phrase: String) {
        val uri = incoming ?: return
        if (previewBusy || scanning) return
        reviewBundle { snapshot, keyTarget ->
            withContext(Dispatchers.IO) {
                val bytes = app.readBounded(uri, 12 * 1024 * 1024)
                try {
                    vault.preview(bytes, phrase, snapshot, keyTarget)
                } finally {
                    bytes.fill(0)
                }
            }
        }
    }

    fun scanMigration(host: Host? = null) {
        if (locked || !ready || writing || previewBusy) return
        clearImport()
        navigate(Page.Import, host)
        scanning = true
    }

    fun receiveMigration(value: String) {
        if (!scanning || page != Page.Import || locked || !isForeground || previewBusy) return
        val receiver = Mobilecore.newLanReceiver()
        lanReceiver = receiver
        reviewBundle { snapshot, keyTarget ->
            pairingCode = withContext(Dispatchers.IO) { receiver.connect(value) }
            withContext(Dispatchers.IO) {
                val decoded = receiver.receive()
                ensureActive()
                vault.previewDecoded(decoded, snapshot, keyTarget)
            }
        }
    }

    private fun reviewBundle(read: suspend (Inventory, Host?) -> List<ImportRow>) {
        previewBusy = true
        val snapshot = inventory
        val keyTarget = if (page == Page.Import) target else null
        review = viewModelScope.launch {
            try {
                check(page == Page.Import && (targetId == null || keyTarget != null)) { "原连接已变化，请重新选择" }
                val result = read(snapshot, keyTarget)
                importSnapshot = snapshot
                previewAt = android.os.SystemClock.elapsedRealtime()
                preview = result
                expire = viewModelScope.launch {
                    delay(300_000)
                    clearImport()
                    error = "预览已超时，请重新选择连接包"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.present()
            } finally {
                if (isActive) {
                    lanReceiver?.close()
                    lanReceiver = null
                    scanning = false
                    pairingCode = ""
                    previewBusy = false
                }
            }
        }
    }

    fun commitImport(ids: Set<String>, trust: Boolean) {
        val selected = preview.filter { it.host.id in ids }
        val keyTarget = if (page == Page.Import) target else null
        val single = selected.singleOrNull()
        if (
            selected.isEmpty() ||
                selected.any { it.conflict } ||
                (keyTarget != null &&
                    (single == null || single.duplicate != keyTarget || !single.suppliesMissingKey)) ||
                (!trust && selected.any { it.host.pins.isNotEmpty() })
        ) {
            error = "请检查选择项与指纹"
            return
        }
        if (
            inventory !== importSnapshot ||
                android.os.SystemClock.elapsedRealtime() - previewAt > 300_000
        ) {
            clearImport()
            error = "台账已变化或预览已超时，请重新选择"
            return
        }
        val inserted = selected.associateBy { it.host.id }
        val next =
            inventory.hosts.map { inserted[it.id]?.host ?: it } +
                selected.filter { it.duplicate == null }.map { it.host }
        write(inventory.copy(hosts = next)) {
            if (keyTarget != null) {
                navigate(Page.Overview, selected.single().host)
                notice = "已补充私钥"
                return@write
            }
            search = ""
            group = null
            navigate(Page.Fleet)
            val missingKeys = selected.count { it.host.keyBox.isEmpty() }
            notice =
                "已导入 ${selected.size} 台连接" + if (missingKeys > 0) "，其中 $missingKeys 台需绑定私钥" else ""
        }
    }

    fun available(h: Host) = h.missing == null && (!h.encrypted || passwords.containsKey(h.id))

    fun requireAuth(h: Host, task: () -> Unit) {
        when {
            h.missing != null -> navigate(Page.Edit, h)
            !available(h) -> {
                intended = task
                unlockId = h.id
            }
            else -> task()
        }
    }

    fun unlock(h: Host, phrase: String) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val data = vault.openIdentity(h)
                    try {
                        Mobilecore.publicIdentity(data, phrase)
                    } finally {
                        data.fill(0)
                    }
                }
                if (locked || h.id != unlockId || !current(h)) return@launch
                passwords[h.id] = phrase.toCharArray()
                unlockId = null
                val start = intended
                intended = null
                start?.invoke()
            } catch (e: Exception) {
                error = e.present()
            }
        }
    }

    fun current(h: Host) = !locked && h in inventory.hosts

    suspend fun connect(h: Host): Link {
        check(isForeground && current(h)) { "目标已变更或应用不在前台" }
        check(available(h)) { "请先在本机配置并解锁连接" }
        val phrase = passwords[h.id]?.concatToString().orEmpty()
        val link = Mobilecore.newLink(h.target().toString())
        try {
            link.io {
                val raw = vault.openIdentity(h)
                try {
                    connect(raw, phrase)
                } finally {
                    raw.fill(0)
                }
            }
            check(current(h) && isForeground) { "会话目标已变化，请重连" }
            return link
        } catch (e: Throwable) {
            link.close()
            throw e
        }
    }

    fun stopGroup() {
        inspection?.cancel()
        inspection = null
        checking.forEach { statuses[it] = Status("cancelled", "本次检查已取消").fallback(statuses[it]) }
        if (groupRunning) persistSnapshots()
        checking.clear()
        groupRunning = false
    }

    suspend fun readStatus(h: Host): Status =
        when {
            !available(h) ->
                Status("unconfigured", h.missing ?: "需先解锁私钥")
            else ->
                try {
                    withTimeout(10_000) {
                        val link = connect(h)
                        try {
                            Status.read(
                                JSONObject(link.io { status() })
                            )
                        } finally {
                            link.close()
                        }
                    }
                } catch (_: TimeoutCancellationException) {
                    Status("timeout", "10 秒内未获得响应，未确认主机状态")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Status("failed", e.present())
                }
        }

    fun inspect(hosts: List<Host>) {
        if (groupRunning || alerts.probing != null || hosts.isEmpty() || !isForeground) return
        groupRunning = true
        val batch = hosts.toList()
        checking.addAll(batch.map { it.id })
        inspection = viewModelScope.launch {
            val pool = Semaphore(3)
            try {
                coroutineScope {
                    batch.forEach { h ->
                        launch {
                            pool.withPermit {
                                val result = readStatus(h)
                                ensureActive()
                                if (current(h)) statuses[h.id] = result.fallback(statuses[h.id])
                                checking.remove(h.id)
                            }
                        }
                    }
                }
            } finally {
                if (isActive) {
                    checking.clear()
                    groupRunning = false
                    persistSnapshots()
                }
            }
        }
    }

    fun resetHistory() {
        chartJob?.cancel()
        chartBusy = false
        chart = null
        chartTarget = null
        historicalInterfaces = emptyList()
        chartMessage = ""
    }

    fun history(h: Host, metric: String, device: String, duration: Long, end: Long = nowSeconds()) {
        chartJob?.cancel()
        val request = ChartTarget(h, metric, device, duration, end)
        chartTarget = request
        chartBusy = true
        chartMessage = ""
        chart = null
        chartJob = viewModelScope.launch {
            try {
                val link = connect(h)
                try {
                    val network = metric == "rx" || metric == "tx"
                    if (network)
                        historicalInterfaces = JSONArray(link.io { interfaces() }).strings()
                    val chosen =
                        if (network && device.isBlank())
                            historicalInterfaces.firstOrNull() ?: error("此时段没有可选择的网卡")
                        else device
                    val result = link.io { history(metric, chosen, end - duration, end) }
                    if (current(h) && chartTarget == request) {
                        chart = Curve.read(JSONObject(result))
                        chartTarget = request.copy(device = chosen)
                        if (chart!!.points.none { it.value != null }) chartMessage = "所选时间范围暂无有效采样"
                    }
                } finally {
                    link.close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (chartTarget == request) chartMessage = e.present()
            } finally {
                if (isActive) chartBusy = false
            }
        }
    }

    override fun onCleared() {
        clearImport()
        services.close()
        assistant.lock()
        shell.closeAll()
        files.close()
        passwords.values.forEach { it.fill(' ') }
    }
}
