package dev.serverloom.android

import androidx.compose.runtime.*
import kotlinx.coroutines.*

// One foreground sheet owns the link. Never carry readings between targets,
// between sheet visits, or into a background task.
internal class ServiceMonitor(private val vm: LoomModel, private val scope: CoroutineScope) {
    var owner by mutableStateOf<Any?>(null)
        private set
    var reading by mutableStateOf<ServiceReading?>(null)
        private set
    var prior by mutableStateOf<ServiceReading?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var auto by mutableStateOf(false)
    private var target: Host? = null
    private var generation = 0L
    private var job: Job? = null

    fun open(token: Any, host: Host) {
        close()
        if (!vm.interactive || !vm.current(host) || !vm.available(host)) return
        target = host
        owner = token
        refresh()
    }

    fun refresh() {
        val host = target ?: return
        if (!vm.interactive || !vm.current(host) || !vm.available(host)) return close()
        if (busy) return
        val request = ++generation
        busy = true
        val last = if (error.isEmpty()) reading else null
        error = ""
        job = scope.launch {
            try {
                val next = withTimeout(24_000) {
                    val link = vm.connect(host)
                    val raw = try {
                        link.io { serviceStatus() }
                    } finally {
                        link.close()
                    }
                    withContext(Dispatchers.Default) { ServiceReading.read(raw) }
                }
                if (request != generation) return@launch
                if (!vm.interactive || !vm.current(host) || !vm.available(host)) return@launch close()
                prior = last
                reading = next
                if (next.sources.values.none { it.state == "ok" }) auto = false
            } catch (_: TimeoutCancellationException) {
                if (request == generation) error = "查询超时，请核对连接后重试"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (request == generation) error = e.present()
            } finally {
                if (request == generation) {
                    if (error.isNotEmpty()) {
                        prior = null
                        auto = false
                    }
                    busy = false
                }
            }
        }
    }

    fun cancel() {
        generation++
        auto = false
        job?.cancel()
        job = null
        if (busy) {
            error = "已取消查询"
            prior = null
        }
        busy = false
    }

    fun close() {
        cancel()
        target = null
        owner = null
        reading = null
        prior = null
        error = ""
    }
}
