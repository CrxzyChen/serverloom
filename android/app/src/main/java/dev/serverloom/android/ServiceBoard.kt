package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

@Composable
internal fun ServiceBoard(vm: LoomModel, tick: Long, dismiss: () -> Unit) {
    val follows = vm.services.follows
    // A setting or a worker result can arrive between screen clock ticks.
    val now = remember(tick, follows.book) { nowSeconds() }
    val hosts = vm.inventory.hosts
    var group by remember { mutableStateOf(vm.group) }
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<FollowGroup?>(null) }
    var monitoring by remember { mutableStateOf("") }
    val batch = follows.noticeBatch.takeIf { it.length == 36 }.orEmpty()
    var selected by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var incident by remember { mutableStateOf<Incident?>(null) }
    var removing by remember { mutableStateOf<FollowState?>(null) }
    var preview by remember { mutableStateOf<WatchPreview?>(null) }
    var diagnostic by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val belowFilters by remember { derivedStateOf { scroll.firstVisibleItemIndex > 0 } }
    val scope = rememberCoroutineScope()
    val rows = remember(follows.book, follows.live, hosts, now, group, search) {
        follows.book.overview(hosts, follows.live, now, group, search)
    }
    val visible = rows.filter { row ->
        val watch = row.entry.watch
        when (monitoring) {
            "active" -> watch?.enabled == true
            "open" -> (watch?.since ?: 0) > 0
            "notice" -> watch?.matchesBatch(batch) == true
            else -> if (monitoring.startsWith("h-")) watch?.inHealthFilter(monitoring.drop(2), now) == true
                else filter == null || row.group == filter
        }
    }
    val targets = visible.map { it.host }.distinctBy { it.binding() }
    fun reset() {
        follows.stop()
        filter = null
        monitoring = ""
        selected = ""
    }
    DisposableEffect(follows) {
        onDispose { follows.stop() }
    }
    LaunchedEffect(group, search, filter, monitoring) { scroll.scrollToItem(0) }
    LaunchedEffect(follows.noticeBatch, follows.ready) {
        val request = follows.noticeBatch
        if (request.isNotEmpty() && follows.ready) {
            reset()
            group = null
            search = ""
            if (request == "open") monitoring = "open"
            else if (request.startsWith("h-")) monitoring = request
            else if (request != "monitors") {
                monitoring = "notice"
                selected = follows.book.rows.firstOrNull { row ->
                    row.watch?.matchesBatch(batch) == true
                }?.uid.orEmpty()
            }
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(10.dp),
            contentAlignment = Alignment.Center) {
            Surface(color = Panel, contentColor = Ink, shape = RoundedCornerShape(20.dp),
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("关注服务", fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f))
                        if (belowFilters) IconButton({
                            scope.launch { scroll.scrollToItem(0) }
                        }) { Icon(Icons.Outlined.VerticalAlignTop, "返回关注筛选") }
                        if (follows.running) TextButton(follows::stop) { Text("停止刷新") }
                        else TextButton({ follows.refresh(targets) },
                            enabled = follows.ready && !follows.saving && targets.isNotEmpty()) {
                            Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                            Text("刷新 · ${targets.size} 台")
                        }
                        IconButton(dismiss) { Icon(Icons.Outlined.Close, "关闭关注服务") }
                    }
                    if (follows.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else HorizontalDivider(color = Hair)
                    LazyColumn(Modifier.fillMaxWidth(), state = scroll,
                        contentPadding = PaddingValues(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) {
                                    OutlinedButton({ picking = true }) {
                                        Text(group?.ifEmpty { "未分组" } ?: "全部分组",
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false))
                                        Icon(Icons.Outlined.ArrowDropDown, null)
                                    }
                                    DropdownMenu(picking, { picking = false }) {
                                        val names = hosts.map { it.group }.distinct().sorted()
                                        for (g in listOf(null) + names) {
                                            DropdownMenuItem({ Text(g?.ifEmpty { "未分组" } ?: "全部分组") }, {
                                                reset()
                                                group = g
                                                picking = false
                                            })
                                        }
                                    }
                                }
                                IconButton({ diagnostic = true }) {
                                    Icon(Icons.Outlined.Troubleshoot, "后台诊断")
                                }
                                IconButton({ preview = WatchPreview(visible.map { it.entry }, now) },
                                    enabled = follows.ready && visible.isNotEmpty() && !follows.saving && !follows.running) {
                                    Icon(Icons.Outlined.Checklist, "批量管理")
                                }
                                IconButton({ reset(); searching = !searching; search = "" }) {
                                    Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search,
                                        if (searching) "收起关注搜索" else "搜索关注服务")
                                }
                            }
                            if (searching) OutlinedTextField(search, { reset(); search = it.take(255) },
                                Modifier.fillMaxWidth(), label = { Text("主机、服务或容器 ID") }, singleLine = true)
                            Row(Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (tab in listOf(null, FollowGroup.Bad, FollowGroup.Review)) {
                                    val count = if (tab == null) rows.size else rows.count { it.group == tab }
                                    FilterChip(filter == tab && monitoring.isEmpty(), {
                                        if (filter != tab || monitoring.isNotEmpty()) { reset(); filter = tab }
                                    }, { Text((tab?.label ?: "全部") + " $count") })
                                }
                            }
                            if (rows.any { it.entry.watch != null } || batch.isNotEmpty()) {
                                Row(Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val active = rows.count { it.entry.watch?.enabled == true }
                                    val open = rows.count { (it.entry.watch?.since ?: 0L) > 0 }
                                    FilterChip(monitoring == "active", {
                                        reset(); monitoring = "active"
                                    }, { Text("监控中 $active") })
                                    FilterChip(monitoring == "open", {
                                        reset(); monitoring = "open"
                                    }, { Text("未恢复 $open", color = if (open > 0) Bad else Ink) })
                                    if (batch.isNotEmpty()) FilterChip(monitoring == "notice", {
                                        reset(); monitoring = "notice"
                                    }, { Text("本次通知") })
                                }
                                HealthFilters(ServiceBook(rows.map { it.entry }), now, monitoring.removePrefix("h-")) {
                                    val same = monitoring == "h-$it"
                                    reset()
                                    if (!same) monitoring = "h-$it"
                                }
                            }
                            Note(follows.progress.ifEmpty {
                                if (follows.book.activeWatches.isNotEmpty()) "手动刷新不会触发提醒。前台读数超过 90 秒需重新核对。"
                                else "展开服务可开启后台监控。前台读数超过 90 秒需重新核对。"
                            })
                            if (follows.error.isNotEmpty()) {
                                Note(follows.error, Warning)
                                if (!follows.ready) TextButton(follows::load) { Text("重试读取") }
                            }
                        }
                        if (visible.isEmpty()) item {
                            Column(Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Outlined.StarOutline, null, tint = Muted)
                                when {
                                    !follows.ready -> if (follows.error.isEmpty()) Note("读取关注记录…")
                                    follows.book.rows.isEmpty() -> {
                                        Text("还没有关注服务", fontWeight = FontWeight.Medium)
                                        Note("打开主机的服务状态，点星标即可关注。")
                                        OutlinedButton(dismiss) { Text("选择主机") }
                                    }
                                    else -> {
                                        Text(if (monitoring == "notice") "此通知的监控记录已不在本机" else "当前范围无匹配服务")
                                        TextButton({ reset(); search = ""; group = null }) { Text("查看全部关注") }
                                    }
                                }
                            }
                        }
                        items(visible, key = { it.entry.uid }) { row ->
                            val expanded = selected == row.entry.uid
                            FollowLine(vm, row, now, batch, expanded, {
                                selected = if (expanded) "" else row.entry.uid
                            }, { removing = row }, { incident = it })
                        }
                    }
                }
            }
        }
        preview?.let { WatchPreviewDialog(vm, it) { preview = null } }
        if (diagnostic) ServiceDiagnostics(vm, now) { diagnostic = false }
        removing?.let { row ->
            UnfollowDialog(row.entry, { removing = null }) {
                follows.change(row.host, remove = row.entry)
                removing = null
            }
        }
        incident?.let { e -> IncidentDialog(vm, e) { incident = null } }
    }
}

@Composable
private fun FollowLine(vm: LoomModel, row: FollowState, now: Long, batch: String, expanded: Boolean, toggle: () -> Unit,
    remove: () -> Unit, open: (Incident) -> Unit) {
    val entry = row.entry
    val follows = vm.services.follows
    val color = when (row.group) {
        FollowGroup.Bad -> Bad
        FollowGroup.Review -> Warning
        FollowGroup.Other -> if (entry.tone == ServiceTone.Good) Good else Muted
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider(color = Hair)
        Column(Modifier.fillMaxWidth().clickable(onClick = toggle).semantics {
            contentDescription = "变化记录 " + entry.name + " " + row.host.name
        }.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(row.label, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    null, tint = Muted, modifier = Modifier.size(18.dp))
            }
            val shortId = if (entry.kind == ServiceKind.Docker) " · " + entry.id.take(12) else ""
            Note(row.host.name + " · " + entry.kind.title + shortId)
            entry.watch?.let { watch ->
                val category = watch.category(now)
                val state = when {
                    !watch.enabled -> "监控已暂停"
                    category == "pending" && watch.pendingAt > 0 -> "监控中"
                    else -> "监控中 · " + healthNames[category]
                }
                val open = if (watch.since > 0) " · 未恢复" else ""
                val pending = if (watch.pendingAt == 0L) "" else if (watch.since > 0) " · 恢复待确认" else " · 异常待确认"
                val gap = if (watch.interrupted(now)) " · 检查中断" else ""
                val quiet = if (watch.enabled && watch.maintenance(now)) " · 静默中" else ""
                Note(state + open + pending + gap + quiet, if (watch.since > 0) Bad else if (watch.enabled) Accent else Muted)
            }
            Note((if (!row.live) "上次 · ${entry.status} · " else "") + entry.at.moment(true))
        }
        if (expanded) {
            Surface(shape = RoundedCornerShape(12.dp), color = Accent.copy(.05f), contentColor = Ink) {
                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ServiceWatchPanel(vm, row, now, batch)
                    Text("变化记录", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Note("记录本机观察时间。同一主机前后 10 分钟的告警仅供对照。")
                    if (entry.status == "同名容器已更换")
                        Note("已保留原容器的关注记录。请在服务状态里核对新 ID 后单独关注。", Warning)
                    for (change in entry.history) {
                        HorizontalDivider(color = Hair)
                        Note(change.at.moment(true))
                        Text(change.text, fontSize = 14.sp)
                        for (event in change.nearby(entry.target, vm.alerts.items)) {
                            TextButton({ open(event) }, enabled = !follows.running) {
                                Text("同期告警 · " + (rules[event.rule] ?: event.rule) + " · " + event.at.moment())
                                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        if (vm.available(row.host)) ServiceAccess(vm, row.host, enabled = !follows.running)
                        else TextButton({ vm.navigate(Page.Overview, row.host) }, enabled = !follows.running) {
                            Text("核对连接")
                        }
                        TextButton(remove, enabled = !follows.running && !follows.saving) { Text("取消关注") }
                    }
                }
            }
        }
    }
}
