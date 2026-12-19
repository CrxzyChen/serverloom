package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ServiceAccess(
    vm: LoomModel, host: Host, modifier: Modifier = Modifier, incidentAt: Long = 0,
    draft: String = "", enabled: Boolean = true, append: ((String) -> Unit)? = null,
) {
    val monitor = vm.services
    val token = remember(host, incidentAt) { Any() }
    OutlinedButton({ monitor.open(token, host) }, modifier, enabled = enabled && vm.available(host),
        contentPadding = PaddingValues(horizontal = 14.dp)) {
        Icon(Icons.Outlined.Dns, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("服务状态")
    }
    if (monitor.owner !== token) return
    val scroll = rememberLazyListState()
    val belowFilters by remember { derivedStateOf { scroll.firstVisibleItemIndex > 1 } }
    val scope = rememberCoroutineScope()
    DisposableEffect(token) {
        onDispose { if (monitor.owner === token) monitor.close() }
    }
    LaunchedEffect(token, monitor.auto, monitor.busy, monitor.follows.saving) {
        if (monitor.auto && !monitor.busy && !monitor.follows.saving) {
            delay(30_000)
            if (monitor.owner === token && monitor.auto) monitor.refresh()
        }
    }
    Dialog(onDismissRequest = monitor::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(10.dp),
            contentAlignment = Alignment.Center) {
            Surface(color = Panel, contentColor = Ink, shape = RoundedCornerShape(20.dp),
                modifier = Modifier.widthIn(max = 580.dp).fillMaxSize()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("服务状态", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                            Text(host.name, color = Muted, fontSize = 13.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        if (belowFilters) IconButton({ scope.launch { scroll.scrollToItem(0) } }) {
                            Icon(Icons.Outlined.VerticalAlignTop, "返回服务筛选")
                        }
                        if (monitor.busy) TextButton(monitor::cancel) { Text("取消查询") }
                        else if (belowFilters) IconButton(monitor::refresh) { Icon(Icons.Outlined.Refresh, "刷新") }
                        else TextButton(monitor::refresh) {
                            Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("刷新")
                        }
                        IconButton(monitor::close) { Icon(Icons.Outlined.Close, "关闭服务状态") }
                    }
                    if (monitor.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else HorizontalDivider(color = Hair)
                    ServiceList(monitor, incidentAt, draft, append, scroll)
                }
            }
        }
    }
}

private enum class ServiceFilter(val title: String) { All("全部"), Bad("异常"), Changed("变化"), Followed("关注") }

@Composable
private fun ServiceList(
    monitor: ServiceMonitor, incidentAt: Long, draft: String, append: ((String) -> Unit)?,
    scroll: LazyListState,
) {
    val reading = monitor.reading
    val prior = monitor.prior
    val host = monitor.target ?: return
    val follows = monitor.follows
    val pinned = remember(follows.book, host) {
        follows.book.rows.filter { it.target == host.binding() }.associateBy { it.kind to it.id }
    }
    var removing by remember(reading, pinned) { mutableStateOf<ServiceFollow?>(null) }
    removing?.let { entry ->
        UnfollowDialog(entry, { removing = null }) {
            follows.change(host, remove = entry)
            removing = null
        }
    }
    val comparison = remember(reading, prior, incidentAt) { compareServices(reading, prior, incidentAt) }
    var source by remember { mutableStateOf<ServiceKind?>(null) }
    var filter by remember { mutableStateOf(ServiceFilter.All) }
    var search by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(nowSeconds()) }
    LaunchedEffect(reading) {
        while (true) {
            now = nowSeconds()
            delay(1_000)
        }
    }
    val stale = reading != null && (monitor.error.isNotEmpty() || reading.stale(now))
    fun followed(row: ServiceRow) = pinned.containsKey(row.kind to row.item.id)
    val matches = remember(comparison, source, search, pinned) {
        val word = search.trim()
        comparison.rows.filter { row ->
            (source == null || row.kind == source) &&
                (word.isEmpty() || listOf(row.item.name, row.item.id, row.status, row.item.state, row.item.sub,
                    row.item.result, row.item.health, row.kind.title).any { it.contains(word, ignoreCase = true) })
        }.sortedByDescending { followed(it) }
    }
    val visible = remember(matches, filter, pinned) {
        when (filter) {
            ServiceFilter.All -> matches
            ServiceFilter.Bad -> matches.filter { it.tone == ServiceTone.Bad }
            ServiceFilter.Changed -> matches.filter { it.change.isNotEmpty() }
            ServiceFilter.Followed -> matches.filter { followed(it) }
        }
    }
    val comparable = comparison.compared.filter { source == null || it == source }
    val canAuto = monitor.error.isEmpty() && reading?.sources?.values?.any { it.state == "ok" } == true
    LaunchedEffect(filter, search, source) { scroll.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxWidth(), state = scroll, contentPadding = PaddingValues(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val caption = when {
                    reading == null -> if (monitor.busy) "正在只读查询…" else "无当前读数"
                    stale -> "旧读数  " + reading.at.moment()
                    else -> "查询于  " + reading.at.moment()
                }
                Note(caption, if (stale) Warning else Muted, Modifier.weight(1f))
                Row(Modifier.toggleable(monitor.auto, enabled = canAuto, role = Role.Checkbox) { monitor.auto = it }
                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = monitor.auto, onCheckedChange = null, enabled = canAuto)
                    Spacer(Modifier.width(6.dp))
                    Note("每 30 秒刷新")
                }
            }
            if (monitor.error.isNotEmpty()) Note(monitor.error, Warning)
            if (incidentAt > 0) Note("告警 " + incidentAt.moment(true) + " · 以下为当前状态，时间接近仅供排查。")
        }
        if (follows.error.isNotEmpty()) item { Note(follows.error, Warning) }
        if (reading == null) {
            item { Note("仅查询本机 Docker 和 systemd 系统服务。关闭窗口或切到后台会停止查询。") }
            return@LazyColumn
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                for (kind in ServiceKind.entries) {
                    val current = reading.sources.getValue(kind)
                    val issues = comparison.rows.count { it.kind == kind && it.tone == ServiceTone.Bad }
                    val selected = source == kind
                    val color = if (selected) Accent else Hair
                    Surface(onClick = {
                        source = if (selected) null else kind
                        filter = ServiceFilter.All
                    }, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, color),
                        color = if (selected) Accent.copy(alpha = .08f) else Panel,
                        modifier = Modifier.weight(1f).fillMaxHeight().semantics { this.selected = selected }) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                            Text(kind.title, color = if (selected) Accent else Ink,
                                fontWeight = FontWeight.Medium, fontSize = 15.sp)
                            Note(current.status + if (issues > 0) " · $issues 异常" else "", when {
                                !current.complete -> Warning
                                issues > 0 -> Bad
                                else -> Muted
                            })
                        }
                    }
                }
            }
        }
        for ((kind, current) in reading.sources) {
            val hint = current.hint(kind)
            if (hint.isNotEmpty()) item { Note(hint, Warning) }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (mode in ServiceFilter.entries) {
                        val count = when (mode) {
                            ServiceFilter.All -> matches.size
                            ServiceFilter.Bad -> matches.count { it.tone == ServiceTone.Bad }
                            ServiceFilter.Changed -> matches.count { it.change.isNotEmpty() }
                            ServiceFilter.Followed -> matches.count { followed(it) }
                        }
                        FilterChip(filter == mode, { filter = mode }, { Text("${mode.title} $count") })
                    }
                }
                IconButton({ searching = !searching; search = "" }) {
                    if (searching) Icon(Icons.Outlined.Close, "收起服务搜索")
                    else Icon(Icons.Outlined.Search, "搜索服务")
                }
            }
            if (searching) OutlinedTextField(search, { search = it.take(255) }, Modifier.fillMaxWidth(),
                label = { Text("名称、容器 ID 或状态") }, singleLine = true)
            if (comparable.isNotEmpty() && prior != null)
                Note("对比 " + prior.at.moment() + " · " + comparable.joinToString("、") { it.title } +
                    if (visible.any { it.gone }) "。未再列出不代表已删除。" else "")
            if (append != null && draft.length >= 320) Note("备注上限为 360 字，空间不足时请先精简内容。", Warning)
        }
        if (visible.isEmpty()) item {
            Note(when {
                search.isNotBlank() -> "未找到匹配的服务。"
                filter == ServiceFilter.Changed && comparable.isEmpty() -> "请在 5 分钟内再刷新一次，两次列表完整时可比较变化。"
                filter == ServiceFilter.Changed -> "本次未检测到变化。"
                source?.let { reading.sources[it]?.state != "ok" } == true ||
                    reading.sources.values.none { it.state == "ok" } -> "当前来源不可用，请核对上方提示。"
                filter == ServiceFilter.Bad -> "当前列表未发现异常。"
                filter == ServiceFilter.Followed -> "列表中没有已关注的服务。可到运维总览查看所有关注项。"
                else -> "当前来源没有列出服务。"
            })
        }
        items(visible, key = { it.kind.key + "-" + it.item.id }) { row ->
            val value = if (append == null || row.gone) null
                else (if (draft.isEmpty()) "" else "$draft · ") + row.note(reading.at)
            val entry = pinned[row.kind to row.item.id]
            val enabled = !monitor.busy && follows.ready && !follows.saving && (entry != null ||
                (!stale && !row.gone && reading.sources.getValue(row.kind).complete))
            ServiceLine(row, value, !stale && !monitor.busy, source == ServiceKind.Docker,
                entry != null, enabled, {
                    if (entry != null) removing = entry
                    else follows.change(host, kind = row.kind, id = row.item.id, reading = reading)
                }) {
                if (append != null && value != null && value.length <= 360 && monitor.reading === reading &&
                    !monitor.busy && monitor.error.isEmpty() && !reading.stale(nowSeconds())) {
                    append(value)
                    monitor.close()
                }
            }
        }
        item { Note("只读查询。点星标关注并置顶，只有关注项会在本机加密保留最近变化。") }
    }
}

@Composable
private fun ServiceLine(row: ServiceRow, value: String?, fresh: Boolean, showId: Boolean,
    followed: Boolean, enabled: Boolean, toggle: () -> Unit, append: () -> Unit) {
    val tone = when (row.tone) {
        ServiceTone.Bad -> Bad
        ServiceTone.Caution -> Warning
        ServiceTone.Good -> Good
        ServiceTone.Idle -> Muted
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        HorizontalDivider(color = Hair, modifier = Modifier.padding(bottom = 5.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(toggle, enabled = enabled) {
                Icon(if (followed) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    (if (followed) "取消关注 " else "关注 ") + row.item.name,
                    tint = if (followed) Warning else if (enabled) Muted else Hair)
            }
            Text(row.item.name, Modifier.weight(1f), fontWeight = FontWeight.Medium, fontSize = 15.sp)
            Text(row.status, color = tone, fontWeight = FontWeight.Medium, fontSize = 13.sp)
        }
        val detail = if (row.gone) "" else row.item.detail(row.kind)
        val label = if (showId) "Docker · " + row.item.id.take(12) else row.kind.title
        Note(label + if (detail.isEmpty()) "" else " · $detail")
        if (!row.gone && row.item.changedAt > 0)
            Note("状态变更  " + row.item.changedAt.moment(true) + when {
                row.skew -> " · 主机时间有偏差"
                row.near -> " · 告警前后 10 分钟内"
                else -> ""
            }, if (row.near) Accent else Muted)
        if (row.change.isNotEmpty()) Note(row.change, Accent)
        if (value != null) TextButton(append, Modifier.align(Alignment.End),
            enabled = fresh && value.length <= 360) {
            Text(if (value.length <= 360) "填入备注" else "备注空间不足")
        }
    }
}

@Composable
internal fun UnfollowDialog(entry: ServiceFollow, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text("取消关注") },
        text = { Text("将停止监控并清除 " + entry.name + " 的本机变化和告警记录。") },
        confirmButton = { TextButton(confirm) { Text("确认取消关注") } },
        dismissButton = { TextButton(dismiss) { Text("保留") } })
}
