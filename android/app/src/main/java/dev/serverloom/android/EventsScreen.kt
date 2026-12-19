package dev.serverloom.android

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay

@Composable
private fun DeliveryInfo(a: Alerts) {
    var time by remember { mutableLongStateOf(nowSeconds()) }
    LaunchedEffect(a.sent) {
        while (true) {
            delay(30000)
            time = nowSeconds()
        }
    }
    val text =
        when {
            a.sent == 0L -> "等待首次同步"
            time - a.sent > 2700 || a.sent > time + 120 -> "来源心跳已过期"
            a.sender == "paused" -> "调度已暂停"
            a.sender == "idle" -> "暂无已启用计划"
            a.sender == "stale" -> "计划未按时更新"
            a.sender == "changed" -> "连接已变化，请重新配对"
            a.sender == "partial" -> "部分目标未启用通知"
            a.sender == "offline" -> "桌面已退出"
            a.sender == "online" -> "桌面巡检在线"
            else -> "等待状态"
        }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Label(text, if (text == "桌面巡检在线") Good else Warning)
        Note(if (a.sent != 0L) a.sent.moment(true) else if (a.pairedPush) "UnifiedPush" else "定期补读")
    }
    if (a.pairedPush && a.registration.contains("重新配对")) Note(a.registration, Warning)
    if (a.sent > 0 && a.openCount > 0) Note("最近同步时有 ${a.openCount} 项未恢复，请在桌面核对。", Warning)
    if (a.gap > 0) Note("${a.gap.moment(true)} 来源记录出现断档，部分历史可能缺失。", Warning)
}

@Composable
internal fun EventsScreen(vm: LoomModel) {
    val a = vm.alerts
    var chosen by remember(a.notificationBatch) { mutableStateOf<Incident?>(null) }
    val visible = if (a.notificationBatch.isEmpty()) a.items
        else a.items.filter { it.batch == a.notificationBatch }
    val now = patrolClock()
    LaunchedEffect(visible, a.openSingle) {
        if (a.openSingle && visible.size == 1) {
            chosen = visible.single()
            a.consumedNotice()
            if (!visible.single().read) a.markRead(visible.single().key)
        }
    }
    val local = a.local
    val stages = remember(local) { local.actions.groupBy { it.ref }.mapValues { it.value.lastStage() } }
    val active = remember(local) { local.activeCases().mapTo(mutableSetOf()) { it.ref } }
    Top("告警记录", "${a.unread} 条未读 · 手机与桌面") {
        IconButton({ vm.navigate(Page.Patrol) }) {
            Icon(Icons.Outlined.Schedule, "手机定时巡检", tint = Accent)
        }
        if (a.canPoll)
            IconButton(a::sync, enabled = !a.syncing) { Icon(Icons.Outlined.Refresh, "补读通知") }
        IconButton({ vm.navigate(Page.Pair) }) { Icon(Icons.Outlined.PhonelinkSetup, "通知配对") }
    }
    if (a.syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
    val follows = vm.services.follows
    if (follows.book.rows.any { it.watch != null }) {
        TextButton({
            vm.navigate(Page.Fleet)
            follows.noticeBatch = if (follows.book.openWatches > 0) "open" else "monitors"
        }, modifier = Modifier.fillMaxWidth()) {
            Text("服务监控 · ${follows.book.activeWatches.size} 项启用 · ${follows.book.openWatches} 项未恢复",
                color = if (follows.book.openWatches > 0) Bad else Accent)
            Icon(Icons.Outlined.ChevronRight, null)
        }
    }
    if (!a.hasPair && local.plans.isEmpty() && local.events.isEmpty()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            EmptyState(
                Icons.Outlined.Schedule,
                "在手机上定时巡检",
                "手机可独立通过 SSH 查询采集器。选择主机和阈值，出现持续异常或恢复时在本机提醒。",
            ) {
                Button({ vm.navigate(Page.Patrol) }) { Text("设置手机巡检") }
            }
            HorizontalDivider(color = Hair)
            EmptyState(
                Icons.Outlined.NotificationsNone,
                "接收桌面巡检通知",
                "配对后，手机可查看异常与恢复时间、触发值和阈值。必须保持电脑上的 NodeTern 和转发器在线。",
            ) {
                OutlinedButton({ vm.navigate(Page.Pair) }) { Text("配对桌面通知") }
                TextButton({ vm.navigate(Page.Fleet) }) { Text("直接检查服务器") }
            }
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Tip(Icons.Outlined.OfflineBolt, "手动检查独立运行", "手机刷新只获取当前读数，不会累计告警或恢复次数。")
                Tip(Icons.Outlined.Lock, "通知内容加密", "锁屏只显示摘要。手机不会向通知服务提交 SSH 私钥。")
            }
        }
        return
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        if (local.plans.isNotEmpty())
            Row(
                Modifier.fillMaxWidth()
                    .clickable { vm.navigate(Page.Patrol) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val enabled = local.plans.count { it.enabled }
                val warnings = local.plans.count { it.warning(maxOf(now, nowSeconds())) != null }
                val waiting = local.plans.count { it.enabled && it.timing.automatic == 0L }
                val label = when {
                    warnings > 0 -> "$warnings 项待核对"
                    waiting > 0 -> "$waiting 项待首检"
                    else -> "$enabled 项已启用"
                }
                Label("手机巡检 · $label", if (enabled == 0 || warnings > 0 || waiting > 0) Warning else Good)
                Spacer(Modifier.weight(1f))
                Note("未恢复 ${local.plans.filter{it.enabled}.sumOf{it.open}} 项")
                Icon(Icons.Outlined.ChevronRight, null, tint = Muted)
            }
        if (a.hasPair) DeliveryInfo(a)
        if (a.notificationBatch.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Note("本次通知 · ${visible.size} / ${a.notificationCount} 条", modifier = Modifier.weight(1f))
                TextButton({ a.focusNotice() }) { Text("查看全部记录") }
            }
            if (visible.size < a.notificationCount) Note("部分记录尚未载入或已过期。", Warning)
        } else if (a.unread > 0) TextButton({ a.markRead() }) { Text("全部标为已读") }
        if (a.items.isEmpty())
            Note("尚未收到告警。请同时留意来源心跳和通知权限。", modifier = Modifier.padding(vertical = 24.dp))
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(visible, key = { it.key }) { event ->
            val h = event.match(vm.inventory.hosts)
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Panel)
                    .clickable {
                        chosen = event
                        if (!event.read) a.markRead(event.key)
                    }
                    .padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Label(if (event.recovery) "恢复" else "告警", if (event.recovery) Good else Bad)
                    Text(
                        rules[event.rule].orEmpty(),
                        Modifier.weight(1f),
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!event.read) Note("未读", Accent)
                }
                Note((h?.name ?: "原连接已变化") + "  ·  " + event.at.moment(true))
                Note(if (event.plan.isNotEmpty()) "手机 · ${event.planName}" else "桌面转发")
                if (!event.recovery && event.caseRef() in active)
                    Note(handlingStages.getValue(stages[event.caseRef()] ?: "open"), Accent)
                deliveryDescriptions[event.delivery]?.let {
                    Note(it, if (event.delivery in listOf("blocked", "failed", "pending")) Warning else Muted)
                }
                val metric = event.metric()
                if (metric != null) Text(metric.display(event.value) + "  " + event.source)
            }
        }
    }
    chosen?.let { e -> IncidentDialog(vm, e) { chosen = null } }
}

@Composable
internal fun IncidentDialog(vm: LoomModel, e: Incident, dismiss: () -> Unit) {
    val a = vm.alerts
    val local = a.local
    val h = e.match(vm.inventory.hosts)
    var draft by remember(e.key) { mutableStateOf("") }
    var pending by remember(e.key) { mutableStateOf<(() -> Unit)?>(null) }
    fun leave(action: () -> Unit = {}) {
        if (draft.isNotBlank()) pending = action
        else { dismiss(); action() }
    }
    if (pending != null) AlertDialog(
        onDismissRequest = { pending = null },
        title = { Text("放弃未保存的备注？") },
        text = { Text("当前备注还没有保存到本机。") },
        confirmButton = { TextButton({ val action = pending; pending = null; dismiss(); action?.invoke() }) { Text("放弃备注") } },
        dismissButton = { TextButton({ pending = null }) { Text("继续编辑") } },
    )
    val m = e.metric()
    var expand by remember(e.key) { mutableStateOf(false) }
    var related by remember(e.key) { mutableStateOf(false) }
    var snippet by remember(e.key) { mutableStateOf("") }
    val nearby = remember(e.key, a.items) { relatedIncidents(e, a.items) }
    AlertDialog(
        onDismissRequest = { leave() },
        title = { Text(rules[e.rule] + if (e.recovery) " · 已恢复" else " · 触发记录") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text(h?.name ?: "目标已更改，禁止跳转")
                Note("触发时间  " + e.since.moment(true))
                if (e.recovery) Note("恢复时间  " + e.at.moment(true), Good)
                deliveryDescriptions[e.delivery]?.let {
                    val source = when (e.origin) {
                        "scheduled" -> "手机后台"
                        "manual" -> "手机手动"
                        else -> "桌面转发"
                    }
                    Note("$source · $it" + if (e.deliveryAt > 0) "  ${e.deliveryAt.moment(true)}" else "")
                    if (e.delivery == "posted") Note("是否显示提醒取决于系统设置和免打扰。")
                }
                if (m != null) {
                    Text(m.display(e.value) + "  " + e.source)
                    Note("告警 ≥ ${m.display(e.high)}    恢复 ≤ ${m.display(e.clear)}")
                }
                if (e.plan.isNotEmpty()) {
                    Note("手机巡检 · " + e.planName)
                    IncidentPanel(vm, e, draft) { draft = it }
                } else {
                    Note("桌面转发 · 已读只影响本机。处理状态和恢复请在来源电脑核对。")
                    if (h != null && vm.available(h)) ServiceAccess(vm, h, incidentAt = e.since)
                }
                TextButton({ expand = !expand }) {
                    Text(if (expand) "收起补充信息" else if (related || snippet.isNotBlank())
                        "补充复盘信息 · 已选择" else "补充复盘信息 · 可选")
                }
                if (expand) {
                    if (nearby.isEmpty()) Note("前后 30 分钟没有同一来源的关联事件。")
                    else Row(Modifier.fillMaxWidth().clickable { related = !related },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(related, null)
                        Spacer(Modifier.width(8.dp))
                        Note("加入前后 30 分钟的 ${nearby.size} 条关联事件")
                    }
                    OutlinedTextField(snippet, { snippet = it.take(4096) }, Modifier.fillMaxWidth(),
                        label = { Text("粘贴相关日志") }, maxLines = 4)
                    Note("仅在本机统计关键词，原文不进入草稿。最多 4096 个字符。")
                    if (snippet.isNotBlank()) {
                        Note(remember(snippet) { localLogCounts(snippet) }, Accent)
                        TextButton({ snippet = "" }) { Text("清空日志") }
                    }
                }
                TextButton({
                    leave { vm.assistant.start(summary = incidentDraft(e, if (related) nearby else null, snippet)) }
                }) {
                    Text("预览 Codex 复盘草稿")
                }
                if (e.plan.isNotBlank() && h != null) {
                    val muted = local.mutes.firstOrNull { it.matches(e, nowSeconds()) }
                    if (muted != null) {
                        Note("本机已静音至 ${muted.until.moment(true)}")
                        TextButton({
                            leave { a.mute(muted.target, muted.rule, 0) }
                        }) {
                            Text("取消静音")
                        }
                    } else {
                        TextButton({
                            leave { a.mute(h.binding(), e.rule, 1) }
                        }) {
                            Text("此主机本规则静音 1 小时")
                        }
                        TextButton({
                            leave { a.mute(h.binding(), "", 6) }
                        }) {
                            Text("此主机静音 6 小时")
                        }
                    }
                }
                if (h != null && vm.available(h)) TextButton({ leave { vm.shell.open(h) } }) {
                    Text("打开终端")
                }
                if (h != null && m != null && vm.available(h))
                    TextButton({
                        leave {
                            vm.navigate(Page.Overview, h)
                            vm.inspect(listOf(h))
                            vm.history(h, m.id, e.source, 3600L, minOf(nowSeconds(), e.at + 900))
                        }
                    }) {
                        Text("查看事发时段")
                    }
            }
        },
        confirmButton = {
            if (h != null)
                TextButton({
                    leave { vm.openOverview(h) }
                }) {
                    Text("查看主机")
                }
        },
        dismissButton = { TextButton({ leave() }) { Text("关闭") } },
    )
}

@Composable
internal fun PairScreen(vm: LoomModel) {
    val a = vm.alerts
    val hosts = vm.inventory.hosts.filter { it.user.isNotBlank() && it.pins.isNotEmpty() }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var base by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var revoke by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
        }
    val file =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) {
            a.exported(it)
        }
    LifecycleResumeEffect(Unit) {
        allowed = vm.app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        a.refresh()
        onPauseOrDispose {}
    }
    Top("配对桌面通知", "仅转发所选目标的告警和恢复", vm::back)
    if (a.syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            PanelBox {
                Section("系统通知")
                Note(if (allowed) "已允许系统通知" else "通知未授权时仍可在应用内查看记录。")
                OutlinedButton({
                    if (!allowed && Build.VERSION.SDK_INT >= 33)
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else
                        vm.app.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, vm.app.packageName)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                }) {
                    Text(if (allowed) "通知设置" else "允许通知")
                }
            }
        }
        if (a.hasPair) {
            item {
                PanelBox {
                    DeliveryInfo(a)
                    Section("设备核对码")
                    Text(a.fingerprint, fontFamily = Mono, color = Accent)
                    Note("请在电脑运行 NodeTern-Relay.exe，选择配对文件并核对以上代码。配对文件在生成后 15 分钟内有效。")
                    if (a.canPoll) TextButton(a::sync, enabled = !a.syncing) { Text("立即补读") }
                    TextButton({ revoke = true }, enabled = !a.syncing) {
                        Text("解除配对并清除本机通知记录", color = Bad)
                    }
                }
            }
        } else {
            item {
                PanelBox {
                    Section("1 · 选择接收通道")
                    Note("实时推送需要已配置的 UnifiedPush 分发器。也可填写你自己的 HTTPS ntfy 收件箱，供应用手动或后台补读。")
                    if (a.distributors.isEmpty()) Note("本机未检测到 UnifiedPush 分发器。", Warning)
                    a.distributors.forEach { pkg ->
                        OutlinedButton({ a.register(pkg) }, enabled = !a.syncing) {
                            Text("注册 · $pkg")
                        }
                    }
                    if (a.registration.isNotBlank())
                        Note(a.registration, if (a.endpoint.isBlank()) Warning else Good)
                    OutlinedTextField(
                        base,
                        { base = it },
                        Modifier.fillMaxWidth(),
                        label = { Text("ntfy 服务根地址（HTTPS）") },
                        singleLine = true,
                    )
                    if (base.isNotBlank()) SecretInput(token, { token = it }, "ntfy 令牌（可选）")
                    Note("收件箱使用随机主题和端到端加密。需要对应服务的读写权限。仅补读时最短周期 15 分钟，省电策略可能延迟。")
                }
            }
            item { Section("2 · 授权目标 · ${selected.size} 台") }
            if (hosts.isEmpty()) item { Note("请先导入或添加服务器并核验主机指纹。", Warning) }
            items(hosts, key = { it.id }) { h ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        selected = if (h.id in selected) selected - h.id else selected + h.id
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        h.id in selected,
                        { selected = if (it) selected + h.id else selected - h.id },
                    )
                    Column {
                        Text(h.name)
                        Note(h.address)
                    }
                }
            }
            item {
                PanelBox {
                    Section("3 · 生成加密文件")
                    Note("配对文件包含消息通道凭据。请设置独立的 12 位以上口令，单独传给电脑端，仅交给自己的设备。")
                    SecretInput(pass, { pass = it }, "配对口令")
                    Button(
                        {
                            a.prepare(
                                hosts.filter { it.id in selected },
                                base.trim(),
                                if (base.isNotBlank()) token else "",
                                pass,
                                a.endpoint.isNotBlank(),
                            ) {
                                pass = ""
                                token = ""
                                file.launch("NodeTern.slpair")
                            }
                        },
                        Modifier.fillMaxWidth(),
                        enabled =
                            !a.syncing &&
                                selected.size in 1..100 &&
                                pass.length >= 12 &&
                                (base.isNotBlank() || a.endpoint.isNotEmpty()),
                    ) {
                        Text("保存配对文件")
                    }
                }
            }
        }
    }
    if (revoke)
        Confirm(
            "解除通知配对？",
            "将移除手机本地配对、密钥和事件。请在电脑端同时运行转发器的 -forget 命令停止外发。",
            "解除",
            { revoke = false },
        ) {
            revoke = false
            a.revoke()
        }
}
