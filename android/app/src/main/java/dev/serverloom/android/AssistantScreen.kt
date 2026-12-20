package dev.serverloom.android

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*

@Composable
internal fun ColumnScope.AssistantScreen(vm: LoomModel) {
    val ai = vm.assistant
    val chat = ai.chat
    val idle = !ai.streaming && !ai.busy
    var settings by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf(false) }
    var inspect by remember(chat.id) { mutableStateOf(false) }
    var confirmNew by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }
    var attachment by remember(chat.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val openFile =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val target = picking
            picking = null
            if (uri != null && target == ai.chat.id && !vm.locked) {
                scope.launch {
                    try {
                        val excerpt =
                            withContext(Dispatchers.IO) {
                                val bytes = vm.app.readBounded(uri, 32768)
                                try {
                                    attachmentText(bytes)
                                } finally {
                                    bytes.fill(0)
                                }
                            }
                        if (ai.chat.id == target && vm.interactive && !ai.streaming)
                            attachment = excerpt
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        vm.error = e.present()
                    }
                }
            }
        }
    LaunchedEffect(ai.connected) { if (!ai.connected) account = false }
    val context = LocalContext.current
    val login = ai.login
    // The account panel can appear both inline and in a sheet. Launch only from the screen.
    LifecycleResumeEffect(login) {
        if (login != null) ai.launchLogin(login) { openLoginPage(context, it) }
        onPauseOrDispose {}
    }
    Top(
        "Codex 助手",
        "Core ${BuildConfig.CODEX_VERSION} · " +
            when {
                ai.connected && ai.account != null -> "已登录"
                login != null -> "等待网页登录"
                ai.connected -> "已就绪"
                ai.busy -> "启动中"
                else -> "未连接"
            },
    ) {
        IconButton({ account = true }, enabled = idle && ai.connected) {
            Icon(Icons.Outlined.AccountCircle, "账号和额度")
        }
        IconButton({ history = true }, enabled = idle) { Icon(Icons.Outlined.History, "对话与审批记录") }
        IconButton(
            { if (ai.draft.isBlank()) ai.newChat() else confirmNew = true },
            enabled = idle,
        ) {
            Icon(Icons.Outlined.AddComment, "新建对话", tint = Accent)
        }
    }
    if (ai.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val showEditor = ai.connected && ai.account != null
    val isolated = chat.targets.access == Access.Isolated
    if (ai.connected) {
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .background(Panel, RoundedCornerShape(13.dp))
                .clickable(idle) { settings = true }
                .padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val actual = chat.targets.effective(chat.options.plan)
            Label(actual.access.title, if (actual.access == Access.Confirm) Warning else Accent)
            Column(Modifier.weight(1f)) {
                val selected =
                    actual.targets.mapIndexed { i, t ->
                        "S${i+1} " + (t.find(vm.inventory.hosts)?.name ?: "目标失效")
                    }
                Text(
                    selected.joinToString(" · ").ifEmpty { "未绑定服务器" },
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                            chat.options.model.takeIf { it.isNotBlank() },
                            chat.options.effort.takeIf { it.isNotBlank() },
                            if (chat.options.plan) "规划" else "普通",
                        )
                        .joinToString(" · "),
                    fontSize = 12.sp,
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isolated && showEditor) {
                FilledTonalButton(
                    { inspect = true },
                    enabled = idle,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text("选主机巡检") }
            }
            Icon(Icons.Outlined.Tune, "模型与目标", tint = Muted, modifier = Modifier.size(21.dp))
        }
    }

    val list = rememberLazyListState()
    val visibleItems = chat.turns.size * 2 + (if (ai.streaming) 2 else 0)
    LaunchedEffect(chat.id, visibleItems) {
        // Schedule positioning for the next layout. Forcing a synchronous
        // remeasure can reenter Compose while a dialog is closing.
        if (visibleItems > 0) list.requestScrollToItem(visibleItems - 1)
    }
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth(),
        state = list,
        contentPadding = PaddingValues(14.dp, 10.dp, 14.dp, 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        chat.turns.forEachIndexed { i, entry ->
            item("u$i") { MessageBubble(entry.prompt, true) }
            item("a$i") { MessageBubble(entry.answer, false) }
        }
        if (ai.streaming) {
            item("sending") { MessageBubble(ai.prompt, true) }
            item("receiving") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Note(ai.phase, Accent)
                    if (ai.reply.isNotEmpty()) MessageBubble(ai.reply, false, streaming = true)
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        } else {
            if (!ai.connected) {
                item {
                    EmptyState(
                        Icons.Outlined.Memory,
                        if (ai.loginRecovery) "暂未恢复登录" else "手机上的 Codex Core",
                        if (ai.loginRecovery) "本机仍保留加密登录。请检查网络后重新连接，或清除本机登录再换用其他账号。"
                        else "由内置核心处理会话和审批，模型推理需要联网。使用助手时无需启动电脑。",
                    ) {
                        if (ai.busy) Note(ai.phase, Accent)
                        else {
                            Button({ ai.open() }) { Text("重新连接") }
                            if (ai.loginRecovery)
                                TextButton({ confirmForget = true }) { Text("清除本机登录", color = Bad) }
                        }
                    }
                }
            } else if (ai.account == null) {
                item { AccountPanel(vm) }
                if (ai.draft.isNotBlank())
                    item {
                        PanelBox {
                            Label("待发送草稿", Warning)
                            Note(ai.draft)
                        }
                    }
            } else if (chat.turns.isEmpty()) {
                item { WelcomeChat(vm) { settings = true } }
            }
            if (ai.needsReset) item { Note("原连接已变化。历史仍可查看，请新建对话重新选择。", Warning) }
            if (ai.tokens > 0) item { Note("本轮约 ${ai.tokens} tokens") }
        }
    }
    if (!account && ai.message.isNotBlank()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Note(ai.message, Warning, Modifier.weight(1f))
            IconButton({ ai.message = "" }) {
                Icon(Icons.Outlined.Close, "收起提示", Modifier.size(18.dp), Muted)
            }
        }
    }
    if (showEditor) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                {
                    picking = chat.id
                    openFile.launch(
                        arrayOf(
                            "text/*",
                            "application/json",
                            "application/xml",
                            "application/yaml",
                            "application/octet-stream",
                        )
                    )
                },
                enabled = idle && !ai.needsReset,
            ) {
                Icon(Icons.Outlined.AttachFile, "添加文本附件，限 32 KiB")
            }
            OutlinedTextField(
                ai.draft,
                { if (it.length <= 12000) ai.draft = it },
                Modifier.weight(1f),
                enabled = idle && !ai.needsReset,
                placeholder = {
                    Text(if (ai.streaming) "正在回答…" else "询问 Codex…", fontSize = 15.sp)
                },
                shape = RoundedCornerShape(16.dp),
                maxLines = 5,
            )
            if (ai.streaming)
                FilledIconButton(
                    ai::stop,
                    Modifier.size(50.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Bad),
                ) {
                    Icon(Icons.Outlined.Stop, "停止回复")
                }
            else
                FilledIconButton(
                    {
                        if (isolated && inspectionAddress(ai.draft) != null) inspect = true
                        else ai.send()
                    },
                    Modifier.size(50.dp),
                    enabled = ai.canSend && !ai.needsReset,
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Send, "发送给 Codex")
                }
        }
    }
    attachment?.let { DraftReview(vm, it, "本机 UTF-8 文本", chat.id) { attachment = null } }
    if (settings) AssistantSettings(vm) { settings = false }
    if (inspect && showEditor && isolated) InspectionPicker(vm) { inspect = false }
    if (history) AssistantHistory(vm) { history = false }
    if (account)
        AssistantSheet("账号和额度", { account = false }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AccountPanel(vm)
                if (ai.message.isNotBlank()) Note(ai.message, Warning)
            }
        }
    if (confirmNew)
        Confirm("放弃未发送的草稿？", "开启空白对话不会移除已保存的历史。", "新建对话", { confirmNew = false }) {
            ai.newChat()
            confirmNew = false
        }
    if (confirmForget && ai.loginRecovery)
        Confirm("清除本机登录？", "下次使用需要重新登录。对话和服务器连接会保留。", "确认清除", { confirmForget = false }) {
            confirmForget = false
            ai.forgetLogin()
        }
    ai.pending?.let { approval -> key(approval) { ApprovalSheet(ai, approval) } }
}

@Composable
private fun WelcomeChat(vm: LoomModel, open: () -> Unit) {
    val ai = vm.assistant
    val mode = ai.chat.targets.effective(ai.chat.options.plan).access
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Symbol(Icons.Outlined.AutoAwesome)
        Text(
            when (mode) {
                Access.Isolated -> "想排查什么问题？"
                Access.Monitor -> "检查已选服务器"
                Access.Confirm -> "在你确认后执行"
            },
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Note(
            when (mode) {
                Access.Isolated -> "当前只发送对话内容。点「选主机巡检」可按名称或 IP 前缀查找服务器，先在手机上查看最新读数。"
                Access.Monitor -> "模型可按代号读取所选主机的脱敏状态和历史指标。查询会建立 SSH 连接，不开放命令与文件工具。"
                Access.Confirm -> "模型可读取脱敏指标。命令和文件请求需逐次批准，执行后另行审阅是否分享输出。"
            },
            if (mode == Access.Confirm) Warning else Muted,
        )
        OutlinedButton(open, Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("选择服务器、模式和模型")
        }
        if (ai.draft.isEmpty()) {
            val suggestions =
                if (mode == Access.Isolated) listOf("如何区分 CPU 持续高负载与短时峰值？", "磁盘用量持续上升，先查哪些指标？")
                else listOf("检查所有已选服务器，按风险排序并说明依据。", "分析 S1 最近 6 小时的内存和网络变化。")
            suggestions.forEach { suggestion ->
                Row(
                    Modifier.fillMaxWidth()
                        .background(Panel, RoundedCornerShape(14.dp))
                        .clickable { ai.draft = suggestion }
                        .padding(15.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(suggestion, Modifier.weight(1f), fontSize = 14.sp)
                    Icon(Icons.Outlined.NorthWest, null, Modifier.size(16.dp), tint = Muted)
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(text: String, user: Boolean, streaming: Boolean = false) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth()
            .padding(start = if (user) 20.dp else 0.dp)
            .background(if (user) Color(0xFF12343E) else Panel, RoundedCornerShape(15.dp))
            .padding(14.dp, 8.dp, 14.dp, 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (user) "你" else "Codex",
                Modifier.weight(1f),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (user) Ink else Accent,
            )
            IconButton({ copyText(context, text) }, Modifier.size(38.dp)) {
                Icon(Icons.Outlined.ContentCopy, "复制消息", Modifier.size(16.dp), tint = Muted)
            }
        }
        if (user || streaming)
            SelectionContainer { Text(text, fontSize = 15.sp, lineHeight = 24.sp) }
        else AssistantMarkup(text)
    }
}

private fun openLoginPage(context: Context, url: String) {
    context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
}

@Composable
private fun AccountPanel(vm: LoomModel) {
    val ai = vm.assistant
    val current = ai.account
    val login = ai.login
    val context = LocalContext.current
    PanelBox {
        when {
            current != null -> {
                Label(if (ai.rememberLogin) "已登录 · 本机已保存" else "已登录 · 仅本次", Good)
                Section(current)
                if (ai.quota.isNotBlank()) Note(ai.quota, Accent)
                if (current.startsWith("ChatGPT"))
                    TextButton(ai::checkQuota, enabled = !ai.busy) { Text("查询使用额度") }
                OutlinedButton(ai::refresh, Modifier.fillMaxWidth(), enabled = !ai.busy) {
                    Text("刷新账号和模型")
                }
                TextButton(ai::logout, enabled = !ai.busy) { Text("退出账号", color = Bad) }
            }
            login != null -> {
                Label("等待浏览器授权", Warning)
                Section("在这台手机上完成登录")
                Note("请在浏览器的 OpenAI 页面完成授权，然后返回巡燕。应用会自动确认登录，等待时间最多 5 分钟。")
                OutlinedButton(
                    { ai.launchLogin(login, reopen = true) { openLoginPage(context, it) } },
                    Modifier.fillMaxWidth(),
                    enabled = !ai.busy,
                ) {
                    Text("重新打开登录页")
                }
                TextButton({ ai.cancelLogin() }, enabled = !ai.busy) { Text("取消登录") }
            }
            else -> {
                var useKey by remember { mutableStateOf(false) }
                var secret by remember { mutableStateOf("") }
                Symbol(Icons.Outlined.AutoAwesome)
                Section("登录 Codex")
                Note("用浏览器登录 ChatGPT，或输入单独计费的 API Key。")
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = ai.rememberLogin,
                            enabled = !ai.busy,
                            role = Role.Checkbox,
                            onValueChange = ai::remember,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(ai.rememberLogin, null, enabled = !ai.busy)
                    Spacer(Modifier.width(10.dp))
                    Text("在此设备记住登录")
                }
                Button(
                    {
                        secret = ""
                        useKey = false
                        ai.browserLogin()
                    },
                    Modifier.fillMaxWidth(),
                    enabled = !ai.busy,
                ) {
                    Text("使用 ChatGPT 登录")
                }
                if (!useKey)
                    OutlinedButton({ useKey = true }, Modifier.fillMaxWidth(), enabled = !ai.busy) {
                        Text("使用 API Key")
                    }
                else {
                    SecretInput(secret, { secret = it.take(1024) }, "OpenAI API Key")
                    Row {
                        TextButton({
                            useKey = false
                            secret = ""
                        }) {
                            Text("取消")
                        }
                        Spacer(Modifier.weight(1f))
                        FilledTonalButton(
                            {
                                ai.apiLogin(secret.trim())
                                secret = ""
                            },
                            enabled = !ai.busy && secret.isNotBlank(),
                        ) {
                            Text("载入密钥")
                        }
                    }
                }
                if (ai.busy) Note(ai.phase, Accent)
            }
        }
        HorizontalDivider(color = Hair)
        Note(
            if (ai.rememberLogin)
                "登录凭据在本机加密保存。解锁后打开助手会自动恢复账号。退出账号会清除本机登录，保留对话历史。"
            else "仅本次登录。锁屏或进入后台 1 分钟后需重新登录。等待网页授权时可切到浏览器。"
        )
    }
}
