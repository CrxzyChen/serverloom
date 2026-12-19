package dev.serverloom.android

import androidx.compose.runtime.*
import java.util.ArrayDeque
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import mobilecore.Link
import org.json.JSONObject

internal fun riskyPaste(value: String) = value.any {
    it.code < 32 ||
        it.code in 127..159 ||
        it == '\u2028' ||
        it == '\u2029' ||
        Character.getType(it) == Character.FORMAT.toInt()
}

internal fun visibleControl(value: String) = buildString {
    value.forEach { c ->
        when (c) {
            '\n' -> append("↵\n")
            '\r' -> append("␍")
            '\t' -> append("⇥")
            else ->
                if (riskyPaste(c.toString()))
                    append("〈U+" + c.code.toString(16).padStart(4, '0') + "〉")
                else append(c)
        }
    }
}

internal class TerminalSession(
    private val vm: LoomModel,
    private val scope: CoroutineScope,
    val host: Host,
) {
    val id = newId()
    var state by mutableStateOf("正在准备终端")
        private set

    var connected by mutableStateOf(false)
        private set

    var stopped by mutableStateOf(false)
        private set

    private var highlighted by mutableStateOf("")
    private var matched by mutableStateOf("")
    val selection
        get() = highlighted.ifEmpty { matched }

    var searchMatch by mutableStateOf<Boolean?>(null)
        private set

    private var searchId = 0L
    var pendingPaste by mutableStateOf<String?>(null)
        private set

    var ctrl by mutableStateOf(false)
    var keyboard by mutableStateOf(false)
    private var connection: Link? = null
    private val buffer = ArrayDeque<ByteArray>()
    private var used = 0
    internal val attached
        get() = render != null

    internal val outputCount
        get() = used

    private var worker: Job? = null
    private var columns = 80L
    private var rows = 24L
    private val inputs = Channel<ByteArray>(128)
    private val sizes = Channel<Pair<Long, Long>>(Channel.CONFLATED)
    private var render: ((String) -> Unit)? = null
    private var outputPending = 0
    private var destroyed = false

    private fun start() {
        state = "连接中"
        worker = scope.launch {
            try {
                val link = vm.connect(host)
                connection = link
                val initialColumns = columns
                val initialRows = rows
                link.io { openTerminal(initialColumns, initialRows) }
                state = "已连接"
                connected = true
                vm.alerts.activity(host, "terminal")
                coroutineScope {
                    val writer = launch {
                        for (bytes in inputs) {
                            try {
                                link.io { writeTerminal(bytes) }
                            } finally {
                                bytes.fill(0)
                            }
                        }
                    }
                    val resize = launch { for ((c, r) in sizes) link.io { resize(c, r) } }
                    try {
                        while (isActive) {
                            while (render != null && outputPending > 256 * 1024) delay(16)
                            val part = link.io { readTerminal() }
                            if (part == null || part.isEmpty()) break
                            used += part.size
                            buffer.add(part)
                            while (used > 512 * 1024) {
                                val old = buffer.removeFirst()
                                used -= old.size
                                old.fill(0)
                            }
                            emit(part, false)
                        }
                    } finally {
                        writer.cancel()
                        resize.cancel()
                    }
                }
                state = "会话已结束"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = e.present()
            } finally {
                connection?.close()
                connection = null
                pendingPaste = null
                connected = false
                stopped = true
                inputs.close()
                sizes.close()
            }
        }
    }

    private fun emit(bytes: ByteArray, replay: Boolean) {
        val send = render ?: return
        outputPending += bytes.size
        send("window.loom.output('${bytes.b64()}',${bytes.size},$replay)")
    }

    fun attach(renderer: (String) -> Unit) {
        if (destroyed) return
        render = renderer
        outputPending = 0
        buffer.forEach { emit(it, true) }
        render?.invoke("window.loom.attached()")
        // A terminal must render before an SSH account is used. Recreating
        // a WebView replays the local buffer but never opens a second shell.
        if (worker == null && !stopped) start()
    }

    fun detach() {
        render = null
        searchId++
        searchMatch = null
        outputPending = 0
        highlighted = ""
        matched = ""
        keyboard = false
    }

    fun webMessage(o: JSONObject) {
        when (o.optString("op")) {
            "ack" ->
                outputPending =
                    (outputPending - o.optInt("bytes").coerceIn(0, 16384)).coerceAtLeast(0)
            "input" -> {
                var value = o.optString("value")
                if (ctrl && value.length == 1 && !o.optBoolean("confirmed")) {
                    ctrl = false
                    val key = value.first().uppercaseChar()
                    if (key.code in 64..95) value = (key.code - 64).toChar() + value.drop(1)
                }
                if (
                    value.length > 1 &&
                        (value.contains('\n') || value.contains('\r')) &&
                        !o.optBoolean("confirmed")
                )
                    paste(value)
                else send(value)
            }
            "paste" -> paste(o.optString("value"))
            "selection" -> highlighted = o.optString("value").take(32768)
            "search" ->
                if (o.optLong("id", -1) == searchId) {
                    searchMatch = o.optBoolean("found")
                    matched = if (searchMatch == true) o.optString("value").take(1024) else ""
                    highlighted = matched
                }
            "size" -> {
                columns = o.optLong("cols").coerceIn(2, 1000)
                rows = o.optLong("rows").coerceIn(1, 500)
                sizes.trySend(columns to rows)
            }
        }
    }

    fun send(value: String) {
        if (!connected || !vm.current(host) || value.isEmpty()) return
        val data = value.toByteArray()
        if (data.size > 65536 || !inputs.trySend(data).isSuccess) {
            data.fill(0)
            vm.error = "输入过长或终端繁忙，未发送"
        }
    }

    fun paste(value: String) {
        if (!connected) return
        ctrl = false
        when {
            value.isEmpty() -> vm.notice = "剪贴板中没有文本"
            value.toByteArray().size > 32768 -> vm.error = "单次粘贴上限为 32 KiB"
            riskyPaste(value) -> pendingPaste = value
            else -> approved(value)
        }
    }

    fun confirmPaste(send: Boolean) {
        val value = pendingPaste ?: return
        pendingPaste = null
        if (send && connected && vm.current(host)) approved(value)
    }

    private fun approved(text: String) {
        val encoded = text.toByteArray().b64()
        val view = render
        if (view == null) vm.error = "终端尚未就绪，未发送" else view("window.loom.paste('$encoded')")
    }

    fun showKeyboard() {
        render?.invoke("window.loom.focus()")
        keyboard = true
    }

    fun selectLine() {
        render?.invoke("window.loom.selectLine()")
    }

    fun findText(query: String, backwards: Boolean = false) {
        val encoded = query.take(256).toByteArray().b64()
        searchMatch = null
        matched = ""
        highlighted = ""
        searchId++
        render?.invoke("window.loom.findText('$encoded',$backwards,$searchId)")
    }

    fun dispose() {
        destroyed = true
        state = "已关闭"
        connected = false
        stopped = true
        worker?.cancel()
        connection?.close()
        detach()
        pendingPaste = null
        inputs.close()
        while (true) {
            val input = inputs.tryReceive().getOrNull() ?: break
            input.fill(0)
        }
        buffer.forEach { it.fill(0) }
        buffer.clear()
        used = 0
    }
}

internal class Terminals(private val vm: LoomModel, private val scope: CoroutineScope) {
    val sessions = mutableStateListOf<TerminalSession>()
    var selected by mutableStateOf<TerminalSession?>(null)
        private set

    fun open(h: Host) {
        if (runCatching { android.webkit.WebView.getCurrentWebViewPackage() }.getOrNull() == null) {
            vm.error = "缺少系统 WebView，请安装或启用后再打开终端"
            return
        }
        vm.requireAuth(h) {
            if (sessions.size >= 4) {
                vm.error = "最多保留 4 个终端会话，请先关闭闲置会话"
                return@requireAuth
            }
            val session = TerminalSession(vm, scope, h)
            sessions.add(session)
            select(session)
        }
    }

    fun select(session: TerminalSession) {
        if (session in sessions && vm.current(session.host)) {
            selected = session
            vm.navigate(Page.Terminal, session.host)
        }
    }

    fun close(session: TerminalSession) {
        session.dispose()
        sessions.remove(session)
        if (selected == session) {
            selected = null
            if (vm.page == Page.Terminal) vm.navigate(Page.Sessions)
        }
    }

    fun closeHost(id: String) {
        sessions.filter { it.host.id == id }.forEach(::close)
    }

    fun closeAll() {
        sessions.toList().forEach(::close)
    }
}
