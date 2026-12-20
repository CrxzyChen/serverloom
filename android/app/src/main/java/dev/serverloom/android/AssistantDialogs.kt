package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun AssistantSheet(
    title: String,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                color = Panel,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title,
                            Modifier.weight(1f),
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        IconButton(close) { Icon(Icons.Outlined.Close, "关闭") }
                    }
                    content()
                }
            }
        }
    }
}

@Composable
internal fun AssistantSettings(vm: LoomModel, close: () -> Unit) {
    val ai = vm.assistant
    val chat = ai.chat
    var picked by remember { mutableStateOf(chat.targets.targets) }
    var access by remember { mutableStateOf(chat.targets.access) }
    var model by remember { mutableStateOf(chat.options) }
    var showModels by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    val catalog = ai.catalog
    val selected = catalog?.models?.firstOrNull { it.id == model.model }
    val pinned = chat.turns.isNotEmpty()
    val fixedTargets = pinned || ai.hasInspectionDraft
    val hosts = vm.inventory.hosts.assistantMatches(filter)
    AssistantSheet("模型与目标", close) {
        LazyColumn(
            Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Box {
                    OutlinedButton(
                        { showModels = true },
                        Modifier.fillMaxWidth(),
                        enabled = selected != null,
                    ) {
                        Text(selected?.label ?: "模型列表未就绪", Modifier.weight(1f))
                        Icon(Icons.Outlined.ArrowDropDown, null)
                    }
                    DropdownMenu(showModels, { showModels = false }) {
                        catalog?.models?.forEach { m ->
                            DropdownMenuItem(
                                { Text(m.label) },
                                {
                                    model = model.copy(model = m.id, effort = m.standard)
                                    showModels = false
                                },
                            )
                        }
                    }
                }
                Note("推理强度")
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    selected?.efforts?.forEach { effort ->
                        FilterChip(
                            model.effort == effort,
                            { model = model.copy(effort = effort) },
                            { Text(effort) },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Section("规划模式")
                        Note("只制定计划，暂停命令和文件工具。")
                    }
                    Switch(
                        model.plan,
                        { model = model.copy(plan = it) },
                        enabled = catalog?.canPlan == true,
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Hair)
                Section("授权范围")
                if (pinned) Note("已有消息。若需更换主机或权限，请新建对话。", Warning)
                if (ai.hasInspectionDraft) Note("S1 对应刚检查的主机。如需更换主机，请新建对话。")
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Access.entries.forEach { mode ->
                        FilterChip(
                            access == mode,
                            {
                                access = mode
                                if (mode == Access.Isolated) picked = emptyList()
                            },
                            { Text(mode.title) },
                            enabled = !pinned && !(ai.hasInspectionDraft && mode == Access.Isolated),
                        )
                    }
                }
                Note(
                    when {
                        access == Access.Isolated -> "仅发送你输入的内容和这段对话的历史。"
                        access == Access.Monitor || model.plan -> "允许查询选中主机的状态和历史摘要。只发送代号、时间、阈值和指标。"
                        else -> "允许查询脱敏指标。每次执行 SSH、列目录或读取文件都需审批，回传输出还需你审阅。"
                    },
                    if (access == Access.Confirm && !model.plan) Warning else Muted,
                )
            }
            if (access != Access.Isolated) {
                item {
                    if (vm.inventory.hosts.isEmpty()) Note("台账为空，请先从服务器页添加或导入连接。", Warning)
                    else {
                        Section("选择主机  ${picked.size} / 8")
                        if (!fixedTargets)
                            OutlinedTextField(
                                filter,
                                { filter = it.take(80) },
                                Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("搜索名称、地址或分组") },
                            )
                        if (hosts.isEmpty()) Note("没有匹配的主机，请核对地址或修改搜索条件。")
                    }
                }
                items(hosts.filter { !fixedTargets || it.binding() in picked }, key = { it.id }) { h ->
                    val bound = h.binding()
                    val index = picked.indexOf(bound)
                    val available = vm.available(h)
                    val canChange =
                        !fixedTargets && (index >= 0 || (picked.size < 8 && h.missing == null))
                    val toggle = {
                        if (index >= 0) picked = picked - bound else picked = picked + bound
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .background(Raised, RoundedCornerShape(12.dp))
                            .clickable(canChange) { toggle() }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(index >= 0, null, enabled = canChange)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                (if (index >= 0) "S${index+1} · " else "") + h.name,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Note(h.address)
                            h.missing?.let { Note(it, Warning) }
                        }
                        if (h.missing == null && !available)
                            TextButton({ vm.requireAuth(h) {} }) { Text("解锁") }
                    }
                }
                if (picked.any { it.find(vm.inventory.hosts)?.let(vm::available) != true })
                    item { Note("请先解锁已选连接。", Warning) }
            }
        }
        Button(
            {
                ai.choose(CoreScope(picked, access), model)
                close()
            },
            Modifier.fillMaxWidth(),
            enabled =
                selected != null &&
                    (access == Access.Isolated ||
                        picked.isNotEmpty() &&
                            picked.all { it.find(vm.inventory.hosts)?.let(vm::available) == true }),
        ) {
            Text("应用设置")
        }
    }
}

@Composable
internal fun AssistantHistory(vm: LoomModel, close: () -> Unit) {
    val ai = vm.assistant
    var audit by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<Discussion?>(null) }
    var resume by remember { mutableStateOf<Discussion?>(null) }
    AssistantSheet("本机记录", close) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(!audit, { audit = false }, { Text("对话") })
            FilterChip(audit, { audit = true }, { Text("操作记录") })
        }
        if (audit) {
            Note("保留最近 200 条。摘要为操作内容的 SHA-256，记录不保存命令和输出原文。")
            if (ai.book.audit.isEmpty()) Note("暂无服务器工具调用。")
            LazyColumn(
                Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(ai.book.audit) { decision ->
                    val name = decision.target.find(vm.inventory.hosts)?.name ?: "原连接已变更"
                    Column {
                        Section("$name · ${decision.action}")
                        Note("${decision.at.moment(true)} · ${decision.outcome}", Accent)
                        SelectionContainer {
                            Text(
                                decision.digest,
                                color = Muted,
                                fontFamily = Mono,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    HorizontalDivider(color = Hair)
                }
            }
        } else {
            Note("本机加密保存近期对话，最多 30 个。退出账号后仍可查看。")
            if (ai.book.history.isEmpty()) Note("暂无已完成的对话。")
            LazyColumn(
                Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(ai.book.history, key = { it.id }) { item ->
                    Row(
                        Modifier.fillMaxWidth()
                            .background(Raised, RoundedCornerShape(14.dp))
                            .clickable(!ai.busy) { resume = item }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Note(
                                "${item.at.moment(true)} · ${item.turns.size} 轮 · ${item.targets.access.title}"
                            )
                        }
                        IconButton({ remove = item }, enabled = !ai.busy) {
                            Icon(Icons.Outlined.DeleteOutline, "移除本机对话", tint = Muted)
                        }
                    }
                }
            }
        }
    }
    remove?.let { item ->
        Confirm("从本机移除对话？", "操作记录会保留，已发送给模型服务的内容不受影响。", "移除", { remove = null }) {
            ai.forget(item)
            remove = null
        }
    }
    resume?.let { item ->
        Confirm(
            "打开对话？",
            "查看历史不会联网发送。再次发送时会带上这 ${item.turns.size} 轮对话的文本，审批不会沿用。" +
                if (ai.draft.isNotBlank()) "当前草稿将被替换。" else "",
            "打开",
            { resume = null },
        ) {
            ai.restore(item)
            resume = null
            close()
        }
    }
}

@Composable
internal fun ApprovalSheet(ai: Assistant, item: Consent) {
    val share = item.kind == ConsentKind.Share
    val question = item.kind == ConsentKind.Question
    val execute = item.kind == ConsentKind.Execute
    val deny = { ai.respond(item, null) }
    val context = LocalContext.current
    var reply by remember { mutableStateOf(if (share) item.content else "") }
    var confirmed by remember { mutableStateOf(false) }
    AssistantSheet(
        when {
            share -> "审阅回传内容"
            question -> "回答 Codex"
            else -> "待审批 · 仅限一次"
        },
        deny,
    ) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Label(item.title, if (execute) Warning else Accent)
            item.target?.let { h ->
                Section(h.name)
                SelectionContainer {
                    Text(h.address, fontFamily = Mono, color = Ink, fontSize = 14.sp)
                }
                if (!share) Note(h.pins.joinToString("\n"))
            }
            if (share) {
                Note("请检查并删除敏感内容。下方文本会发送给模型，自动遮盖可能遗漏机密。", Warning)
                OutlinedTextField(
                    reply,
                    { reply = it.take(24576) },
                    Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 12,
                    textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, fontFamily = Mono),
                    label = { Text("可编辑的输出") },
                )
                TextButton({ copyText(context, reply) }) { Text("复制输出") }
            } else if (question) {
                Text(item.content)
                Note("请勿在回答中填写口令或密钥。")
                item.options.forEach { choice ->
                    OutlinedButton({ reply = choice }, Modifier.fillMaxWidth()) { Text(choice) }
                }
                OutlinedTextField(
                    reply,
                    { reply = it.take(1500) },
                    label = { Text("回答") },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Note(
                    if (execute) "命令将按当前 SSH 用户权限执行，可能修改远端。断开连接不保证命令终止。"
                    else "将连接此主机并读取以下路径。回传前可再次审阅。",
                    Warning,
                )
                SelectionContainer {
                    Text(
                        item.content,
                        Modifier.fillMaxWidth()
                            .background(CanvasColor, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        fontFamily = Mono,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                    )
                }
                if (execute)
                    Row(
                        Modifier.fillMaxWidth().clickable { confirmed = !confirmed },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(confirmed, { confirmed = it })
                        Text("已核对主机和完整命令", fontSize = 14.sp)
                    }
            }
            Note("2 分钟内有效。切到后台会取消本轮。")
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(deny) { Text(if (share) "不分享" else if (question) "跳过" else "拒绝") }
            Spacer(Modifier.weight(1f))
            Button(
                { ai.respond(item, if (share || question) reply else "approved") },
                enabled = (!execute || confirmed) && (!(share || question) || reply.isNotBlank()),
            ) {
                Text(
                    when {
                        share -> "发送审阅内容"
                        question -> "提交回答"
                        execute -> "执行一次"
                        else -> "允许读取"
                    }
                )
            }
        }
    }
}
