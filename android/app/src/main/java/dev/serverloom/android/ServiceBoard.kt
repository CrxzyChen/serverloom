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
internal fun ServiceBoard(vm: LoomModel, now: Long, dismiss: () -> Unit) {
    val follows = vm.services.follows
    val hosts = vm.inventory.hosts
    var group by remember { mutableStateOf(vm.group) }
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<FollowGroup?>(null) }
    var selected by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var incident by remember { mutableStateOf<Incident?>(null) }
    var removing by remember { mutableStateOf<FollowState?>(null) }
    val scroll = rememberLazyListState()
    val belowFilters by remember { derivedStateOf { scroll.firstVisibleItemIndex > 0 } }
    val scope = rememberCoroutineScope()
    val rows = remember(follows.book, follows.live, hosts, now, group, search) {
        follows.book.overview(hosts, follows.live, now, group, search)
    }
    val visible = rows.filter { filter == null || it.group == filter }
    val targets = visible.map { it.host }.distinctBy { it.binding() }
    fun reset() {
        follows.stop()
        filter = null
        selected = ""
    }
    DisposableEffect(follows) {
        onDispose { follows.stop() }
    }
    LaunchedEffect(group, search, filter) { scroll.scrollToItem(0) }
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
                                    FilterChip(filter == tab, {
                                        if (filter != tab) { follows.stop(); filter = tab }
                                    }, { Text((tab?.label ?: "全部") + " $count") })
                                }
                            }
                            Note(follows.progress.ifEmpty { "仅在前台手动刷新当前范围。超过 90 秒的状态需重新核对。" })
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
                                        Text("当前范围无匹配服务")
                                        TextButton({ reset(); search = ""; group = null }) { Text("查看全部关注") }
                                    }
                                }
                            }
                        }
                        items(visible, key = { it.entry.uid }) { row ->
                            val expanded = selected == row.entry.uid
                            FollowLine(vm, row, expanded, {
                                selected = if (expanded) "" else row.entry.uid
                            }, { removing = row }, { incident = it })
                        }
                    }
                }
            }
        }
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
private fun FollowLine(vm: LoomModel, row: FollowState, expanded: Boolean, toggle: () -> Unit,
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
            Note((if (!row.live) "上次 · ${entry.status} · " else "") + entry.at.moment(true))
        }
        if (expanded) {
            Surface(shape = RoundedCornerShape(12.dp), color = Accent.copy(.05f), contentColor = Ink) {
                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
