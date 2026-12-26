package dev.serverloom.android

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import java.io.ByteArrayInputStream
import kotlinx.coroutines.delay
import org.json.JSONObject

private const val TERMINAL_ORIGIN = "https://appassets.androidplatform.net"
private const val TERMINAL_URL = "$TERMINAL_ORIGIN/assets/terminal.html"

internal fun copyText(context: Context, value: String) {
    val clip = ClipData.newPlainText("SSH", value)
    if (Build.VERSION.SDK_INT >= 33)
        clip.description.extras =
            PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

private class TerminalWebView(context: Context) : WebView(context) {
    private var pipe: WebMessagePort? = null
    var shortcut: ((KeyEvent) -> Boolean)? = null
    private val consumed = mutableSetOf<Int>()

    // Only handle native keyboard events while this terminal owns focus.
    // A terminal escape sequence can never ask us to read the clipboard.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (event.action == KeyEvent.ACTION_UP && consumed.remove(key)) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount > 0 && key in consumed) return true
            if (event.repeatCount == 0 && shortcut?.invoke(event) == true) {
                consumed.add(key)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // Transfer a private port to this exact local page. This platform API
    // works on Android 10 even with its original WebView. No JS interface
    // is exposed globally and no wildcard origin is accepted.
    fun connectPage(session: TerminalSession) {
        if (url != TERMINAL_URL || pipe != null) return
        val ports = createWebMessageChannel()
        pipe = ports[0]
        var ready = false
        ports[0].setWebMessageCallback(
            object : WebMessagePort.WebMessageCallback() {
                override fun onMessage(port: WebMessagePort, message: WebMessage) {
                    if (pipe !== ports[0] || url != TERMINAL_URL) return
                    val raw = message.data ?: return
                    if (raw.length > 210000) return
                    val data = runCatching { JSONObject(raw) }.getOrNull() ?: return
                    if (data.optString("op") == "ready") {
                        if (ready) return
                        ready = true
                        session.webMessage(data.put("op", "size"))
                        session.attach { command ->
                            if (pipe === ports[0] && url == TERMINAL_URL)
                                evaluateJavascript(command, null)
                        }
                    } else if (ready) session.webMessage(data)
                }
            }
        )
        postWebMessage(
            WebMessage("loom-terminal-v1", arrayOf(ports[1])),
            TERMINAL_ORIGIN.toUri(),
        )
    }

    fun disconnectPage() {
        shortcut = null
        consumed.clear()
        pipe?.close()
        pipe = null
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun terminalView(context: Context, session: TerminalSession): TerminalWebView {
    val loader =
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
    val paths =
        setOf(
            "/assets/terminal.html",
            "/assets/terminal.js",
            "/assets/generated/xterm.js",
            "/assets/generated/addon-fit.js",
            "/assets/generated/addon-search.js",
            "/assets/generated/xterm.css",
        )
    return TerminalWebView(context).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.domStorageEnabled = false
        settings.blockNetworkLoads = true
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.setSupportMultipleWindows(false)
        setBackgroundColor(android.graphics.Color.rgb(9, 24, 45))
        isFocusableInTouchMode = true
        importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        webViewClient =
            object : WebViewClientCompat() {
                override fun onPageFinished(view: WebView, url: String) {
                    if (url == TERMINAL_URL && view === this@apply) connectPage(session)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    true

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse {
                    val url = request.url
                    if (
                        url.scheme == "https" &&
                            url.authority == "appassets.androidplatform.net" &&
                            url.path in paths &&
                            request.method == "GET"
                    ) {
                        loader.shouldInterceptRequest(url)?.let {
                            return it
                        }
                    }
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        403,
                        "Forbidden",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0)),
                    )
                }
            }
        loadUrl(TERMINAL_URL)
    }
}

@Composable
internal fun SessionScreen(vm: LoomModel) {
    val sessions = vm.shell.sessions
    Top("终端会话", "已保留 ${sessions.size} / 4 个会话")
    if (sessions.isEmpty())
        EmptyState(Icons.Outlined.Terminal, "还没有终端会话", "选择一台服务器打开 SSH。断线后只会建立新会话，先前输入不会重发。") {
            Button({ vm.navigate(Page.Fleet) }) { Text("选择服务器") }
        }
    var pending by remember { mutableStateOf<TerminalSession?>(null) }
    PhoneList(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(sessions, key = { it.id }) { session ->
            Row(
                Modifier.fillMaxWidth()
                    .phoneGlass()
                    .clickable { vm.shell.select(session) }
                    .padding(13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Symbol(Icons.Outlined.Terminal, if (session.connected) Good else Muted)
                Column(Modifier.weight(1f)) {
                    Text(
                        session.host.name,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Note(session.host.address)
                    Note(session.state, if (session.connected) Good else Warning)
                }
                IconButton({ pending = session }) { Icon(Icons.Outlined.Close, "关闭会话") }
            }
        }
    }
    pending?.let { session ->
        Confirm("关闭会话？", "目标 ${session.host.name}。远端进程可能仍在运行。", "关闭", { pending = null }) {
            vm.shell.close(session)
            pending = null
        }
    }
}

@Composable
internal fun TerminalScreen(vm: LoomModel, s: TerminalSession) {
    val context = LocalContext.current
    var web by remember { mutableStateOf<WebView?>(null) }
    var close by remember { mutableStateOf(false) }
    var compose by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var diagnosis by remember { mutableStateOf<String?>(null) }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(s.id) {
        delay(12_000)
        if (!s.attached && vm.shell.selected == s) {
            vm.shell.close(s)
            vm.error = "终端未能加载，已关闭会话。请更新系统 WebView 后重试"
        }
    }
    fun paste() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip
        val value =
            if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
        if (value.isNullOrEmpty()) vm.notice = "请先复制文本" else s.paste(value)
    }
    fun copySelection() {
        if (s.selection.isEmpty()) {
            s.selectLine()
            vm.notice = "已选择当前行，再点复制"
        } else {
            copyText(context, s.selection)
            vm.notice = "已复制所选文本"
        }
    }
    fun closeSearch() {
        searching = false
        query = ""
        s.findText("")
        web?.requestFocus()
    }
    fun shortcut(event: KeyEvent): Boolean {
        if (event.isAltPressed || event.isMetaPressed) return false
        val ctrl = event.isCtrlPressed
        val shift = event.isShiftPressed
        val key = event.keyCode
        when {
            ctrl && shift && key == KeyEvent.KEYCODE_F -> searching = true
            searching && key == KeyEvent.KEYCODE_ESCAPE -> closeSearch()
            ctrl && key == KeyEvent.KEYCODE_C && (shift || s.selection.isNotEmpty()) ->
                copySelection()
            ctrl && !shift && key == KeyEvent.KEYCODE_INSERT -> copySelection()
            (ctrl && key == KeyEvent.KEYCODE_V) ||
                (!ctrl && shift && key == KeyEvent.KEYCODE_INSERT) -> if (s.connected) paste()
            else -> return false
        }
        return true
    }
    Top(s.host.name, s.host.address, vm::back) {
        GlassAction({ if (searching) closeSearch() else searching = true }) {
            Icon(Icons.Outlined.Search, "搜索终端")
        }
        GlassAction({ compose = true }, enabled = s.connected) { Icon(Icons.Outlined.Edit, "输入命令") }
        GlassAction(
            {
                web?.let { v ->
                    v.requestFocus()
                    s.showKeyboard()
                    v.postDelayed(
                        {
                            context
                                .getSystemService(InputMethodManager::class.java)
                                .showSoftInput(v, 0)
                        },
                        90,
                    )
                }
            },
            enabled = s.connected,
        ) {
            Icon(Icons.Outlined.Keyboard, "软键盘")
        }
        GlassAction({ close = true }) { Icon(Icons.Outlined.Close, "关闭 SSH") }
    }
    if (searching) {
        androidx.activity.compose.BackHandler { closeSearch() }
        LaunchedEffect(Unit) { searchFocus.requestFocus() }
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                query,
                {
                    query = it.take(256)
                    s.findText("")
                },
                Modifier.weight(1f).focusRequester(searchFocus),
                singleLine = true,
                label = { Text(if (s.searchMatch == false) "未找到匹配项" else "搜索回滚内容") },
                isError = s.searchMatch == false,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { s.findText(query) }),
            )
            IconButton({ s.findText(query, true) }, enabled = query.isNotEmpty()) {
                Icon(Icons.Outlined.KeyboardArrowUp, "上一处")
            }
            IconButton({ s.findText(query) }, enabled = query.isNotEmpty()) {
                Icon(Icons.Outlined.KeyboardArrowDown, "下一处")
            }
            IconButton(::closeSearch) { Icon(Icons.Outlined.Close, "关闭搜索") }
        }
    } else
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp)
        ) {
            Note(
                if (s.connected) "SSH 已连接 · 长按选中，拖动调整范围" else s.state,
                if (s.connected) Good else Warning,
            )
        }
    Column(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(16.dp)),
            factory = { ctx ->
                terminalView(ctx, s).also {
                    web = it
                    it.shortcut = ::shortcut
                }
            },
            onRelease = { v ->
                s.detach()
                v.disconnectPage()
                v.stopLoading()
                v.destroy()
                web = null
            },
            update = {},
        )
        if (s.stopped)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Note("重连不会重发命令", modifier = Modifier.weight(1f))
                TextButton({
                    vm.shell.close(s)
                    vm.shell.open(s.host)
                }) {
                    Text("新建会话")
                }
            }
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 3.dp)
                .phoneGlass("tool")
                .phoneHorizontal(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            TextButton(
                ::copySelection,
                contentPadding = PaddingValues(7.dp),
            ) {
                Text(if (s.selection.isEmpty()) "选行" else "复制")
            }
            TextButton(::paste, enabled = s.connected, contentPadding = PaddingValues(7.dp)) {
                Text("粘贴")
            }
            if (s.selection.isNotBlank())
                TextButton({ diagnosis = s.selection }, contentPadding = PaddingValues(7.dp)) {
                    Text("诊断选区")
                }
            TextButton(
                { s.ctrl = !s.ctrl },
                enabled = s.connected,
                contentPadding = PaddingValues(7.dp),
            ) {
                Text(
                    "Ctrl",
                    color = if (s.ctrl) Warning else Accent,
                    fontWeight = if (s.ctrl) FontWeight.Bold else FontWeight.Normal,
                )
            }
            listOf(
                    "Esc" to "\u001b",
                    "Tab" to "\t",
                    "中断" to "\u0003",
                    "↑" to "\u001b[A",
                    "↓" to "\u001b[B",
                    "←" to "\u001b[D",
                    "→" to "\u001b[C",
                    "回车" to "\r",
                    "Home" to "\u001b[H",
                    "End" to "\u001b[F",
                    "PgUp" to "\u001b[5~",
                    "PgDn" to "\u001b[6~",
                )
                .forEach { (label, data) ->
                    TextButton(
                        { s.send(data) },
                        enabled = s.connected,
                        contentPadding = PaddingValues(6.dp),
                    ) {
                        Text(
                            label,
                            fontSize = if (label.length == 1) 18.sp else 14.sp,
                            color = if (label == "中断") Warning else Ink,
                        )
                    }
                }
        }
    }
    diagnosis?.let { DraftReview(vm, it, "终端选区") { diagnosis = null } }
    if (close)
        Confirm("关闭 SSH？", "目标 ${s.host.address}。断开连接不保证远端进程停止。", "断开", { close = false }) {
            vm.shell.close(s)
        }
    if (compose)
        AlertDialog(
            onDismissRequest = {
                compose = false
                draft = ""
            },
            title = { Text("输入到 ${s.host.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    OutlinedTextField(
                        draft,
                        { draft = it.take(32768) },
                        Modifier.fillMaxWidth(),
                        maxLines = 6,
                        label = { Text("命令或中文文本") },
                    )
                    Note("单行文本不会追加回车。多行输入须另行确认。")
                }
            },
            confirmButton = {
                TextButton(
                    {
                        s.paste(draft)
                        compose = false
                        draft = ""
                    },
                    enabled = draft.isNotEmpty() && s.connected,
                ) {
                    Text("填入终端")
                }
            },
            dismissButton = {
                TextButton({
                    compose = false
                    draft = ""
                }) {
                    Text("取消")
                }
            },
        )
    s.pendingPaste?.let { value ->
        AlertDialog(
            onDismissRequest = { s.confirmPaste(false) },
            title = { Text("粘贴含换行或控制字符") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(s.host.address, color = Warning)
                    Note("换行可能立即执行命令。请核对完整内容，↵ 表示换行。")
                    Text(
                        visibleControl(value),
                        Modifier.fillMaxWidth()
                            .heightIn(max = 300.dp)
                            .phoneVertical(rememberScrollState())
                            .background(CanvasColor, RoundedCornerShape(9.dp))
                            .padding(10.dp),
                        fontFamily = Mono,
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                TextButton({ s.confirmPaste(true) }) { Text("确认粘贴", color = Warning) }
            },
            dismissButton = { TextButton({ s.confirmPaste(false) }) { Text("取消") } },
        )
    }
}
