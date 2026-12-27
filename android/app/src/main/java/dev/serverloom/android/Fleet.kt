package dev.serverloom.android

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
private fun Status?.tone(limits: List<Metric>, now: Long): Color =
    when {
        this == null || expired(now) -> Muted
        state == "fault" || over(limits).isNotEmpty() -> Bad
        state != "ok" || partial.isNotEmpty() || readings.size < 5 -> Warning
        else -> Good
    }

@Composable
private fun clock(): Long {
    var now by remember { mutableLongStateOf(nowSeconds()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            now = nowSeconds()
        }
    }
    return now
}

@Composable
internal fun FleetScreen(vm: LoomModel) {
    var showAdd by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(false) }
    var compare by remember { mutableStateOf<List<FleetEvidence>?>(null) }
    var searching by remember { mutableStateOf(vm.search.isNotBlank()) }
    val now = clock()
    val compactReadings = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.17f ||
        veil.ui.LocalVeil.current.widthDp < 360
    val hosts = vm.inventory.hosts
    val groups = hosts.map { it.group }.distinct().sorted()
    compare?.let { snapshots -> FleetReview(vm, snapshots) { compare = null } }
    val follows = vm.services.follows
    LaunchedEffect(follows.noticeBatch) {
        if (follows.noticeBatch.isNotEmpty()) following = true
    }
    if (following) ServiceBoard(vm, now) { following = false; follows.noticeBatch = "" }
    Row(
        Modifier.fillMaxWidth().padding(start = 17.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Image(
                painterResource(R.drawable.ic_loom),
                null,
                Modifier.size(36.dp),
                colorFilter = if (veil.ui.LocalVeil.current.dark) null else androidx.compose.ui.graphics.ColorFilter.tint(Accent),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                "NodeTern",
                Modifier.weight(1f, fill = false),
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-.6).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text("巡燕", color = Muted, fontSize = 14.sp, letterSpacing = 2.sp)
        }
        if (hosts.isNotEmpty())
            GlassAction({
                searching = !searching
                if (!searching) {
                    if (vm.groupRunning) vm.stopGroup()
                    vm.search = ""
                }
            }) {
                Icon(Icons.Outlined.Search, "搜索服务器")
            }
        Box {
            GlassAction({ showAdd = true }) { Icon(Icons.Outlined.Add, "添加连接", tint = Accent) }
            DropdownMenu(showAdd, { showAdd = false }) {
                DropdownMenuItem(
                    { Text("添加服务器") },
                    {
                        showAdd = false
                        vm.navigate(Page.Edit)
                    },
                )
                DropdownMenuItem(
                    { Text("扫一扫") },
                    {
                        showAdd = false
                        vm.scanMigration()
                    },
                    leadingIcon = { Icon(Icons.Outlined.QrCodeScanner, null) },
                )
                DropdownMenuItem(
                    { Text("导入桌面连接") },
                    {
                        showAdd = false
                        vm.navigate(Page.Import)
                    },
                )
            }
        }
    }
    if (hosts.isEmpty()) {
        Column(
            Modifier.fillMaxSize().phoneVertical(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .phoneGlass()
                    .padding(21.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(Modifier.height(58.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol(Icons.Outlined.Smartphone)
                    Box(
                        Modifier.padding(horizontal = 10.dp)
                            .height(1.dp)
                            .weight(1f)
                            .background(Accent.copy(.38f))
                    )
                    Icon(Icons.Outlined.Lock, null, tint = Accent, modifier = Modifier.size(20.dp))
                    Box(
                        Modifier.padding(horizontal = 10.dp)
                            .height(1.dp)
                            .weight(1f)
                            .background(Accent.copy(.38f))
                    )
                    Symbol(Icons.Outlined.Dns)
                }
                Text(
                    "连接第一台服务器",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 23.sp,
                    letterSpacing = (-.4).sp,
                )
                Note("通过 SSH 直连 Linux 主机，在手机上巡检、查看历史、使用终端、管理文件和诊断异常。", Ink)
                veil.ui.VeilButton("导入桌面连接包", { vm.navigate(Page.Import) }, Modifier.fillMaxWidth(), icon = "B064")
                veil.ui.VeilButton("手动添加服务器", { vm.navigate(Page.Edit) }, Modifier.fillMaxWidth(),
                    kind = veil.ui.VeilKind.Secondary, icon = "B037")
            }
            Section("开始前")
            Tip(Icons.Outlined.Key, "准备手机身份", "Windows SSH Agent 无法直接迁移。可导入私钥，也可在本机生成密钥并复制公钥。")
            Tip(Icons.Outlined.Fingerprint, "核对主机指纹", "首次连接前，请与管理员提供的 SHA256 指纹比对。")
            Tip(Icons.Outlined.QueryStats, "沿用现有采集器", "服务器端已安装采集器时，可直接读取采样。未安装时仍可使用 SSH 和文件。")
            if (Build.VERSION.SDK_INT >= 37) LocalNetworkAction()
        }
        return
    }
    if (searching)
        OutlinedTextField(
            vm.search, { if (vm.groupRunning) vm.stopGroup(); vm.search = it },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("名称、地址或分组") },
            singleLine = true,
        )
    val book = vm.alerts.local
    val rows = fleetRows(vm.inventory, vm.visibleHosts, book, vm.statuses, now, vm::available)
        .filter { !vm.favoritesOnly || it.favorite }
    val visible = rows.map { it.host }
    val failed = rows.filter {
        it.status?.state in setOf("failed", "timeout", "cancelled", "unknown")
    }.map { it.host }
    val actions = remember(book) { book.actions.groupBy { it.ref } }
    var filter by remember(vm.group, vm.search, vm.favoritesOnly) { mutableStateOf(FleetFilter.All) }
    val shown = rows.filter { filter == FleetFilter.All || it.bucket == filter }
    var expanded by remember(vm.group, vm.search, vm.favoritesOnly, filter, searching) {
        mutableStateOf<Binding?>(null)
    }
    var removing by remember { mutableStateOf<Host?>(null) }
    removing?.let { host -> RemoveHostDialog(vm, host) { removing = null } }
    BackHandler(enabled = expanded != null) { expanded = null }
    var chosen by remember { mutableStateOf<Incident?>(null) }
    fun open(e: Incident) {
        expanded = null
        chosen = e
        if (!e.read && e in vm.alerts.items) vm.alerts.markRead(e.key)
    }
    chosen?.let { e -> IncidentDialog(vm, e) { chosen = null } }
    Row(
        Modifier.phoneHorizontal(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(vm.group == null, {
            if (vm.groupRunning) vm.stopGroup()
            vm.group = null
        }, { Text("全部 ${hosts.size}") })
        FilterChip(
            vm.favoritesOnly,
            {
                if (vm.groupRunning) vm.stopGroup()
                vm.favoritesOnly = !vm.favoritesOnly
            },
            { Text("收藏") },
            leadingIcon = { Icon(Icons.Outlined.StarOutline, null, Modifier.size(17.dp)) },
        )
        AssistChip({ following = true }, { Text("关注服务") }, enabled = !vm.groupRunning,
            leadingIcon = { Icon(Icons.Outlined.Dns, null, Modifier.size(17.dp)) })
        if (follows.book.openWatches > 0) AssistChip({ follows.noticeBatch = "open" },
            { Text("服务未恢复 ${follows.book.openWatches}", color = Bad) }, enabled = !vm.groupRunning)
        groups.forEach { g ->
            FilterChip(g == vm.group, {
                if (vm.groupRunning) vm.stopGroup()
                vm.group = g
            }, { Text(g.ifEmpty { "未分组" }, maxLines = 1) })
        }
    }
    if (follows.ready && follows.book.rows.any { it.watch != null })
        HealthFilters(follows.book, remember(now, follows.book) { nowSeconds() }, "", !vm.groupRunning,
            home = true) { follows.noticeBatch = "h-$it" }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(vm.group, vm.search, vm.favoritesOnly, filter) { list.scrollToItem(0) }
    LaunchedEffect(list.isScrollInProgress, showAdd, following, vm.groupRunning, vm.writing) {
        if (list.isScrollInProgress || showAdd || following || vm.groupRunning || vm.writing)
            expanded = null
    }
    PhoneList(
        Modifier.fillMaxSize(), state = list,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 3.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth().phoneGlass().padding(horizontal = 13.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (vm.groupRunning) "正在巡检" else "运维总览",
                        Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    )
                    if (!vm.groupRunning && shown.any { it.status != null }) {
                        IconButton({
                            compare = shown.mapNotNull { it.evidence(vm.inventory) }
                        }) { Icon(Icons.Outlined.AutoAwesome, "对比巡检结果", tint = Accent) }
                    }
                    Button(
                        { if (vm.groupRunning) vm.stopGroup() else vm.inspect(visible) },
                        enabled = (visible.isNotEmpty() && vm.alerts.probing == null) || vm.groupRunning,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(if (vm.groupRunning) Icons.Outlined.Stop else Icons.Outlined.Refresh, null,
                            Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            when {
                                vm.groupRunning -> "取消"
                                vm.favoritesOnly -> "检查收藏"
                                vm.search.isNotEmpty() -> "检查结果"
                                vm.group != null -> "检查本组"
                                else -> "检查全部"
                            }
                        )
                    }
                }
                if (vm.groupRunning) Note("还剩 ${vm.checking.size} 台", Accent)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    FleetFilter.entries.forEach { mode ->
                        val selected = mode == filter
                        val count = if (mode == FleetFilter.All) visible.size else rows.count { it.bucket == mode }
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                                .background(if (selected) Accent.copy(alpha = .10f) else Color.Transparent)
                                .clickable { filter = mode },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(count.toString(), Modifier.padding(top = 6.dp), fontSize = 22.sp,
                                fontWeight = FontWeight.Medium, color = when (mode) {
                                    FleetFilter.All -> Accent
                                    FleetFilter.Alert -> Bad
                                    FleetFilter.Review -> Warning
                                    FleetFilter.Ok -> Good
                                })
                            Text(mode.label, Modifier.padding(bottom = 7.dp), fontSize = 12.sp,
                                color = if (selected) Ink else Muted)
                            HorizontalDivider(Modifier.width(24.dp), thickness = 2.dp,
                                color = if (selected) Accent else Color.Transparent)
                        }
                    }
                }
            }
        }
        if (failed.isNotEmpty() && !vm.groupRunning)
            item {
                TextButton({ vm.inspect(failed) }) { Text("仅重试 ${failed.size} 台失败或取消的连接") }
            }
        if (shown.isEmpty()) item {
            Note(if (vm.favoritesOnly && book.favorites.isEmpty()) "还没有收藏。点击主机旁的星标添加。"
                else "没有匹配的连接，请更换分组或搜索条件。")
            TextButton({
                vm.group = null
                vm.search = ""
                vm.favoritesOnly = false
                filter = FleetFilter.All
            }) { Text("显示全部主机") }
        }
        items(shown, key = { it.host.id }) { row ->
            val h = row.host
            val s = row.status
            val limits = row.limits(vm.inventory)
            val running = h.id in vm.checking
            val tone = when {
                running -> Accent
                row.bucket == FleetFilter.Alert -> Bad
                row.bucket == FleetFilter.Review -> Warning
                else -> Good
            }
            val revealed = expanded == h.binding()
            SwipeHostCard(
                host = h,
                expanded = revealed,
                enabled = !vm.writing,
                onExpand = { expanded = if (it) h.binding() else null },
                onOpen = { if (expanded != null) expanded = null else vm.openOverview(h) },
                onEdit = {
                    expanded = null
                    vm.navigate(Page.Edit, h)
                },
                onDelete = {
                    expanded = null
                    removing = h
                },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(h.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        if (!compactReadings) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(h.group.ifBlank { "未分组" } + " · ", Modifier.widthIn(max = 82.dp),
                                fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(h.address, fontSize = 12.sp, color = Muted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Label(
                        when {
                            running -> "查询中"
                            row.cases.isNotEmpty() -> "${row.cases.size} 项未恢复"
                            h.missing != null -> "待配置"
                            !vm.available(h) -> "待解锁"
                            row.bucket == FleetFilter.Review && s?.label(limits, now) == "正常" -> "待核对"
                            else -> s?.label(limits, now) ?: "待检查"
                        }, tone,
                    )
                    IconButton({ expanded = null; vm.alerts.favorite(h) }, enabled = !vm.alerts.syncing && !vm.writing) {
                        Icon(if (row.favorite) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                            (if (row.favorite) "取消收藏 " else "收藏 ") + h.name,
                            tint = if (row.favorite) Warning else Muted)
                    }
                }
                if (compactReadings) {
                    Text(h.group.ifBlank { "未分组" } + " · " + h.address, color = Muted,
                        fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (row.problem != null) Note(row.problem, Warning)
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (s != null && s.readings.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        limits.take(3).forEachIndexed { index, m ->
                            val v = s.readings[m.id]
                            val tint = if (s.expired(now)) Muted else if (v != null && v >= m.high) Bad else Ink
                            Column(Modifier.weight(1f)) {
                                if (compactReadings) {
                                    Note(m.label)
                                    Text(m.display(v), color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(m.label, Modifier.weight(1f), color = Muted, fontSize = 12.sp)
                                        Text(m.display(v), color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Spacer(Modifier.height(5.dp))
                                LinearProgressIndicator(
                                    progress = { ((v ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(4.dp),
                                    color = if (tint == Ink) metricTint(index) else tint,
                                    trackColor = Hair, drawStopIndicator = {},
                                )
                            }
                        }
                    }
                    val extra = s.over(limits).filter { it.rate }
                        .joinToString(" · ") { it.label + " " + it.display(s.readings[it.id]) }
                    if (extra.isNotEmpty() && !s.expired(now)) Note(extra, tone)
                    if (s.cached && s.state != "ok") Note(s.detail, Warning)
                    Note(when {
                        s.expired(now) -> "旧读数 · ${s.at.moment(true)}"
                        row.patrol != null -> "巡检 · ${s.at.moment()} · " + s.label(limits, now)
                        s.over(limits).isNotEmpty() -> "手动 · ${s.at.moment()} · " + s.label(limits, now)
                        else -> "检查于 ${s.at.moment()} · ${s.detail}"
                    })
                } else if (s != null) Note(s.detail.ifBlank { s.label(limits, now) + " · " + s.at.moment() })
                else Note(h.missing ?: "点按查看主机 · 左滑更多")
                for (issue in row.cases) {
                    val e = issue.event
                    val history = actions[issue.ref].orEmpty()
                    val last = history.lastOrNull { it.verdict.isNotEmpty() }
                    HorizontalDivider(color = Hair)
                    Column(Modifier.fillMaxWidth().clickable { open(e) }.heightIn(min = 48.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val value = e.metric()?.display(e.value).orEmpty()
                            Text(rules[e.rule].orEmpty() + " " + value + " " + e.source, Modifier.weight(1f),
                                color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Note(handlingStages.getValue(history.lastStage()), Accent)
                            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = Accent)
                        }
                        Note(issue.plan.name + " · " + e.since.moment(true) + " 触发" +
                            if (issue.progress.count > 0) " · 恢复确认 1/2" else "")
                        if (last != null) Note("复查 · " + last.description(e.metric()) + " · " + last.at.moment())
                    }
                }
            }
        }
        item { Note("手动检查不累计告警或恢复次数。主机读数使用对应巡检计划或手机手动检查的阈值。") }
        val recent = recentActivity(rows, book, vm.alerts.items.filter { it.plan.isEmpty() })
        if (recent.isNotEmpty()) {
            item { Section("最近动态") }
            items(recent) { item ->
                Row(Modifier.fillMaxWidth().clickable { open(item.event) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Note(item.title, when (item.title) { "触发告警" -> Bad; "已恢复" -> Good; else -> Accent })
                    Column(Modifier.weight(1f)) {
                        Note(item.event.match(hosts)?.name.orEmpty() + " · " + rules[item.event.rule], Ink)
                        Note(item.at.moment(true))
                    }
                    Icon(Icons.Outlined.ChevronRight, null, tint = Muted)
                }
            }
        }
    }
}

@Composable
internal fun Tip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.Top) {
        Symbol(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Section(title)
            Note(body)
        }
    }
}

@Composable
internal fun OverviewScreen(vm: LoomModel, h: Host) {
    var checkingConnection by remember(h) { mutableStateOf(false) }
    if (checkingConnection) ConnectionChecks(vm, h) { checkingConnection = false }
    val s = vm.statuses[h.id]
    val limits = vm.inventory.metrics
    val now = clock()
    val target = vm.chartTarget
    val metric = limits.first { it.id == (target?.metric ?: "cpu") }
    val duration = target?.duration ?: 3600L
    val device = target?.device.orEmpty()
    val interfaces = (s?.interfaces.orEmpty() + vm.historicalInterfaces).distinct()
    val options =
        when {
            metric.id == "disk" -> s?.mounts.orEmpty()
            metric.rate -> interfaces
            else -> emptyList()
        }
    fun chart(m: Metric, selected: String? = null, span: Long = duration) {
        vm.requireAuth(h) {
            val d =
                selected
                    ?: s?.devices?.get(m.id)
                    ?: when {
                        m.id == "disk" -> s?.mounts?.firstOrNull() ?: "/"
                        m.rate -> interfaces.firstOrNull().orEmpty()
                        else -> ""
                    }
            vm.history(h, m.id, d, span)
        }
    }
    Top(h.name, h.address, vm::back) {
        GlassAction({ vm.requireAuth(h) { checkingConnection = true } }) {
            Icon(Icons.AutoMirrored.Outlined.FactCheck, "连接分项诊断")
        }
        GlassAction({ vm.navigate(Page.Edit, h) }) { Icon(Icons.Outlined.Edit, "编辑连接") }
        GlassAction({ vm.requireAuth(h) { vm.inspect(listOf(h)) } }, enabled = !vm.groupRunning) {
            Icon(Icons.Outlined.Refresh, "重新检查")
        }
    }
    if (h.id in vm.checking) LinearProgressIndicator(Modifier.fillMaxWidth())
    Column(
        Modifier.fillMaxSize()
            .phoneVertical(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PanelBox {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Label(
                    s?.label(limits, now) ?: if (vm.available(h)) "待检查" else "待配置",
                    s.tone(limits, now),
                )
                Note(h.group.ifEmpty { "未分组" }, modifier = Modifier.weight(1f))
            }
            if (!vm.available(h)) {
                Note(h.missing ?: "私钥受口令保护，仅在本次解锁期间可用。", Warning)
                if (h.keyBox.isEmpty() && h.user.isNotBlank()) {
                    Note("电脑默认不导出私钥。若使用私钥文件，请勾选「包含私钥」，再扫码或选择 .servers 文件补充。")
                    OutlinedButton({ vm.navigate(Page.Import, h) }) { Text("从连接包补充私钥") }
                }
                Button({ vm.requireAuth(h) { vm.inspect(listOf(h)) } }) {
                    Text(if (h.missing != null) "补齐连接信息" else "解锁并检查")
                }
            } else {
                if (s != null) {
                    val breaches = s.over(limits)
                    when {
                        s.expired(now) -> {
                            if (s.cached && s.state != "ok") Note(s.detail, Warning)
                            Note("当前为旧读数 · ${s.at.moment(true)}", Warning)
                        }
                        s.state == "ok" && breaches.isNotEmpty() ->
                            breaches.forEach { m ->
                                val source = s.devices[m.id].orEmpty()
                                Note(
                                    "${m.label} $source  ${m.display(s.readings[m.id])}   ·   本机阈值 ${m.display(m.high)}",
                                    Bad,
                                )
                            }
                        else -> Note(s.detail, s.tone(limits, now))
                    }
                }
                val compactActions = veil.ui.LocalVeil.current.widthDp < 360 ||
                    androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.17f
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    veil.ui.VeilButton("SSH 终端", { vm.shell.open(h) }, Modifier.weight(1f).fillMaxHeight(),
                        kind = veil.ui.VeilKind.Secondary, icon = if (compactActions) null else "B157")
                    veil.ui.VeilButton("文件", { vm.files.open(h) }, Modifier.weight(1f).fillMaxHeight(),
                        kind = veil.ui.VeilKind.Secondary, icon = if (compactActions) null else "B055")
                }
                ServiceAccess(vm, h, modifier = Modifier.fillMaxWidth())
                veil.ui.VeilButton("用 Codex 只读巡检", { vm.assistant.start(host = h) },
                    Modifier.fillMaxWidth(), icon = "B126")
            }
        }
        if (s != null && vm.available(h)) {
            if (s.readings.isNotEmpty() || s.version.isNotEmpty())
                PanelBox {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Section("资源读数")
                        Spacer(Modifier.weight(1f))
                        Note(s.sample.moment(true))
                    }
                    limits.forEachIndexed { index, m ->
                        val v = s.readings[m.id]
                        val color =
                            if (s.expired(now) || v == null) Muted
                            else if (v >= m.high) Bad else Accent
                        val enabled = m.rate || s.history
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable(enabled) { chart(m) }
                                .padding(vertical = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(m.label, fontWeight = FontWeight.Medium)
                                Text(
                                    s.devices[m.id].orEmpty(),
                                    Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = Muted,
                                    fontSize = 12.sp,
                                )
                                if (m.id in s.partial) Note("不全", Warning)
                                Text(
                                    m.display(v),
                                    color = if (color == Accent) Ink else color,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (enabled)
                                    Icon(
                                        Icons.AutoMirrored.Outlined.ShowChart,
                                        "查看${m.label}历史",
                                        Modifier.size(18.dp),
                                        tint = Muted,
                                    )
                            }
                            if (v != null)
                                LinearProgressIndicator(
                                    progress = {
                                        (v / (if (m.rate) m.high else 100.0))
                                            .toFloat()
                                            .coerceIn(0f, 1f)
                                    },
                                    modifier = Modifier.fillMaxWidth().height(4.dp),
                                    color = if (color == Accent) metricTint(index) else color,
                                    trackColor = Hair,
                                    drawStopIndicator = {},
                                )
                        }
                    }
                    Note("采集器 ${s.version} · 每 ${s.interval} 秒采样\n网速进度按本机阈值显示，缺失读数留空。")
                    if (!s.history) Note("此版采集器不支持使用率历史。", Warning)
                }
            if (s.version.isNotBlank() || target != null)
                PanelBox {
                    Section("历史趋势")
                    Row(
                        Modifier.phoneHorizontal(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        limits
                            .filter { it.rate || s.history || it.id == target?.metric }
                            .forEach { m ->
                                FilterChip(
                                    target != null && metric == m,
                                    { chart(m) },
                                    { Text(m.label) },
                                )
                            }
                    }
                    if (target == null) Note("点选指标读取历史。查询按需进行，最多 300 个采样点。")
                    else {
                        if (options.isNotEmpty())
                            Row(
                                Modifier.phoneHorizontal(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                (options + device)
                                    .filter { it.isNotEmpty() }
                                    .distinct()
                                    .forEach { d ->
                                        FilterChip(device == d, { chart(metric, d) }, { Text(d) })
                                    }
                            }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.phoneHorizontal(rememberScrollState()),
                        ) {
                            listOf(3600L to "1 小时", 86400L to "24 小时", 604800L to "7 天").forEach {
                                (seconds, label) ->
                                FilterChip(
                                    duration == seconds,
                                    { chart(metric, device, seconds) },
                                    { Text(label) },
                                )
                            }
                            IconButton({ chart(metric, device) }) {
                                Icon(Icons.Outlined.Refresh, "刷新历史")
                            }
                        }
                        if (vm.chartBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (vm.chartMessage.isNotBlank()) Note(vm.chartMessage, Warning)
                        vm.chart?.let { HistoryPlot(it, metric, s.interval) }
                    }
                }
            if (s.state != "ok")
                OutlinedButton({ vm.inspect(listOf(h)) }, enabled = !vm.groupRunning) {
                    Text("重新检查")
                }
            DiagnosticPreview(vm, s)
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun HistoryPlot(curve: Curve, metric: Metric, interval: Long) {
    val valid = curve.points.filter { it.value != null }
    if (valid.isEmpty()) return
    val peak = valid.maxOf { it.peak ?: it.value!! }
    val ceiling = if (metric.rate) maxOf(.1, peak * 1.08) else 100.0
    Note("最新 ${metric.display(valid.last().value)}    峰值 ${metric.display(peak)}", Ink)
    val line = Hair
    val stroke = Accent
    val danger = Bad
    Canvas(Modifier.fillMaxWidth().height(135.dp)) {
        val w = size.width
        val h = size.height
        for (n in 0..4) drawLine(line, Offset(0f, h * n / 4), Offset(w, h * n / 4), 1.dp.toPx())
        var previous: Pair<Point, Offset>? = null
        val gap = maxOf(interval, curve.step) * 1.5
        curve.points.forEach { p ->
            val value = p.value
            if (value == null) {
                previous = null
                return@forEach
            }
            val pos =
                Offset(
                    ((p.time - curve.from).toFloat() / (curve.to - curve.from)).coerceIn(0f, 1f) *
                        w,
                    (1f - (value / ceiling).toFloat().coerceIn(0f, 1f)) * h,
                )
            previous?.let { (old, a) ->
                if (!old.interrupted && !p.interrupted && p.time - old.time <= gap)
                    drawLine(stroke, a, pos, 2.dp.toPx(), StrokeCap.Round)
            }
            drawCircle(if (value >= metric.high) danger else stroke, 1.2.dp.toPx(), pos)
            previous = p to pos
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Note(curve.from.moment(true))
        Note(curve.to.moment(true))
    }
    Note("每点 ${curve.step} 秒 · ${valid.size} 个有效读数 · 断档不连线")
}

@Composable
private fun metricTint(index: Int): Color {
    val dark = veil.ui.LocalVeil.current.dark
    return when (index) {
        1, 4 -> if (dark) Color(0xFF8EBBFF) else Color(0xFF3469C3)
        2 -> if (dark) Color(0xFFC4A7FF) else Color(0xFF7856C5)
        else -> veil.ui.LocalVeil.current.colors.accent
    }
}
