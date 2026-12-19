package dev.serverloom.android

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class FollowedServices(private val vm: LoomModel, private val scope: CoroutineScope) {
    private val vault = Vault(vm.app, SERVICE_VAULT)
    private val access = Mutex()
    private var epoch = 0L
    private var generation = 0L
    private var pending: Binding? = null
    private var batch: Job? = null

    var book by mutableStateOf(ServiceBook())
        private set
    var live by mutableStateOf<Map<Binding, Long>>(emptyMap())
        private set
    var ready by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var running by mutableStateOf(false)
        private set
    var progress by mutableStateOf("")
        private set

    fun load() {
        val token = ++epoch
        ready = false
        error = ""
        scope.launch {
            access.withLock {
                try {
                    val saved = withContext(Dispatchers.IO) { ServiceBook.read(vault.load()) }
                    if (token != epoch || vm.locked) return@withLock
                    val current = saved.current(vm.inventory.hosts)
                    book = current
                    if (current != saved) persist(current, token)
                    if (token == epoch && !vm.locked) ready = true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (token == epoch) error = "无法读取本机加密关注记录，原记录已保留"
                }
            }
        }
    }

    fun prune() {
        stop()
        live = live.filterKeys { it.find(vm.inventory.hosts) != null }
        book = book.current(vm.inventory.hosts)
        load()
    }

    fun pause() {
        stop()
        progress = ""
        live = emptyMap()
    }

    fun hide() {
        pause()
        epoch++
        book = ServiceBook()
        ready = false
        error = ""
        progress = ""
    }

    // Once an atomic write starts, update the in-memory copy even if a sheet
    // closes during the write. Never restore a locked or replaced inventory.
    private suspend fun persist(next: ServiceBook, token: Long): Boolean {
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            try {
                withContext(Dispatchers.IO) { vault.save(next.json()) }
                if (token != epoch || vm.locked) return@withContext false
                book = next.current(vm.inventory.hosts)
                error = ""
                true
            } catch (_: Exception) {
                if (token == epoch) error = "未能保存关注记录，请检查本机存储"
                false
            }
        }
    }

    fun change(host: Host, remove: ServiceFollow? = null, kind: ServiceKind? = null,
               id: String? = null, reading: ServiceReading? = null) {
        if (!ready || saving || running || !vm.interactive || !vm.current(host)) return
        val token = epoch
        val target = host.binding()
        saving = true
        scope.launch {
            try {
                access.withLock {
                    if (token != epoch || !vm.interactive || !vm.current(host)) return@withLock
                    val next = if (remove != null) {
                        require(remove.target == target)
                        book.remove(remove)
                    } else {
                        require(kind != null && id != null && reading != null &&
                            vm.services.isCurrent(host, reading))
                        if (book.rows.size >= 256 || book.rows.count { it.target == target } >= 32) {
                            error = "每台主机最多关注 32 项，本机共 256 项"
                            return@withLock
                        }
                        book.add(target, kind, id, reading, nowSeconds())
                    }
                    if (persist(next, token) && reading != null && vm.interactive && vm.services.isCurrent(host, reading))
                        live = live + (target to reading.at)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                if (token == epoch) error = "连接或列表已变化，请重新查询"
            } finally {
                saving = false
            }
        }
    }

    fun failed(target: Binding) {
        if (book.rows.any { it.target == target }) live = live + (target to -1L)
    }

    suspend fun record(host: Host, reading: ServiceReading, current: () -> Boolean): Boolean {
        val token = epoch
        val target = host.binding()
        return access.withLock {
            if (!current() || !vm.interactive || !vm.current(host) || token != epoch || !ready) return@withLock false
            if (book.rows.none { it.target == target }) return@withLock true
            val next = book.update(target, reading, live[target])
            if (next != book && !persist(next, token)) {
                if (token == epoch) failed(target)
                return@withLock false
            }
            if (!current() || !vm.interactive || !vm.current(host) || token != epoch) return@withLock false
            live = live + (target to reading.at)
            true
        }
    }

    fun stop() {
        generation++
        batch?.cancel()
        batch = null
        pending?.let(::failed)
        pending = null
        if (running) progress = "已停止刷新，未完成的主机请重新核对"
        running = false
    }

    fun refresh(hosts: List<Host>) {
        if (running || saving || !ready || !vm.interactive || vm.services.owner != null) return
        val targets = hosts.distinctBy { it.binding() }
        if (targets.isEmpty()) return
        val request = ++generation
        running = true
        progress = ""
        batch = scope.launch {
            var failures = 0
            try {
                for ((index, host) in targets.withIndex()) {
                    ensureActive()
                    if (request != generation || !vm.interactive) return@launch
                    val target = host.binding()
                    if (!vm.current(host) || book.rows.none { it.target == target }) continue
                    progress = "${index + 1} / ${targets.size} · ${host.name}"
                    pending = target
                    val success = try {
                        if (!vm.available(host)) false else {
                            val next = vm.services.query(host)
                            record(host, next) { request == generation && vm.available(host) }
                        }
                    } catch (_: TimeoutCancellationException) {
                        false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    if (request != generation) return@launch
                    pending = null
                    if (!success) {
                        failures++
                        failed(target)
                    }
                }
                progress = "已检查 ${targets.size} 台" + if (failures > 0) " · $failures 台连接或查询中断" else ""
            } finally {
                if (request == generation) {
                    running = false
                    pending = null
                }
            }
        }
    }
}
