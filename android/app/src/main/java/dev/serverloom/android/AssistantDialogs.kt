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
    var limits by remember { mutableStateOf(chat.limits) }
    var access by remember { mutableStateOf(chat.targets.access) }
    var model by remember { mutableStateOf(chat.options) }
    var request by remember(picked, access) {
        mutableStateOf(ai.inspection?.takeIf { picked == chat.targets.targets && access == chat.targets.access })
    }
    val menu = ai.menus[model.model] ?: ThinkingMenu()
    var showModels by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    val catalog = ai.catalog
    val selected = catalog.firstOrNull { it == model.model }
    val pinned = chat.turns.isNotEmpty()
    val fixedTargets = pinned || ai.hasInspectionDraft
    val canDelegate = !model.plan && !ai.compact && picked.size == 1 && access == Access.Monitor
    val contract = if (canDelegate || pinned) limits else limits.copy(allowWait = false)
    val hosts = vm.inventory.hosts.assistantMatches(filter)
    AssistantSheet("模型与目标", close) {
        PhoneList(
            Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Box {
                    OutlinedButton(
                        { showModels = true },
                        Modifier.fillMaxWidth(),
                        enabled = catalog.isNotEmpty(),
                    ) {
                        Text(selected ?: if (catalog.isEmpty()) "请刷新模型列表" else "请选择模型", Modifier.weight(1f))
                        Icon(Icons.Outlined.ArrowDropDown, null)
                    }
                    DropdownMenu(showModels, { showModels = false }) {
                        catalog.forEach { m ->
                            DropdownMenuItem(
                                { Text(m) },
                                {
                                    model = ai.remembered(m, model.plan)
                                    showModels = false
                                },
                            )
                        }
                    }
                }
                if (pinned && catalog.any { it != chat.options.model })
                    Note("同一账号下换模型，下一轮可沿用已披露的对话和工具结果。操作需重新授权。")
                if (selected != null) ThinkingControls(menu, model) { model = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Section("规划模式")
                        Note("先生成计划。规划时禁用命令和文件，执行前另行确认。")
                    }
                    Switch(
                        model.plan,
                        { model = model.copy(plan = it) },
                        enabled = !pinned,
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Hair)
                Section("授权范围")
                if (pinned) Note("已有消息。若需更换主机或权限，请新建对话。", Warning)
                if (ai.hasInspectionDraft) Note("本次资料限定当前主机范围。更换前请移除资料。")
                Row(
                    Modifier.phoneHorizontal(rememberScrollState()),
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
                            enabled = !pinned && !(ai.hasInspectionDraft && (mode == Access.Isolated || picked.isEmpty())),
                        )
                    }
                }
                Note(
                    when {
                        access == Access.Isolated -> "仅使用本次提问、会话历史和已选择的资料。"
                        access == Access.Monitor || model.plan -> "只读所选主机的状态和历史。默认逐次审批，可申请本轮委托。"
                        ai.planRoot -> "只开放监控和逐次审批的命令。文件请另建对话。"
                        else -> "每次查询指标、执行命令、列目录或读取文本都需确认。回传内容另行审批。"
                    },
                    if (access == Access.Confirm && !model.plan) Warning else Muted,
                )
            }
            item {
                Section("工作区预算")
                Note("每次发送 ${contract.calls} 次工具上限 · 10 分钟 · 180000 tokens。工具超时 ${contract.toolSeconds} 秒，单次审批 ${contract.approvalSeconds} 秒。连接仍有独立超时。")
                if (!pinned) {
                    RangeChips("工具调用上限", contract.calls, listOf(24, 40, 128, 256, 512, MAX_DIAGNOSTIC_CALLS)) {
                        limits = limits.copy(calls = it)
                    }
                    RangeChips("工具超时（秒）", contract.toolSeconds, listOf(30, 60, 120)) { limits = limits.copy(toolSeconds = it) }
                    RangeChips("审批超时（秒）", contract.approvalSeconds, listOf(30, 60, 120, 240)) { limits = limits.copy(approvalSeconds = it) }
                    if (canDelegate) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(contract.allowWait, { limits = limits.copy(allowWait = it) })
                        Text("允许 Codex 自主等待再查（仅支持时钟的模型，计入运行时长）")
                    }
                } else if (contract.allowWait) Note("此会话已开放原生等待，计入前台时长。")
            }
            if (access != Access.Isolated) {
                if (picked.isNotEmpty()) item {
                    InspectionControls(picked, vm.inventory.hosts, request, canDelegate, contract.calls) { request = it }
                }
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
                ai.choose(DiagnosticTargets(picked, access), model, request, contract)
                close()
            },
            Modifier.fillMaxWidth(),
            enabled =
                selected != null && menu.permits(model) &&
                    (request == null || (picked.isNotEmpty() && (!request!!.objective || canDelegate) &&
                        request!!.valid(DiagnosticTargets(picked, access), contract.calls))) &&
                    (access == Access.Isolated ||
                        picked.isNotEmpty() &&
                            picked.all { it.find(vm.inventory.hosts)?.let(vm::available) == true }),
        ) {
            Text("应用设置")
        }
    }
}

@Composable
internal fun AssistantHistory(vm: LoomModel, showAudit: Boolean, close: () -> Unit) {
    val ai = vm.assistant
    var audit by remember { mutableStateOf(showAudit) }
    var runs by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<Pair<OperationNote, Boolean>?>(null) }
    var remove by remember { mutableStateOf<Discussion?>(null) }
    var resume by remember { mutableStateOf<Discussion?>(null) }
    AssistantSheet("本机记录", close) {
        Row(Modifier.phoneHorizontal(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(!audit && !runs, { audit = false; runs = false }, { Text("对话") })
            FilterChip(audit && !runs, { audit = true; runs = false }, { Text("操作记录") })
            FilterChip(runs, { runs = true }, { Text("运行记录") })
        }
        if (runs) {
            Note("当前账号的本地运行记录，含原生线程与已发送的内容。线程文件受 Android 应用私有存储保护。")
            if (ai.runGroups.isEmpty()) Note("未找到可核对的记录。")
            if (ai.message.isNotBlank()) Note(ai.message, Warning)
            PhoneList(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ai.runGroups) { group ->
                    val title = ai.book.history.firstOrNull { it.id == group.discussion }?.title
                    Text(title ?: "仅有运行记录", maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Note("${group.at.moment(true)} · ${group.ids.size} 项任务")
                    OutlinedButton({ ai.previewRuns(group) }, enabled = !ai.busy) { Text("检查依赖与占用") }
                }
            }
        } else if (audit) {
            Note("操作记录仅保存摘要、授权决定和回执。已回传内容还可能保留在原生线程中。待核实记录会一直保留。")
            if (ai.book.audit.isEmpty() && ai.records.isEmpty()) Note("暂无服务器工具调用。")
            PhoneList(
                Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val ordered = ai.records.sortedWith(
                    compareByDescending<OperationNote> { it.uncertain }.thenByDescending(ai::canReconcile)
                )
                items(ordered, key = { it.operation }) { row ->
                    val name = row.target.find(vm.inventory.hosts)?.name ?: "原连接已变更"
                    Column {
                        Section("$name · ${row.title}")
                        Note("${row.at.moment(true)} · ${row.status.text}",
                            if (row.uncertain || row.status == Dispatch.Nonzero) Warning else Accent)
                        if (row.quality != SampleQuality.None) Note(row.quality.label)
                        row.exitCode?.let { Note("退出码 $it") }
                        Note("操作决定 · ${row.admittedBy.label} · 账号标识 ${row.actor.take(8)}")
                        Note(if (row.sentBy == DecisionBy.Unknown) row.disclosure.text
                            else "已回传 · ${row.sentBy.label}")
                        Note("连接 ${row.target.id.take(8)} · 修订 ${row.target.revision.take(8)}")
                        Note("目标 ${row.goal.take(8)} · 操作 ${row.operation.take(10)}")
                        if (row.checkedAt > 0) Note("核实时间  ${row.checkedAt.moment(true)}")
                        SelectionContainer { Text("操作摘要  ${row.digest}", color = Muted, fontFamily = Mono, fontSize = 11.sp) }
                        if (row.uncertain) {
                            Note("请先手动检查远端。不能确定时保留待核实状态。", Warning)
                            if (ai.account != null) {
                                Row {
                                    TextButton({ check = row to true }, enabled = !ai.busy) { Text("已确认执行") }
                                    TextButton({ check = row to false }, enabled = !ai.busy) { Text("已确认未执行") }
                                }
                            } else Note("登录并解锁后可登记人工核对结果。")
                        } else if (ai.canReconcile(row)) {
                            Note("仅核对本机已记录的结果，不会重发命令。")
                            TextButton({
                                ai.reconcileSaved(row)
                                close()
                            }, enabled = !ai.busy) { Text("核对本机回执") }
                        }
                    }
                    HorizontalDivider(color = Hair)
                }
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
            PhoneList(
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
    check?.let { (row, executed) ->
        Confirm(
            if (executed) "已在远端核实执行？" else "已在远端核实未执行？",
            "${row.target.find(vm.inventory.hosts)?.name ?: "原连接已变更"} · ${row.at.moment(true)}\n" +
                "仅登记核对结果并解除拦截。不会重发命令，也不会恢复旧目标。",
            "记录结果", { check = null },
        ) {
            check = null
            ai.resolve(row, executed)
            close()
        }
    }
    remove?.let { item ->
        Confirm("从本机移除对话？", "仅移除巡燕保存的对话文字。操作记录和 CMR 运行数据会保留，已发送给模型服务的内容不受影响。", "移除", { remove = null }) {
            ai.forget(item)
            remove = null
        }
    }
    resume?.let { item -> ThreadReview(vm, item, false) { resume = null; close() } }
    ai.runReview?.let { RunReviewSheet(ai, it) }
}

@Composable
private fun ThinkingControls(menu: ThinkingMenu, options: AssistantOptions, change: (AssistantOptions) -> Unit) {
    Section("推理强度")
    Row(Modifier.phoneHorizontal(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (listOf("") + menu.efforts.filterNot { it == "persistent" }).forEach { level ->
            FilterChip(options.effort == level, { change(options.thinking(level)) },
                { Text(effortName(level)) })
        }
    }
    if (menu.defaultEffort.isNotEmpty()) Note("模型当前默认 · ${effortName(menu.defaultEffort)}")
    if ("persistent" in menu.efforts) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Persistent")
                Note("持续推进本轮，不延长时限，也不增加权限。")
            }
            Switch(options.effort == "persistent", {
                change(options.thinking(if (it) "persistent" else options.ordinary))
            })
        }
    }
    if (menu.fast) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label("Fast")
                Note("请求优先服务，可能消耗更多额度，响应速度视服务而定。")
            }
            Switch(options.fast, { change(options.copy(fast = it)) })
        }
    }
    if (!menu.permits(options)) {
        Note("原推理选项已不可用，请重新选择。", Warning)
        TextButton({ change(AssistantOptions(options.model, options.plan)) }) { Text("使用模型默认与标准服务") }
    }
}

@Composable
private fun RangeChips(label: String, value: Int, choices: List<Int>, change: (Int) -> Unit) {
    Note(label)
    Row(Modifier.phoneHorizontal(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { n -> FilterChip(n == value, { change(n) }, { Text(n.toString()) }) }
    }
}

@Composable
private fun InspectionControls(picked: List<Binding>, hosts: List<Host>, value: InspectionRequest?, canDelegate: Boolean, calls: Int,
                               update: (InspectionRequest?) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Section("本轮连续巡检")
                Note("仅此一次提问，发送前核对。命令和文件仍需逐次审批。")
            }
            Switch(value != null, { update(if (it) InspectionRequest("S1") else null) })
        }
        if (value == null) return@Column
        Row(Modifier.phoneHorizontal(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            picked.forEachIndexed { index, binding ->
                val alias = "S${index + 1}"
                FilterChip(value.alias == alias, { update(value.copy(alias = alias)) },
                    { Text("$alias · ${binding.find(hosts)?.name.orEmpty()}") })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(value.current, { update(value.copy(current = it)) })
            Text("当前状态")
            Checkbox(value.history, { update(value.copy(history = it)) })
            Text("历史趋势")
        }
        if (value.history) {
            Row(Modifier.phoneHorizontal(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                defaults.forEach { metric ->
                    FilterChip(value.metric == metric.id, { update(value.copy(metric = metric.id)) }, { Text(metric.label) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1, 6, 24).forEach { hours ->
                    FilterChip(value.hours == hours, { update(value.copy(hours = hours)) }, { Text("$hours 小时") })
                }
            }
        }
        if (canDelegate || value.objective) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(value.objective, { update(value.copy(objective = it, automatic = if (it) value.automatic else true)) })
                Text("委托 Codex 在前台跨轮完成巡检")
            }
            if (value.objective) {
                Note("只读目标。已有原生对话时从选定回复另开分支。审批及结果回传重新确认。")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(!value.automatic, { update(value.copy(automatic = !it, share = false)) })
                    Text("每次读取与回传均询问")
                }
                if (!canDelegate) Note("请关闭持续巡检或选择单台主机的普通只读范围。", Warning)
            }
        }
        if (value.automatic) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(value.share, { update(value.copy(share = it)) })
                Text("允许限次回传统计摘要")
            }
            val steps = listOf(1, 2, 3, 4, 6, 8, 12, 24).filter { it <= calls }
            if (value.current) {
                RangeChips("当前状态 · 读取次数", value.currentReads, steps) {
                    update(value.copy(currentReads = it, currentShares = minOf(it, value.currentShares)))
                }
                if (value.share) RangeChips("当前状态 · 回传次数", value.currentShares,
                    listOf(0) + steps.filter { it <= value.currentReads }) { update(value.copy(currentShares = it)) }
            }
            if (value.history) {
                RangeChips("历史趋势 · 读取次数", value.historyReads, steps) {
                    update(value.copy(historyReads = it, historyShares = minOf(it, value.historyShares)))
                }
                if (value.share) RangeChips("历史趋势 · 回传次数", value.historyShares,
                    listOf(0) + steps.filter { it <= value.historyReads }) { update(value.copy(historyShares = it)) }
            }
            RangeChips("前台委托有效期（秒）", value.seconds, listOf(30, 60, 120, 300, 600)) { update(value.copy(seconds = it)) }
            Note("预批 ${value.reads} 次读取、${value.shares} 次回传。超出次数需单独确认，过期停止。")
            if (value.reads > calls || value.share && value.shares == 0) Note("请核对预批次数与预算。", Warning)
        }
        if (!value.current && !value.history) Note("请选择至少一项。", Warning)
    }
}

@Composable
internal fun CurrentTurnSheet(ai: Assistant, control: DiagnosticTurn, close: () -> Unit) {
    var choice by remember(control) { mutableStateOf(control.options) }
    val menu = ai.menus[control.options.model] ?: return
    AssistantSheet("调整本轮", close) {
        Column(Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState())) {
            Section(choice.model)
            Note("仅影响本轮后续步骤，下一轮恢复原偏好。")
            ThinkingControls(menu, choice) { choice = it }
            if (menu.defaultEffort.isEmpty()) Note("模型未声明默认档位，请明确选择。")
        }
        Button({ close(); ai.tune(control, choice) }, Modifier.fillMaxWidth(),
            enabled = menu.permits(choice) && (choice.effort.isNotEmpty() || menu.defaultEffort.isNotEmpty()) &&
                ai.turn === control && !ai.adding && !ai.tuning) { Text("应用到本轮") }
    }
}

@Composable
internal fun InspectionSheet(ai: Assistant, item: InspectionPreview) {
    val cancel = { ai.answerPreview(item, false) }
    AssistantSheet("确认本轮巡检", cancel) {
        Column(Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Section("${item.alias} · ${item.host.name}")
            Text(item.host.address, fontFamily = Mono)
            Note(item.host.pins.joinToString("\n"))
            Note("${ai.destination ?: ai.account} · ${item.model}")
            Text(item.prompt)
            if (item.objective) Note((if (item.fork) "从选定回复另开分支。" else "独立持续目标。") +
                "Codex 可自主推进多轮，限前台 10 分钟、${item.calls} 次工具调用、180000 tokens。仅开放单台主机的只读巡检。", Warning)
            if (item.allowWait) Note("已允许原生等待，计入运行时长。")
            item.rules.forEach { Note(it) }
            if (item.seconds > 0) Note("批准后仅前台 ${item.seconds} 秒有效。停止、锁屏或切出即失效。范围外逐次确认。已回传摘要可用于同范围续聊和分支。", Warning)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(cancel) { Text("取消发送") }
            Button({ ai.answerPreview(item, true) }) { Text("同意本轮") }
        }
    }
}

@Composable
internal fun DiagnosticPlanSheet(ai: Assistant, item: DiagnosticPlan, close: () -> Unit) {
    var instruction by remember(item) { mutableStateOf("") }
    AssistantSheet("核对完整计划", close) {
        Column(Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Section("${ai.destination ?: ai.account} · ${ai.selectedModel}")
            Note("将完整提案交给新的执行线程。原主机与${item.discussion.targets.access.title}范围需重新核对，旧授权不继承，文件工具保持关闭。")
            if (ai.inspection != null) Note("开始前还会核对本轮连续巡检。")
            CompleteText(item.text)
            OutlinedTextField(instruction, { instruction = it }, Modifier.fillMaxWidth(),
                label = { Text("补充执行要求（可选）") }, maxLines = 5)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(close) { Text("继续规划") }
            Button({ close(); ai.executePlan(item, instruction) },
                enabled = instruction.length <= 12_000 && ai.draft.isBlank() && !ai.needsReset && !ai.busy && !ai.streaming) { Text("确认执行") }
        }
    }
}


@Composable
internal fun ThreadReview(vm: LoomModel, item: Discussion, current: Boolean, close: () -> Unit) {
    val ai = vm.assistant
    var anchor by remember(item) { mutableIntStateOf(item.turns.lastIndex) }
    var selected by remember(item, ai.destination, ai.account, ai.selectedModel) { mutableStateOf(emptySet<Int>()) }
    val text = quoteText(item.turns.filterIndexed { index, _ -> index in selected })
    val available = item.targets.targets.all { it.find(vm.inventory.hosts)?.let(vm::available) == true }
    val canUse = available && ai.account != null && ai.selectedModel in ai.catalog && item in ai.book.history
    AssistantSheet("核对对话来源", close) {
        PhoneList(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Section("${ai.destination ?: ai.account ?: "未登录"} · ${ai.selectedModel}")
                Note("${item.title} · ${item.turns.size} 轮 · ${item.targets.access.title}")
                Note("原生续聊和分支可使用原会话中已披露的文字与工具结果。需同一账号、原主机版本与工具范围，原有审批和巡检委托全部失效。", Warning)
                if (!available) Note("主机版本或解锁状态已变化。", Warning)
                if (item.options.plan) Note("继续只读规划。之前的计划不能直接执行。")
                if (!current && (ai.draft.isNotBlank() || ai.supplement.isNotBlank())) Note("打开另一段对话将替换当前草稿。", Warning)
            }
            itemsIndexed(item.targets.targets) { index, target ->
                val host = target.find(vm.inventory.hosts)
                Note("S${index + 1} · ${host?.name ?: "原连接已变更"} · ${host?.address.orEmpty()}")
            }
            item {
                Button({ close(); ai.resumeNative(item, false) }, Modifier.fillMaxWidth(), enabled = canUse && !ai.busy) {
                    Text("按原范围继续")
                }
                Note("继续沿用最后一轮。以下操作从你选择的回复开始，原对话不会改变。")
                if (item.turns.isNotEmpty()) {
                    RangeChips("分支起点", anchor + 1, (1..item.turns.size).toList()) { anchor = it - 1 }
                    val selectedReply = item.turns[anchor]
                    Note("第 ${anchor + 1} 轮 · ${selectedReply.prompt.take(88)}")
                    Note(selectedReply.answer.take(160))
                    TextButton({ close(); ai.viewTurns(item, anchor) }, enabled = canUse && !ai.busy) { Text("查看本轮运行记录") }
                    OutlinedButton({ close(); ai.selectNative(item, anchor, Continuation.Branch) },
                        Modifier.fillMaxWidth(), enabled = canUse && !ai.busy) { Text("创建原生分支") }
                    if (!item.options.plan) {
                        OutlinedButton({ close(); ai.selectNative(item, anchor, Continuation.Compact) },
                            Modifier.fillMaxWidth(), enabled = canUse && !ai.busy) { Text("压缩新分支后追问") }
                        Note("由原模型压缩分支，可能消耗额度和丢失细节，不保证减少用量。")
                        if (item.targets.access == Access.Monitor && item.targets.targets.size == 1)
                            OutlinedButton({ close(); ai.selectNative(item, anchor, Continuation.Objective) },
                                Modifier.fillMaxWidth(), enabled = canUse && !ai.busy) { Text("从这里开始持续巡检") }
                    }
                }
                Note("只在下一次提问时发送。无法续接时不会改发历史文字。")
            }
            if (!current) {
                item {
                    Section("独立对话")
                    Note("默认只在本机查看，不开放任何主机工具。可按轮选择要重新发给上方接收方的文字。")
                    Note("已选 ${selected.size} 轮 · ${text.length} / 30000 字符", if (text.length > 30_000) Warning else Muted)
                }
                itemsIndexed(item.turns) { index, entry ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(index in selected, { on -> selected = if (on) selected + index else selected - index })
                        Text("第 ${index + 1} 轮 · ${entry.prompt.take(52)}")
                    }
                    if (index in selected) SelectionContainer { Text(quoteText(listOf(entry))) }
                }
            }
        }
        if (current) TextButton({ ai.startIndependent(); close() }) { Text("保留草稿，另开独立对话") }
        else Button({ ai.restore(item, selected); close() }, Modifier.fillMaxWidth(),
            enabled = !ai.busy && text.length <= 30_000 && (selected.isEmpty() || (ai.account != null && ai.selectedModel in ai.catalog))) {
            Text(if (selected.isEmpty()) "只查看本机文字" else "仅引用所选 ${selected.size} 轮")
        }
    }
}

@Composable
internal fun QuestionSheet(ai: Assistant, item: DiagnosticQuestion, close: () -> Unit) {
    val answers = remember(item) { mutableStateMapOf<String, String>() }
    val stop = { ai.stop() }
    AssistantSheet(if (item.blocking) "等待你的回答" else "Codex 提问", if (item.blocking) stop else close) {
        Column(Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!item.blocking) Note("本轮仍可继续。问题过期后不会转为新请求。")
            Note("将向 ${ai.destination ?: ai.account} 发送回答。回答不授予操作权限。请勿填写口令、私钥或令牌。", Warning)
            item.fields.forEach { field ->
                Section(field.header)
                Text(field.text)
                field.options.forEachIndexed { index, option ->
                    Row(Modifier.fillMaxWidth().clickable(!ai.deciding) { answers[field.id] = option },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(answers[field.id] == option, null)
                        Column(Modifier.padding(8.dp)) {
                            Text(option)
                            field.descriptions.getOrNull(index)?.takeIf { it.isNotBlank() }?.let { Note(it) }
                        }
                    }
                }
                if (field.other || field.options.isEmpty()) OutlinedTextField(
                    answers[field.id].orEmpty(), { if (it.length <= 4096) answers[field.id] = it },
                    Modifier.fillMaxWidth(), enabled = !ai.deciding, label = { Text("填写回答") }, maxLines = 5)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (item.blocking) TextButton(stop) { Text("停止本轮") }
            else TextButton(close) { Text("稍后处理") }
            Button({ ai.answerQuestion(item, answers.toMap()) },
                enabled = !ai.deciding && item.fields.all { !answers[it.id].isNullOrBlank() }) { Text("发送回答") }
        }
    }
}

@Composable
internal fun RunReviewSheet(ai: Assistant, item: RunReview) {
    val cancel = { ai.decideRuns(item, false) }
    AssistantSheet("核对运行数据", cancel) {
        Note("本次共 ${item.count} 项任务，${item.threads} 条独立原生线程。运行记录 ${item.size} 字节，不含线程文件与索引。")
        if (item.dependencies > 0) Note("其他分支或后续任务仍引用这些记录，涉及 ${item.dependencies} 项关联记录。", Warning)
        if (!item.ready) Note("存在依赖、未决回执或仍在使用的记录，当前无法移除。", Warning)
        Note("移除后无法从这些记录续聊。保留巡燕的对话文字、操作记录、主机和登录。已发送给服务商的内容不受影响。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(cancel) { Text("保留") }
            Button({ ai.decideRuns(item, true) }, enabled = item.ready && !ai.busy) { Text("永久移除运行记录") }
        }
    }
}

@Composable
internal fun ApprovalSheet(ai: Assistant, item: Consent) {
    val share = item.kind == ConsentKind.Share
    val execute = item.kind == ConsentKind.Execute
    val deny = { ai.respond(item, false) }
    val context = LocalContext.current
    var reply by remember { mutableStateOf(if (share) item.content else "") }
    var confirmed by remember { mutableStateOf(false) }
    AssistantSheet(
        when {
            share -> "审阅回传内容"
            else -> "待审批 · 仅限一次"
        },
        deny,
    ) {
        Column(
            Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Label(item.title, if (execute) Warning else Accent)
            Note(item.reason)
            item.target.let { h ->
                Section(h.name)
                SelectionContainer {
                    Text(h.address, fontFamily = Mono, color = Ink, fontSize = 14.sp)
                }
                if (!share) Note(h.pins.joinToString("\n"))
            }
            if (share) {
                Note("请检查全部内容，自动遮盖可能遗漏机密。回传后原生线程可保留内容供续聊和分支使用。编辑后仅放入本机草稿，原结果不会回传。", Warning)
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
            } else {
                Note(
                    if (execute) "命令将按当前 SSH 用户权限执行，可能修改远端。断开连接不保证命令终止。"
                    else "仅允许这次读取。是否回传结果将另行确认。",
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
            TextButton(deny, enabled = !ai.deciding) { Text(if (share) "不分享" else "拒绝") }
            Spacer(Modifier.weight(1f))
            val changed = share && reply != item.content
            val validEdit = !changed || remember(reply) { reviewedDraft(reply) != null }
            if (changed && ai.draft.isNotBlank()) Note("本轮已有草稿", Warning)
            else if (!validEdit && reply.isNotBlank()) Note("请缩短草稿", Warning)
            Button(
                { if (changed) ai.respond(item, false, reply) else ai.respond(item, true) },
                enabled = !ai.deciding && (!execute || confirmed) &&
                    (!share || reply.isNotBlank()) && validEdit && (!changed || ai.draft.isBlank() && ai.editedResult == null),
            ) {
                Text(when {
                    changed -> "仅放入草稿"
                    share -> "发送审阅内容"
                    execute -> "执行一次"
                    else -> "允许读取"
                })
            }
        }
    }
}
