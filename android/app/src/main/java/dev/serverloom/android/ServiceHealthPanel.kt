package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun HealthFilters(book: ServiceBook, now: Long, current: String, enabled: Boolean = true,
                           home: Boolean = false, change: (String) -> Unit) {
    val counts = book.healthCounts(now)
    val labels = healthNames + mapOf("interrupted" to "检查中断", "quiet" to "维护静默")
    val visible = labels.filter { (key, _) -> counts.getValue(key) > 0 || current == key }
    if (visible.isEmpty()) return
    Row(Modifier.fillMaxWidth().phoneHorizontal(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (home) Spacer(Modifier.width(10.dp))
        Note(if (home) "本机监控" else "后台")
        visible.forEach { (key, name) ->
            val count = counts.getValue(key)
            val color = when (key) {
                "healthy" -> Good
                "alert","lost" -> Bad
                "interrupted","late","pending","uncertain" -> Warning
                else -> Ink
            }
            FilterChip(current == key, { change(key) }, { Text("$name $count", color = color) },
                enabled = enabled, modifier = Modifier.semantics { contentDescription = "筛选$name $count 项" })
        }
        if (home) Spacer(Modifier.width(10.dp))
    }
}

internal fun watchReceipt(value: String) = when (value) {
    "muted" -> "仅记录"
    "maintenance" -> "维护静默"
    "history" -> "补查时已取得读数"
    else -> deliveryDescriptions[value] ?: "通知结果未知"
}

@Composable
internal fun ServiceContinuity(vm: LoomModel, row: FollowState, now: Long, batch: String, available: Boolean) {
    val monitor = row.entry.watch ?: return
    val follows = vm.services.follows
    var preview by remember { mutableStateOf<WatchPreview?>(null) }
    Note("上次有效读数 · " + if (monitor.validAt > 0) monitor.validAt.moment(true) else "尚无记录")
    if (monitor.enabled) {
        val quiet = monitor.maintenance(now)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (quiet) Note("静默至 " + monitor.quietUntil.moment(true), Accent)
            TextButton({
                val scope = follows.book.activeWatches.filter { it.target == row.entry.target }
                preview = WatchPreview(scope, now, row.entry)
            }, enabled = available) { Text(if (quiet) "管理静默" else "维护静默") }
        }
    }
    val gap = monitor.health?.gap
    if (monitor.interrupted(now) && gap?.end != 0L)
        Note("检查中断 · 自 " + (monitor.anchor + SERVICE_GAP).moment(true) + " 起已超过有效读数间隔", Warning)
    if (gap != null) {
        if (batch.isNotEmpty() && batch == gap.batch) Note("本次通知 · 检查中断", Accent)
        val name = if (gap.end > 0L) "上次检查中断" else "检查中断"
        val end = if (gap.end > 0L) gap.end.moment(true) else "现在"
        Note("$name · " + (gap.from + SERVICE_GAP).moment(true) + " 至 $end · " + watchReceipt(gap.delivery), Warning)
    }
    monitor.activeIncident?.let { event ->
        Note("本次告警处理状态 · 仍需后台检查确认恢复")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, label) in serviceStages) {
                FilterChip(event.stage == key, {
                    follows.manage(listOf(row.entry), WatchAction.Stage, stage = key)
                }, { Text(label) }, enabled = available)
            }
        }
    }
    HistoryChart(monitor, now)
    preview?.let { WatchPreviewDialog(vm, it) { preview = null } }
}

@Composable
private fun barColor(code: String): Color = when (code) {
    "g" -> Good
    "b" -> Bad
    "e", "u", "w" -> Warning
    "gap" -> Accent
    "p", "s" -> Muted
    else -> Hair
}

@Composable
private fun HistoryChart(watch: ServiceWatch, now: Long) {
    var expanded by remember { mutableStateOf(false) }
    var days by remember { mutableIntStateOf(1) }
    var index by remember(days) { mutableIntStateOf(if (days == 1) 23 else 27) }
    TextButton({ expanded = !expanded }) {
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            null, Modifier.size(17.dp))
        Text("监控历史")
    }
    if (!expanded) return
    val bins = remember(watch, now, days) { watch.timeline(now, days) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (d in listOf(1, 7)) FilterChip(days == d, { days = d }, { Text(if (d == 1) "24 小时" else "7 天") })
    }
    Note("从左到右，逐行至现在 · 每格 " + (if (days == 1) "1" else "6") + " 小时")
    val columns = if (days == 1) 8 else 7
    for ((line, cells) in bins.chunked(columns).withIndex()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            cells.forEachIndexed { i, bin ->
                val pos = line * columns + i
                val chosen = index == pos
                val mixed = bin.code != "gap" && bin.gaps.isNotEmpty()
                val outline = if (chosen) Modifier.border(1.dp, Accent, RoundedCornerShape(6.dp)) else Modifier
                Box(Modifier.weight(1f).height(32.dp).then(outline)
                    .clickable { index = pos }.semantics {
                        selected = chosen
                        contentDescription = "检查时段 ${pos+1} · ${bin.from.moment(true)} · ${pointNames[bin.code]}" +
                            if (mixed) " · 含中断" else ""
                    }.padding(4.dp)) {
                    Box(Modifier.fillMaxSize().background(barColor(bin.code), RoundedCornerShape(3.dp)))
                    if (mixed) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(6.dp).background(Accent))
                }
            }
        }
    }
    Row(Modifier.phoneHorizontal(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        for ((code, label) in listOf("g" to "正常", "b" to "异常", "u" to "待核对", "gap" to "中断",
                "p" to "暂停", "empty" to "无记录")) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(9.dp).background(barColor(code), RoundedCornerShape(2.dp)))
                Text(label, color = Muted, fontSize = 12.sp)
            }
        }
    }
    val bin = bins[index]
    Text(bin.from.moment(true) + " 至 " + bin.to.moment(true), fontWeight = FontWeight.Medium, fontSize = 13.sp)
    for ((from, to) in bin.gaps) Note("检查中断 · " + from.moment() + " 至 " + to.moment(), Warning)
    for (e in watch.events) if (e.at >= bin.from && (e.at < bin.to || index == bins.lastIndex && e.at == bin.to))
        Note(e.at.moment() + if (e.recovery) " · 确认恢复" else " · 确认异常", if (e.recovery) Good else Bad)
    if (bin.points.isEmpty()) Note("此时段没有后台读数，无法判断服务状态。")
    else {
        var showAll by remember(index, days) { mutableStateOf(false) }
        for (point in if (showAll) bin.points else bin.points.takeLast(5))
            Note(point.at.moment() + " · " + pointNames[point.code])
        if (bin.points.size > 5) TextButton({ showAll = !showAll }) {
            Text(if (showAll) "收起读数" else "查看全部 ${bin.points.size} 条记录")
        }
    }
}
