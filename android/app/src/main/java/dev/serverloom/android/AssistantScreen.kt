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
    var reviewing by remember(ai.proposal) { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var showAudit by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf(false) }
    var inspect by remember(chat.id) { mutableStateOf(false) }
    val current = ai.turn
    var tuning by remember(current) { mutableStateOf(false) }
    var showQuestion by remember(ai.question) { mutableStateOf(false) }
    var showMaterials by remember(chat.id) { mutableStateOf(false) }
    var confirmNew by remember { mutableStateOf(false) }
    var confirmCompact by remember(chat, ai.compact, ai.draft, ai.materials, ai.inspection, ai.selectedModel) {
        mutableStateOf(false)
    }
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
        "CMR ${BuildConfig.CMR_VERSION} · " +
            when {
                ai.connected && ai.account != null -> "已登录"
                login != null -> "等待网页登录"
                ai.connected -> "已就绪"
                ai.busy -> "启动中"
                else -> "未连接"
            },
    ) {
        GlassAction({ account = true }, enabled = idle && ai.connected) {
            Icon(Icons.Outlined.AccountCircle, "账号和用量")
        }
        GlassAction({ showAudit = false; history = true }, enabled = idle) { Icon(Icons.Outlined.History, "对话与审批记录") }
        GlassAction(
            { if (ai.draft.isBlank() && ai.supplement.isBlank() && !ai.hasInspectionDraft && ai.editedResult == null) ai.newChat() else confirmNew = true },
            enabled = idle,
        ) {
            Icon(Icons.Outlined.AddComment, "新建对话", tint = Accent)
        }
    }
    if (ai.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val showEditor = ai.connected && ai.account != null
    val isolated = chat.targets.access == Access.Isolated
    val outstanding = ai.records.count { it.uncertain }
    if (idle && (outstanding > 0 || (ai.receiptRequired && ai.records.any(ai::canReconcile)))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            val notice = if (outstanding > 0)
                "仍有 ${outstanding} 条命令待核实，已暂停相关主机的命令执行。"
            else "有本机回执待核对，核对时不会重新执行命令。"
            Note(notice, Warning, Modifier.weight(1f))
            TextButton({ showAudit = true; history = true }) { Text("核对记录") }
        }
    }
    if (showEditor) {
        if (idle && (ai.materials.isNotEmpty() || ai.editedResult != null)) {
            TextButton({ showMaterials = true }) {
                Text("核对附件 · 已选 ${ai.materials.size}" + if (ai.editedResult != null) " · 编辑结果未附加" else "")
            }
        }
        if (idle && ai.compact) Note("将压缩选定的原生分支后追问，可能消耗额外额度。", Warning)
        if (idle && ai.inspection != null)
            Note("${ai.inspection?.alias} · 发送前核对本轮巡检", Accent, Modifier.padding(horizontal = 16.dp))
        if (idle && ai.proposal != null) {
            OutlinedButton({ reviewing = true },
                Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                enabled = !ai.needsReset && ai.draft.isBlank() && ai.materials.isEmpty()) { Text("核对计划并执行") }
        }
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .phoneGlass()
                .clickable(idle) { settings = true }
                .padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val actual = chat.targets.effective(chat.options.plan)
            Column(Modifier.weight(1f)) {
                val selected =
                    actual.targets.mapIndexed { i, t ->
                        "S${i+1} " + (t.find(vm.inventory.hosts)?.name ?: "目标失效")
                    }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Label(actual.access.title, if (actual.access == Access.Confirm) Warning else Accent)
                    Text(
                        selected.joinToString(" · ").ifEmpty { "未绑定服务器" },
                        modifier = Modifier.weight(1f),
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    ai.selectedModel.ifBlank { "未选择模型" },
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Keep mode and service visible even with a long model name or the inspection button.
                Text(
                    listOf(
                        if (chat.options.plan) "规划" else "普通",
                        effortName(chat.options.effort),
                        if (chat.options.fast) "Fast" else "标准",
                    ).joinToString(" · "),
                    modifier = Modifier.fillMaxWidth(),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = Muted,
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
    PhoneList(
        Modifier.weight(1f).fillMaxWidth(),
        state = list,
        contentPadding = PaddingValues(14.dp, 10.dp, 14.dp, 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        chat.turns.forEachIndexed { i, entry ->
            item("u$i") { MessageBubble(entry.prompt, true) }
            item("a$i") {
                Column {
                    MessageBubble(entry.answer, false)
                    if (entry.receipt.isNotBlank()) Note(entry.receipt)
                }
            }
        }
        if (ai.streaming) {
            item("sending") { MessageBubble(ai.prompt, true) }
            item("receiving") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Note(ai.phase, Accent)
                    if (ai.progress.isNotBlank()) Note(ai.progress)
                    if (ai.grantBalance.isNotEmpty()) Note(if (ai.grantRemainingSeconds > 0)
                        "${ai.grantBalance} · 余 ${ai.grantRemainingSeconds} 秒" else "委托已到期", Accent)
                    current?.let { control ->
                        val setting = control.options
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Note(effortName(setting.effort) + if (setting.fast) " · Fast" else "", Accent)
                            if (control.tunable) TextButton({ tuning = true }, enabled = !ai.tuning && !ai.adding) {
                                Text("调整本轮")
                            }
                        }
                    }
                    if (ai.question?.blocking == false)
                        TextButton({ showQuestion = true }) { Text("回答 Codex 提问") }
                    ai.steps.forEach { Note(it) }
                    if (ai.paused) {
                        OutlinedButton(ai::resume) { Text("继续当前目标") }
                    } else if (ai.reply.isNotEmpty()) MessageBubble(ai.reply, false, streaming = true)
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        } else {
            if (!ai.connected) {
                item {
                    EmptyState(
                        Icons.Outlined.Memory,
                        if (ai.loginRecovery) "暂未恢复登录" else "巡燕诊断助手",
                        if (ai.loginRecovery) "请检查网络后重新连接。也可以清除本机登录后重新授权。"
                        else "使用 Codex Mobile Runtime 处理目标和审批。模型需要联网，手动连接和巡检独立可用。",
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
            if (ai.progress.isNotBlank()) item { Note(ai.progress) }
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
        if (ai.streaming || ai.supplement.isNotBlank()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(ai.supplement, { ai.editSupplement(current, it) },
                    Modifier.weight(1f), enabled = !ai.adding, maxLines = 3,
                    label = { Text(if (ai.streaming) "本轮补充指令" else "未确认送达的草稿") })
                // Removing the active button also cancels a press that spans two Core turns.
                if (ai.streaming) key(current, ai.supplementStale) {
                    if (current != null && ai.supplementStale) {
                        TextButton({ ai.retargetSupplement(current) }, enabled = ai.canAddress(current)) { Text("改到本轮") }
                    } else {
                        TextButton({ ai.steer(current) }, enabled = ai.canAddress(current)) { Text("追加") }
                    }
                } else TextButton(ai::moveSupplementToDraft,
                    enabled = ai.draft.isEmpty() && !ai.adding && ai.supplement.length <= 12_000) { Text("放入输入框") }
            }
            if (ai.streaming && current != null && ai.supplementStale)
                Note("轮次或推理设置已变，草稿未发送。核对后可改到第 ${current.frame.coreTurns} 轮，再点「追加」。", Warning)
            if (ai.supplement.length > (if (ai.streaming) 64_000 else 12_000))
                Note("内容超过当前输入上限，已保留，未发送。请缩短后再试。", Warning)
        }
        if (isolated && ai.draft.isNotBlank() && !ai.streaming)
            Text(
                "仅对话会发送你输入的地址。如需本机查找，请点「选主机巡检」。",
                Modifier.padding(horizontal = 16.dp),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = Muted,
            )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
                .phoneGlass("dock").padding(5.dp),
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
                    { ai.stop() },
                    Modifier.size(50.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Bad),
                ) {
                    Icon(Icons.Outlined.Stop, "停止回复")
                }
            else
                FilledIconButton(
                    { if (ai.compact) confirmCompact = true else ai.send() },
                    Modifier.size(50.dp),
                    enabled = ai.canSend && !ai.needsReset,
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Send, "发送给 Codex")
                }
        }
    }
    attachment?.let { DraftReview(vm, it, "本机 UTF-8 文本", chat.id) { attachment = null } }
    if (showMaterials && idle) AssistantSheet("本次附件", { showMaterials = false }) {
        Column(Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState())) {
            Note("仅作为资料随下一次提问发送，不授予操作权限。已发出的内容仍可能出现在同范围原生历史内。")
            val submitted = ai.materials
            val model = ai.selectedModel
            val provider = ai.destination ?: ai.account
            Note("接收方 · ${provider ?: "未登录"} · $model")
            submitted.forEach { item ->
                Section(item.title)
                CompleteText(item.text)
                TextButton({ ai.dropEvidence(item) }) { Text("移除此项") }
            }
            if (ai.materialReview) {
                Note("接收方或模型有变，请先核对以上附件。", Warning)
                OutlinedButton({ ai.reviewEvidence(submitted, model, provider) },
                    enabled = model in ai.catalog && provider != null) { Text("允许本次交给该模型") }
            }
            ai.editedResult?.let {
                Section("已拒绝回传 · 编辑结果仅在本机")
                SelectionContainer { Text(it.text) }
                TextButton({ ai.resolveEdited(true) }) { Text("加入本次附件") }
                TextButton({ ai.resolveEdited(false) }) { Text("舍弃本机修改版") }
            }
        }
        Button({ showMaterials = false }) { Text("返回草稿") }
    }
    ai.runPage?.let { page ->
        AssistantSheet("原生运行记录", ai::dismissPage) {
            Section(page.model)
            Note(page.usage)
            Column(Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState())) {
                page.lines.forEach { Note(it) }
            }
            if (page.earlier > 0) TextButton({ ai.viewTurns(page.discussion, page.index, page.earlier) },
                enabled = !ai.busy) { Text("更早记录") }
            Button(ai::dismissPage) { Text("关闭") }
        }
    }
    if (settings) AssistantSettings(vm) { settings = false }
    if (reviewing) ai.proposal?.let { DiagnosticPlanSheet(ai, it) { reviewing = false } }
    ai.preview?.let { InspectionSheet(ai, it) }
    if (inspect && showEditor && isolated) InspectionPicker(vm) { inspect = false }
    if (history) AssistantHistory(vm, showAudit) { history = false }
    if (account)
        AssistantSheet("账号和用量", { account = false }) {
            Column(Modifier.phoneVertical(rememberScrollState())) {
                AccountPanel(vm)
                if (ai.message.isNotBlank()) Note(ai.message, Warning)
            }
        }
    ai.checkRequest?.let { item ->
        AlertDialog(onDismissRequest = { ai.testModel(item, false) },
            title = { Text("运行合成样例？") },
            text = {
                Column(Modifier.phoneVertical(rememberScrollState())) {
                    Text(ai.destination ?: "OpenAI")
                    Text(item.summary)
                    Note("会发送固定的测试内容，可能计费。不会访问主机、对话或操作记录。", Warning)
                }
            },
            dismissButton = { TextButton({ ai.testModel(item, false) }) { Text("取消") } },
            confirmButton = { Button({ ai.testModel(item, true) }) { Text("仅检查这一次") } })
    }
    if (confirmCompact && ai.compact && idle)
        Confirm("压缩分支后发送？", "将由原模型压缩所选回复之前的上下文，可能损失细节并消耗额外额度。原对话不变。",
            "压缩并发送", { confirmCompact = false }) {
            confirmCompact = false
            if (ai.compact && ai.canSend && !ai.needsReset) ai.send()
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
    ai.reviewThread?.let { ThreadReview(vm, it, true, ai::dismissThread) }
    if (tuning && current?.tunable == true) CurrentTurnSheet(ai, current) { tuning = false }
    ai.question?.takeIf { it.blocking || showQuestion }?.let { question ->
        key(question) { QuestionSheet(ai, question) { showQuestion = false } }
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
        AssistantMark()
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
                Access.Monitor -> "仅开放所选主机的状态和历史指标。查询前确认 SSH 读取，之后再决定是否发送摘要。"
                Access.Confirm -> "监控、文件和命令逐次确认。先核对主机和操作，再决定是否把结果发给模型。"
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
                        .phoneGlass()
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
            .background(if (user) veil.ui.LocalVeil.current.colors.solidSelect else Panel, RoundedCornerShape(15.dp))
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
        if (user || streaming || text.length > 18_000)
            CompleteText(text)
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
                Label(when {
                    ai.destination != null -> "自建服务 · 仅本次连接"
                    ai.rememberLogin -> "已登录 · 本机已保存"
                    else -> "已登录 · 仅本次"
                }, Good)
                Section(current)
                ai.destination?.let { url ->
                    SelectionContainer { Note(url) }
                    if (url.startsWith("http://")) Note("明文连接，操作结果和对话可能被旁路读取。", Warning)
                    OutlinedButton(ai::saveService, Modifier.fillMaxWidth(),
                        enabled = !ai.busy && ai.selectedModel.isNotEmpty()) { Text("保存地址和当前模型") }
                }
                if (ai.tokens > 0) Note("本轮用量  ${ai.tokens} tokens", Accent)
                if (!ai.busy && !ai.streaming && (ai.chatGptUsage || ai.hasRunUsage)) {
                    key(ai.usageVersion) {
                        AssistantUsage(ai.chatGptUsage, ai.hasRunUsage, ai::readQuota, ai::lastRunBytes)
                    }
                }
                val usagePage = when (current) {
                    "ChatGPT" -> "https://chatgpt.com/codex/settings/usage"
                    "OpenAI API Key" -> "https://platform.openai.com/usage"
                    else -> null
                }
                if (usagePage != null) {
                    TextButton({
                        try { openLoginPage(context, usagePage) }
                        catch (_: RuntimeException) { ai.message = "无法打开浏览器，请检查默认应用。" }
                    }, enabled = !ai.busy) { Text("在浏览器查看账号用量") }
                    Note("请核对浏览器登录的账号。巡燕不会通过链接传递登录凭据。")
                }
                OutlinedButton(ai::refresh, Modifier.fillMaxWidth(), enabled = !ai.busy) {
                    Text("刷新账号和模型")
                }
                if (ai.selectedModel.isNotEmpty()) {
                    var probes by remember { mutableStateOf(false) }
                    Box {
                        TextButton({ probes = true }, enabled = !ai.busy) { Text("检查模型能力") }
                        DropdownMenu(probes, { probes = false }) {
                            ProbeKind.entries.forEach { kind ->
                                DropdownMenuItem({ Text(kind.label) }, {
                                    probes = false
                                    ai.reviewModel(kind)
                                })
                            }
                        }
                    }
                }
                TextButton(ai::logout, enabled = !ai.busy) { Text(if (ai.destination == null) "退出账号" else "断开自建服务", color = Bad) }
            }
            login != null -> {
                Label("等待浏览器授权", Warning)
                Section("在这台手机上完成登录")
                Note("请在浏览器的 OpenAI 页面完成授权，然后返回巡燕。应用会自动确认登录，等待时间最多 5 分钟。")
                Note("如果浏览器未打开，请取消后重新登录。每次链接仅能打开一次。")
                TextButton({ ai.cancelLogin() }, enabled = !ai.busy) { Text("取消登录") }
            }
            else -> {
                var useKey by remember { mutableStateOf(false) }
                var secret by remember { mutableStateOf("") }
                AssistantMark()
                Section("登录 Codex")
                Note("首次使用新版助手需重新授权。用浏览器登录 ChatGPT，或输入单独计费的 API Key。")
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
        if (login == null) ServicePanel(ai)
        HorizontalDivider(color = Hair)
        Note(
            if (ai.destination != null) "保存地址和模型不会保存自建密钥。断开后需要重新确认接收方。"
            else if (ai.rememberLogin)
                "长期登录副本由设备密钥加密。解锁后打开助手会尝试恢复。退出账号会清除当前登录，保留本机对话。"
            else "仅本次登录。锁屏或进入后台 1 分钟后需重新登录。等待网页授权时可切到浏览器。"
        )
    }
}

@Composable
private fun ServicePanel(ai: Assistant) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<SavedService?>(null) }
    var address by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<ServiceReview?>(null) }
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        ai.message = if (it) "已允许访问本地网络，请重新确认接收方。" else "未授权本地网络，本次未连接。"
    }
    TextButton({
        expanded = !expanded
        saved = null
        address = ""
        key = ""
    }, enabled = !ai.busy) { Text(if (expanded) "收起自建服务" else "连接自建 Responses 服务") }
    if (!expanded) return
    ai.services.forEach { row ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({
                saved = row
                address = row.url
                key = ""
            }, Modifier.weight(1f), enabled = !ai.busy) { Text("${row.url} · ${row.model}") }
            TextButton({
                ai.forgetService(row)
                saved = null
                key = ""
            }, enabled = !ai.busy) { Text("移除") }
        }
    }
    OutlinedTextField(address, {
        if (address != it) key = ""
        saved = null
        address = it.take(512)
    }, Modifier.fillMaxWidth(), enabled = !ai.busy, singleLine = true,
        label = { Text("API 根地址（通常含 /v1）") })
    if (!address.trim().startsWith("http://") && saved?.needsKey != false)
        SecretInput(key, { key = it.take(8192) }, "自建密钥（免密请留空）")
    else Note("免密连接。HTTP 仅限安装包已放行的私网地址。")
    saved?.let { Note("将核对原模型 ${it.model}，不会自动换用其他模型。") }
    OutlinedButton({
        try {
            review = ServiceReview(address, key.trim(), saved)
            key = ""
        } catch (_: IllegalArgumentException) {
            ai.message = "请核对地址和凭据。密钥仅可用于 HTTPS，地址不能带账号或查询参数。"
        }
    }, Modifier.fillMaxWidth(), enabled = !ai.busy && address.isNotBlank() &&
        (saved?.needsKey != true || key.isNotEmpty())) { Text("核对自建服务") }
    review?.let { item ->
        AlertDialog(onDismissRequest = { review = null }, title = { Text("确认模型接收方") },
            text = {
                Column(Modifier.phoneVertical(rememberScrollState())) {
                    SelectionContainer { Text(item.url) }
                    Text(if (item.key == null) "免密访问" else "发送本次提供的自建密钥")
                    if (item.cleartext) Note("HTTP 明文传输，网络上的其他人可能读取或修改内容。", Warning)
                    Note("确认后读取模型目录。之后主动发送的对话和批准回传的资料会交给该服务。")
                }
            },
            dismissButton = { TextButton({ review = null }) { Text("取消") } },
            confirmButton = {
                Button({
                    review = null
                    if (item.local && android.os.Build.VERSION.SDK_INT >= 37 &&
                        context.applicationInfo.targetSdkVersion >= 37 &&
                        context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                        request.launch(permission)
                    else {
                        expanded = false
                        ai.connect(item)
                    }
                }) { Text("同意读取目录") }
            })
    }
}
