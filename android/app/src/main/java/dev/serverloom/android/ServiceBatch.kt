package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal data class WatchPreview(val rows: List<ServiceFollow>, val at: Long, val anchor: ServiceFollow? = null)

@Composable
internal fun WatchPreviewDialog(vm: LoomModel, preview: WatchPreview, close: () -> Unit) {
    val (rows, at, anchor) = preview
    val targets = remember(preview) { rows.map { it.target }.distinct() }
    val hosts = vm.inventory.hosts
    val actions = remember(preview) {
        WatchAction.entries.filter { action ->
            action != WatchAction.Stage && (anchor == null || action == WatchAction.Quiet ||
                action == WatchAction.CancelQuiet) && rows.any { action.applies(it.watch, at) }
        }
    }
    if (actions.isEmpty()) { LaunchedEffect(Unit) { close() }; return }
    var action by remember(preview) { mutableStateOf(
        if (anchor?.watch?.maintenance(at) == true) WatchAction.CancelQuiet else actions.first()
    ) }
    var single by remember { mutableStateOf(anchor != null) }
    var host by remember { mutableStateOf<Binding?>(null) }
    var selectHost by remember { mutableStateOf(false) }
    var minutes by remember { mutableIntStateOf(60) }
    val starts = action == WatchAction.Enable || action == WatchAction.Record
    val eligible = remember(single, host, action, preview) {
        rows.filter { (!single || it.uid == anchor?.uid) && (host == null || host == it.target) &&
            action.applies(it.watch, at) }
    }
    var chosen by remember(eligible, action) { mutableStateOf(eligible.map { it.uid }.toSet()) }
    val selected = eligible.filter { it.uid in chosen }
    val count = selected.distinctBy { it.target }.size
    val blocked = selected.any { row ->
        val current = row.target.find(hosts)
        current == null || starts && !current.unattended
    }
    val follows = vm.services.follows
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(18.dp), color = Panel, contentColor = Ink,
                modifier = Modifier.widthIn(max = 530.dp).fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 17.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (anchor != null) "维护静默" else "批量管理监控",
                            modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        IconButton(close) { Icon(Icons.Outlined.Close, "关闭监控预览") }
                    }
                    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            if (anchor != null) Row(Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(single, { single = true }, { Text("仅此服务") })
                                FilterChip(!single, { single = false }, { Text("此主机当前监控项") })
                            } else if (targets.size > 1) Box {
                                OutlinedButton({ selectHost = true }) {
                                    Text(host?.find(hosts)?.name ?: "当前筛选内全部主机", Modifier.weight(1f, fill = false),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Icon(Icons.Outlined.ArrowDropDown, null)
                                }
                                DropdownMenu(selectHost, { selectHost = false }) {
                                    DropdownMenuItem({ Text("当前筛选内全部主机") }, { host = null; selectHost = false })
                                    for (t in targets) {
                                        val h = t.find(hosts) ?: continue
                                        DropdownMenuItem({ Text(h.name + " · " + h.host) }, { host = t; selectHost = false })
                                    }
                                }
                            }
                            if (actions.size > 1) FlowRow(Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (a in actions) FilterChip(action == a, { action = a }, { Text(a.label) })
                            }
                            if (action == WatchAction.Quiet) FlowRow(Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (m in quietMinutes) FilterChip(minutes == m, { minutes = m }, {
                                    Text(if (m < 60) "$m 分钟" else "${m / 60} 小时")
                                })
                            }
                            Note(when {
                                starts -> "授权手机在应用关闭或锁定时通过 SSH 只读检查所选来源。约每 15 分钟一次，系统可能延迟。连续两次异常或恢复才确认，长时间中断单独记录。"
                                action == WatchAction.Pause -> "停止后台检查，保留原记录和未恢复的告警。"
                                action == WatchAction.Quiet || action == WatchAction.CancelQuiet ->
                                    "继续检查并保存记录，静默期间不发通知。到期或提前结束后只提醒新事件。只影响下方勾选项。"
                                else -> "后台检查继续，维护静默仍然有效。通知只显示数量，以往事件不会补发。"
                            })
                            if ((action == WatchAction.Enable || action == WatchAction.Notify) && !notificationsAllowed(vm.app))
                                Note("系统通知当前关闭，检查结果仍会保存。", Warning)
                            if (eligible.isEmpty()) Note("当前范围没有适用的服务。")
                            if (blocked) Note("请取消勾选需要交互解锁或连接已变更的项目。", Warning)
                            if (eligible.size > 1) TextButton({
                                chosen = if (chosen.size == eligible.size) emptySet() else eligible.map { it.uid }.toSet()
                            }) { Text(if (chosen.size == eligible.size) "取消全选" else "全选") }
                        }
                        items(eligible, key = { it.uid }) { entry ->
                            val h = entry.target.find(hosts)
                            val checked = entry.uid in chosen
                            HorizontalDivider(color = Hair)
                            Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                                chosen = if (it) chosen + entry.uid else chosen - entry.uid
                            }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Checkbox(checked, null)
                                Column(Modifier.weight(1f)) {
                                    Text(entry.name, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                    val id = if (entry.kind == ServiceKind.Docker) " · " + entry.id.take(12) else ""
                                    Note((h?.let { it.name + " · " + it.host } ?: "连接已变更") + " · " + entry.kind.title + id)
                                    if (starts && h?.unattended != true) Note("无法后台连接", Warning)
                                    if (entry.watch?.maintenance(at) == true) Note("静默中", Accent)
                                    if ((entry.watch?.since ?: 0) > 0) Note("有未恢复告警", Bad)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = Hair)
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Note("已选 $count 台 · ${selected.size} 项", Modifier.weight(1f))
                        Button({
                            follows.manage(selected, action, minutes)
                            close()
                        }, enabled = selected.isNotEmpty() && !blocked && follows.ready && !follows.saving && !follows.running) {
                            Text("确认" + action.label)
                        }
                    }
                }
            }
        }
    }
}
