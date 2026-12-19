package dev.serverloom.android

import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import mobilecore.Mobilecore
import org.json.JSONArray
import org.json.JSONObject
import org.unifiedpush.android.connector.UnifiedPush

internal class Alerts(private val vm: LoomModel, private val scope: CoroutineScope) {
    var notificationBatch by mutableStateOf("")
        private set
    var notificationCount by mutableIntStateOf(0)
        private set
    var openSingle by mutableStateOf(false)
        private set

    fun focusNotice(id: String = "", count: Int = 0) {
        notificationBatch = id.takeIf { count in 1..512 && it.matches(Regex("[a-f0-9-]{36}")) }.orEmpty()
        notificationCount = if (notificationBatch.isEmpty()) 0 else count
        openSingle = notificationCount == 1
    }

    fun consumedNotice() {
        openSingle = false
    }

    var items by mutableStateOf<List<Incident>>(emptyList())
        private set

    var local by mutableStateOf(PatrolBook())
        private set

    var reviewing by mutableStateOf<String?>(null)
        private set

    private var checkJob: Job? = null

    val unread
        get() = items.count { !it.read }

    var hasPair by mutableStateOf(false)
        private set

    var canPoll by mutableStateOf(false)
        private set

    var pairedPush by mutableStateOf(false)
        private set

    var fingerprint by mutableStateOf("")
        private set

    var sender by mutableStateOf("")
        private set

    var sent by mutableLongStateOf(0)
        private set

    var openCount by mutableIntStateOf(0)
        private set

    var gap by mutableLongStateOf(0)
        private set

    var endpoint by mutableStateOf("")
        private set

    var registration by mutableStateOf("")
        private set

    var distributors by mutableStateOf<List<String>>(emptyList())
        private set

    var syncing by mutableStateOf(false)
        private set

    private var loadJob: Job? = null
    private var working: Job? = null
    private var ticket: JSONObject? = null

    init {
        scope.launch { Inbox.revision.collect { if (vm.ready && !vm.locked) refresh() } }
        scope.launch { Patrol.revision.collect { if (vm.ready && !vm.locked) refresh() } }
    }

    var probing by mutableStateOf<CaseRef?>(null)
        private set
    private var probe: Job? = null

    fun cancelProbe() { probe?.cancel() }

    fun favorite(h: Host) = run {
        if (!vm.interactive || !vm.current(h)) return@run
        val selected = h.binding() !in local.favorites
        withContext(Dispatchers.IO) { Patrol.favorite(vm.app, h.binding(), selected) }
    }

    // Record only completed operation types for hosts with a current incident.
    // No terminal input, output, filename or remote path is copied into patrols.
    fun activity(h: Host, kind: String) {
        if (!vm.current(h) || local.plans.none { it.open > 0 && h.binding() in it.targets }) return
        val at = nowSeconds()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Patrol.activity(vm.app, h.binding(), kind, at) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (vm.interactive) vm.notice = "未能保存同期操作记录" }
        }
    }

    suspend fun handle(request: CaseRequest, h: Host, stage: String, note: String, checkNow: Boolean): Handling {
        check(vm.interactive && vm.current(h) && h.binding() == request.ref.target && !vm.writing) {
            "连接已变更或应用不在前台"
        }
        val job = currentCoroutineContext().job
        try {
            val row = if (checkNow) {
                check(probing == null && !vm.groupRunning && reviewing == null && vm.available(h)) {
                    "请先完成当前检查并核对连接"
                }
                probing = request.ref
                probe = job
                withContext(Dispatchers.IO) { Patrol.validateReview(vm.app, request) }
                vm.readStatus(h)
            } else null
            job.ensureActive()
            check(vm.interactive && vm.current(h) && !vm.writing) { "连接已变更或应用不在前台" }
            val record = withContext(Dispatchers.IO) {
                Patrol.handle(vm.app, request, job, stage, note, row)
            }
            refresh()
            return record
        } finally {
            if (probe === job) {
                probing = null
                probe = null
            }
        }
    }

    fun hide() {
        cancelProbe()
        focusNotice()
        loadJob?.cancel()
        working?.cancel()
        items = emptyList()
        local = PatrolBook()
        checkJob?.cancel()
        reviewing = null
        ticket = null
        endpoint = ""
        registration = ""
        syncing = false
    }

    fun refresh() {
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val state = withContext(Dispatchers.IO) { Inbox.read(vm.app) }
                val patrol = withContext(Dispatchers.IO) { Patrol.read(vm.app) }
                if (vm.locked) return@launch
                val pair = state.optJSONObject("pair")
                local = patrol
                items =
                    (state.optJSONArray("events").mapObjects(Incident::read) + patrol.events)
                        .sortedByDescending { it.at }
                hasPair = pair != null
                fingerprint = state.optString("fingerprint")
                canPoll = pair?.optString("base").orEmpty().isNotBlank()
                sent = state.optLong("sent")
                openCount = state.optInt("open")
                gap = state.optLong("gap")
                sender = state.optString("state")
                registration = state.optString("registration")
                endpoint = state.optJSONObject("endpoint")?.toString().orEmpty()
                val current = pair?.optJSONObject("push")?.optString("url").orEmpty()
                pairedPush = current.isNotEmpty()
                if (pairedPush && current != state.optJSONObject("endpoint")?.optString("url"))
                    registration = "端点已变化，请重新配对"
                distributors =
                    runCatching { UnifiedPush.getDistributors(vm.app) }.getOrDefault(emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.error = "通知数据无法读取，原有台账已保留"
            }
        }
    }

    private fun run(job: suspend () -> Unit) {
        if (syncing) return
        syncing = true
        working = scope.launch {
            try {
                job()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.error = e.present()
            } finally {
                syncing = false
            }
        }
    }

    fun register(pkg: String) = run {
        val id = "loom-" + newId()
        withContext(Dispatchers.IO) {
            val old = Inbox.read(vm.app).optString("instance")
            if (old.isNotEmpty()) runCatching { UnifiedPush.unregister(vm.app, old) }
            Inbox.update(vm.app) {
                it.put("registration", "正在请求端点…").put("instance", id)
                it.remove("endpoint")
            }
            UnifiedPush.saveDistributor(vm.app, pkg)
            UnifiedPush.register(vm.app, id, "NodeTern 告警与恢复")
        }
    }

    fun markRead(id: String? = null) = run {
        withContext(Dispatchers.IO) {
            if (id == null || id.startsWith("mobile-")) Patrol.markRead(vm.app, id)
            if (id != null && id.startsWith("mobile-")) return@withContext
            if (!hasPair) return@withContext
            Inbox.update(vm.app) { s ->
                s.optJSONArray("events").mapObjects { e ->
                    if (id == null || e.optString("key") == id) e.put("read", true) else e
                }
            }
        }
    }

    fun sync() = run {
        try {
            withContext(Dispatchers.IO) { Inbox.poll(vm.app) }
            vm.notice = "已检查加密收件箱"
            refresh()
        } catch (e: java.io.IOException) {
            vm.error = "无法访问通知收件箱，请检查服务地址、网络和证书"
        }
    }

    fun savePlan(plan: PatrolPlan, creating: Boolean = false) = run {
        if (vm.writing || !vm.interactive) return@run
        withContext(Dispatchers.IO) { Patrol.save(vm.app, plan, creating) }
        vm.notice = if (plan.enabled) "手机巡检计划已启用" else "手机巡检计划已暂停"
    }

    fun removePlan(plan: PatrolPlan) = run {
        withContext(Dispatchers.IO) { Patrol.remove(vm.app, plan) }
        vm.notice = "计划已移除，既往事件保留"
    }

    fun checkNow(plan: PatrolPlan) {
        if (!plan.enabled || reviewing != null || probing != null || vm.locked || !vm.interactive) return
        reviewing = plan.id
        checkJob = scope.launch {
            try {
                val result = Patrol.run(vm.app, plan.id, plan.revision)
                vm.notice = if (result) "本轮手机巡检完成" else "计划正在执行或授权已变化"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.error = e.present()
            } finally {
                reviewing = null
            }
        }
    }

    fun mute(target: Binding, rule: String, hours: Int) = run {
        withContext(Dispatchers.IO) { Patrol.mute(vm.app, target, rule, hours) }
        vm.notice = if (hours > 0) "手机通知已静音 $hours 小时，仍会记录事件" else "手机通知已恢复"
    }

    fun prepare(
        hosts: List<Host>,
        base: String,
        token: String,
        pass: String,
        usePush: Boolean,
        ready: () -> Unit,
    ) = run {
        val raw =
            JSONArray(
                    hosts.map { h ->
                        JSONObject()
                            .put("id", h.id)
                            .put("revision", h.revision)
                            .put("target", h.target())
                    }
                )
                .toString()
        val push = if (usePush) endpoint else ""
        ticket =
            withContext(Dispatchers.Default) {
                JSONObject(Mobilecore.createPair(raw, base, token, push, pass))
            }
        ready()
    }

    fun exported(uri: Uri?) {
        val t = ticket ?: return
        ticket = null
        if (uri == null) return
        run {
            val local = t.getJSONObject("local")
            withContext(Dispatchers.IO) {
                check(nowSeconds() - local.getLong("created") < 900) { "配对已过期，请重新导出" }
                check(uri.scheme == "content")
                val descriptor =
                    checkNotNull(vm.app.contentResolver.openFileDescriptor(uri, "rw")) {
                        "无法访问目标文档"
                    }
                if (descriptor.statSize != 0L) {
                    descriptor.close()
                    error("请选用新的空文件")
                }
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { out ->
                    out.write(t.getString("ticket").un64())
                }
                Inbox.replace(vm.app, local, t.getString("fingerprint"))
            }
            refresh()
            vm.notice = "已生成配对文件，请在 15 分钟内完成电脑端核验"
        }
    }

    fun revoke() = run {
        withContext(Dispatchers.IO) {
            val instance = Inbox.read(vm.app).optString("instance")
            Inbox.replace(vm.app, null, "")
            if (instance.isNotEmpty()) runCatching { UnifiedPush.unregister(vm.app, instance) }
        }
        vm.notice = "手机已解除配对，请在电脑端停止转发"
        refresh()
    }
}
