package dev.serverloom.android

import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal fun fleetDraft(readings: List<FleetEvidence>, at: Long): String {
    require(readings.size in 1..8)
    return buildString {
        appendLine("请对照以下巡检快照，按风险排序，区分已确认异常、过期读数和缺测。逐台列出证据和下一步核查建议。")
        appendLine("汇总时间  " + at.moment(true))
        readings.forEachIndexed { i, row ->
            appendLine()
            appendLine("S${i+1}")
            appendLine(diagnostic(row.status, row.limits, at, row.patrol))
        }
    }
        .trim()
}

@Composable
internal fun FleetReview(vm: LoomModel, rows: List<FleetEvidence>, close: () -> Unit) {
    var ids by remember { mutableStateOf(rows.take(8).map { it.host.id }.toSet()) }
    var preview by remember { mutableStateOf(false) }
    var readLive by remember { mutableStateOf(false) }
    val chosen = rows.filter { it.host.id in ids }
    val hosts = chosen.map { it.host }
    val available = hosts.all { vm.available(it) && vm.current(it) }
    val instant = remember(preview) { nowSeconds() }
    val draft =
        remember(ids, instant) {
            if (chosen.isEmpty()) ""
            else fleetDraft(chosen, instant)
        }
    AssistantSheet(
        if (preview) "核对巡检摘要" else "对比巡检结果",
        { if (preview) preview = false else close() },
    ) {
        if (!preview) {
            Note("已选 ${chosen.size} / 8 台 · 当前筛选有 ${rows.size} 台可对照。按异常优先预选。")
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(rows, key = { it.host.id }) { (h, result, limits, patrol) ->
                    val on = h.id in ids
                    val enabled = on || ids.size < 8
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = enabled) {
                                ids = if (on) ids - h.id else ids + h.id
                                readLive = false
                            }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(on, null, enabled = enabled)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text((if (on) "S${hosts.indexOf(h)+1} · " else "") + h.name)
                            Note(
                                (if (patrol) "巡检 · " else "手动 · ") + result.label(limits, instant) +
                                    " · " +
                                    result.at.moment(true)
                            )
                        }
                    }
                }
            }
            Button({ preview = true }, Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty()) {
                Text("预览脱敏摘要")
            }
        } else {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Note(
                    "仅本机可见  " + hosts.mapIndexed { i, h -> "S${i+1} " + h.name }.joinToString("  ")
                )
                HorizontalDivider(color = Hair)
                Text(draft)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(readLive, { readLive = it }, enabled = available)
                Column {
                    Text("同时授权只读巡检")
                    Note(if (available) "允许助手继续查询所选主机的指标和历史摘要。" else "存在未配置或未解锁的主机，仅可使用快照。")
                }
            }
            Note("不带主机名、地址或凭据。进入助手后仍须手动发送。", Accent)
            Button(
                {
                    vm.assistant.startComparison(
                        if (readLive && available) hosts else emptyList(),
                        draft,
                    )
                    close()
                },
                Modifier.fillMaxWidth(),
                enabled = hosts.all(vm::current),
            ) {
                Text("带到 Codex 诊断")
            }
        }
    }
}

private val logKeywords = listOf(
    "内存不足" to "out of memory|oom[_ -]?kill|内存不足",
    "空间不足" to "no space left|disk full|空间不足",
    "权限不足" to "permission denied|access denied|权限不足|拒绝访问",
    "连接中断" to "connection (?:reset|refused)|broken pipe|连接中断|连接被拒绝",
    "超时" to "time(?:d[ -]?)?out|超时",
    "服务重启" to "restart(?:ed|ing)?|服务重启",
).map { (label, rule) -> label to Regex(rule, RegexOption.IGNORE_CASE) }

internal fun localLogCounts(text: String): String {
    if (text.isBlank()) return ""
    val lines = text.take(4096).lines()
    val summary = logKeywords.mapNotNull { (label, rule) ->
        val count = lines.count(rule::containsMatchIn)
        if (count > 0) "$label $count 行" else null
    }
    return "本机选取的日志共 ${lines.size} 行 · " +
        summary.joinToString(" · ").ifEmpty { "未匹配内置关键词" }
}

internal fun relatedIncidents(event: Incident, history: List<Incident>): List<Incident> {
    if (event.hostId.isEmpty() || event.revision.isEmpty() || event.at <= 0) return emptyList()
    return history.filter {
        it.key != event.key && it.hostId == event.hostId && it.revision == event.revision &&
            it.plan == event.plan && it.rule in rules && it.at > 0 &&
            (event.plan.isNotEmpty() || ("/" in event.key && "/" in it.key &&
                it.key.substringBefore('/') == event.key.substringBefore('/'))) &&
            kotlin.math.abs(it.at - event.at) <= 1800
    }.sortedBy { kotlin.math.abs(it.at - event.at) }.take(6).sortedBy { it.at }
}

internal fun incidentDraft(event: Incident, history: List<Incident>? = null, log: String = ""): String = buildString {
    appendLine("请复盘这条巡检事件，说明已知事实、可能原因和需要补查的指标。")
    appendLine("规则  " + (rules[event.rule] ?: "其他"))
    appendLine("触发时间  " + event.since.moment(true))
    if (event.recovery) appendLine("恢复时间  " + event.at.moment(true))
    event.metric()?.let { m ->
        appendLine((if (event.recovery) "恢复读数  " else "告警读数  ") + m.display(event.value))
        appendLine("告警阈值  " + m.display(event.high) + "  恢复阈值  " + m.display(event.clear))
    }
    if (history != null) {
        val nearby = relatedIncidents(event, history)
        appendLine(if (nearby.isEmpty()) "前后 30 分钟无其他符合条件的留存事件"
            else "前后 30 分钟内同一连接和来源的相关事件（最多 6 条）")
        for (row in nearby) {
            append(row.at.moment(true) + " · " + rules[row.rule])
            append(if (row.recovery) "恢复" else "触发")
            val metric = row.metric()
            if (metric != null && row.value?.isFinite() == true) append(" · " + metric.display(row.value))
            appendLine()
        }
    }
    if (log.isNotBlank()) {
        appendLine(localLogCounts(log))
        appendLine("关键词只表示命中行数，同一行可重复计类，时间和因果关系未经核实。")
    }
    append("以上为历史记录，不能代表当前状态。请区分事实与推测，并建议如何用只读检查验证恢复。")
}

// Accept numerical readings and predefined labels only. Do not export remote
// descriptions, volume names, interface labels or user-entered identifiers.
internal fun diagnostic(status: Status, limits: List<Metric>, now: Long, patrol: Boolean = false): String = buildString {
    appendLine(if (patrol) "NodeTern · 巡检计划摘要" else "NodeTern · 手动巡检摘要")
    val safe = defaults.map { m ->
        limits
            .firstOrNull { it.id == m.id && it.validate() }
            ?.let {
                m.copy(high = it.high, clear = it.clear)
            } ?: m
    }
    appendLine("检查时间  " + status.at.moment(true))
    appendLine("采样时间  " + status.sample.moment(true))
    appendLine("状态  " + status.label(safe, now))
    if (status.state == "fault" && status.detail == "磁盘余量不足，采集已暂停")
        appendLine("采集器报告磁盘余量不足，已暂停采样。不能据此推算使用率或目录占用。")
    if (status.expired(now)) appendLine("以下是旧读数，不能代表当前状态。")
    appendLine()
    safe.forEach { m ->
        val value =
            status.readings[m.id]?.takeIf { it.isFinite() && it >= 0 && (m.rate || it <= 100) }
        val mark =
            when {
                value == null -> "缺测"
                m.id in status.partial -> "数据不全"
                value >= m.high -> "达到阈值"
                else -> ""
            }
        val label = if (patrol) "   计划阈值 " else "   本机阈值 "
        appendLine(m.label + "  " + m.display(value) + label + m.display(m.high) + "  " + mark)
    }
    appendLine()
    append(if (patrol) "这是手机巡检计划的采样。请结合告警记录、历史和最新读数分析可能原因。"
        else "单次手动检查不会触发或解除桌面告警。请结合历史和最新读数分析可能原因。")
}

@Composable
internal fun DiagnosticPreview(vm: LoomModel, status: Status) {
    var preview by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
            uri ->
            val content = preview
            if (uri != null && content != null && !vm.locked)
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            check(uri.scheme == "content")
                            val descriptor =
                                checkNotNull(vm.app.contentResolver.openFileDescriptor(uri, "rw"))
                            if (descriptor.statSize != 0L) {
                                descriptor.close()
                                error("请选择新建的空文件")
                            }
                            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use {
                                it.write(content.toByteArray())
                            }
                        }
                        preview = null
                        vm.notice = "已保存脱敏诊断摘要"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        preview = null
                        vm.error = e.present()
                    }
                }
        }
    OutlinedButton(
        { preview = diagnostic(status, vm.inventory.metrics, nowSeconds()) },
        Modifier.fillMaxWidth(),
    ) {
        Text("预览脱敏诊断摘要")
    }
    preview?.let { body ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("诊断摘要") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Note("只含时间、状态和指标。未包含主机名、账号、路径、命令和日志。进入助手后仍需确认发送。", Accent)
                    Text(body)
                    FilledTonalButton(
                        {
                            preview = null
                            vm.assistant.start(summary = "请根据这份巡检摘要分析异常，说明依据和下一步核查建议。\n\n" + body)
                        },
                        Modifier.fillMaxWidth(),
                    ) {
                        Text("带到 Codex 诊断")
                    }
                }
            },
            confirmButton = {
                TextButton({ save.launch("NodeTern-diagnostic.txt") }) { Text("保存文本") }
            },
            dismissButton = {
                Row {
                    TextButton({ preview = null }) { Text("关闭") }
                    TextButton({
                        copyText(vm.app, body)
                        preview = null
                        vm.notice = "已复制诊断摘要"
                    }) {
                        Text("复制")
                    }
                }
            },
        )
    }
}
