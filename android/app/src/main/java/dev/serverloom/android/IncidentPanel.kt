package dev.serverloom.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class TimelineEntry(val at: Long, val title: String, val detail: String = "")
internal fun incidentTimeline(book: PatrolBook, e: Incident, active: OpenCase?): List<TimelineEntry> {
    val key = e.caseRef()
    val items = book.events.filter { it.caseRef() == key }
    val start = items.firstOrNull { !it.recovery } ?: e.takeUnless { it.recovery }
    val end = items.firstOrNull { it.recovery } ?: e.takeIf { it.recovery }
    val metric = e.metric()
    val points = (start?.samples.orEmpty() + active?.progress?.trail.orEmpty() + end?.samples.orEmpty())
        .distinctBy { it.stamp }
    return buildList {
        add(TimelineEntry(e.since, "触发告警", start?.value?.let { metric?.display(it) }.orEmpty()))
        if (metric != null) for (p in points) {
            if (p.stamp != e.since && p.stamp != end?.at)
                add(TimelineEntry(p.stamp, "指标采样", metric.display(p.value)))
        }
        book.actions.filter { it.ref == key }.forEach { a ->
            add(if (a.stage.isNotEmpty()) TimelineEntry(a.at, handlingStages.getValue(a.stage), a.note)
                else TimelineEntry(a.at, "手动复查", a.description(metric)))
        }
        book.activity.filter { it.target == key.target && it.at >= e.since &&
            (end == null || it.at <= end.at) }.takeLast(10).forEach {
            add(TimelineEntry(it.at, "同期操作", activityLabels.getValue(it.kind)))
        }
        if (end != null) add(TimelineEntry(end.at, "巡检已确认恢复", metric?.display(end.value).orEmpty()))
    }.asReversed().sortedByDescending { it.at }
}

@Composable
internal fun IncidentPanel(vm: LoomModel, e: Incident, draft: String, edit: (String) -> Unit) {
    val book = vm.alerts.local
    val ref = e.caseRef()
    val host = e.match(vm.inventory.hosts)
    val current = remember(book, ref) { book.activeCases().singleOrNull { it.ref == ref } }
    val actions = remember(book, ref) { book.actions.filter { it.ref == ref } }
    val stage = actions.lastStage()
    val result = actions.lastOrNull { it.verdict.isNotEmpty() }
    val timeline = remember(book, e) { incidentTimeline(book, e, current) }
    var expanded by remember(ref) { mutableStateOf(actions.isNotEmpty() || e.recovery) }
    var phase by remember(ref, stage) { mutableStateOf(stage) }
    var selecting by remember(ref) { mutableStateOf(false) }
    var busy by remember(ref) { mutableStateOf(false) }
    var feedback by remember(ref) { mutableStateOf("") }
    var error by remember(ref) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun act(review: Boolean) {
        if (busy || current == null || host == null) return
        val request = CaseRequest(ref, current.plan.revision, actions.lastOrNull()?.id)
        val note = draft
        val selected = phase
        busy = true
        feedback = ""
        error = ""
        scope.launch {
            try {
                vm.alerts.handle(request, host, selected, note, review)
                if (!review) {
                    edit("")
                    feedback = "已保存到本机"
                }
                expanded = true
            } catch (cancel: CancellationException) {
                feedback = "已取消复查"
                throw cancel
            } catch (ex: Exception) {
                error = ex.present()
                vm.alerts.refresh()
            } finally {
                busy = false
            }
        }
    }
    HorizontalDivider(color = Hair)
    if (current != null && host != null && !e.recovery) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("处理记录", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Box {
                TextButton({ selecting = true }, enabled = !busy) {
                    Text(handlingStages.getValue(phase))
                    Icon(Icons.Outlined.ArrowDropDown, "选择处理状态")
                }
                DropdownMenu(selecting, { selecting = false }) {
                    handlingStages.forEach { (key, label) ->
                        DropdownMenuItem({ Text(label) }, {
                            phase = key
                            selecting = false
                            feedback = ""
                        })
                    }
                }
            }
        }
        OutlinedTextField(
            draft, { if (it.length <= 360) { edit(it); feedback = "" } },
            Modifier.fillMaxWidth(), enabled = !busy, label = { Text("处理备注") }, maxLines = 5,
            supportingText = { Text("本机加密，勿填凭据  " + draft.length + "/360") },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedButton({ act(false) }, enabled = !busy && (phase != stage || draft.isNotBlank()),
                contentPadding = PaddingValues(horizontal = 14.dp)) { Text("保存记录") }
            if (vm.alerts.probing == ref)
                OutlinedButton({ vm.alerts.cancelProbe() }) { Text("取消复查") }
            else
                Button({ act(true) }, enabled = !busy && vm.alerts.probing == null &&
                    !vm.groupRunning && vm.alerts.reviewing == null && vm.available(host),
                    contentPadding = PaddingValues(horizontal = 14.dp)) { Text("只读复查") }
            ServiceAccess(vm, host, incidentAt = e.since, draft = draft, enabled = !busy, append = { value ->
                edit(value)
                feedback = "已填入备注，确认后请保存记录"
            })
        }
        if (vm.alerts.probing == ref) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (result != null) Note(
            result.at.moment(true) + " · " + result.description(e.metric()),
            when (result.verdict) { "clear" -> Good; "high" -> Bad; else -> Warning },
        )
        Note("复查只读取当前主机，不累计恢复次数。巡检确认恢复进度 " + current.progress.count + " / 2")
        if (!current.plan.enabled) Note("此计划已暂停。恢复巡检后才能继续确认。", Warning)
        if (feedback.isNotEmpty()) Note(feedback, Good)
        if (error.isNotEmpty()) Note(error, Bad)
    } else if (!e.recovery && timeline.none { it.title == "巡检已确认恢复" }) {
        Note("此条告警已停止跟踪，仅保留历史。", Warning)
    }
    if ((current == null || e.recovery) && host != null && vm.available(host))
        ServiceAccess(vm, host, incidentAt = e.since)
    if ((current == null || host == null) && draft.isNotBlank()) {
        Note("告警已停止跟踪，备注未保存。可在关闭前复制。", Warning)
        OutlinedTextField(draft, {}, readOnly = true, label = { Text("未保存的处理备注") })
    }
    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.History, null, Modifier.size(19.dp), tint = Accent)
        Spacer(Modifier.width(8.dp))
        Text("故障时间线 · " + timeline.size, Modifier.weight(1f), fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold)
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = Muted)
    }
    if (expanded) {
        for (item in timeline) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color =
                    when (item.title) { "触发告警" -> Bad; "巡检已确认恢复" -> Good; else -> Ink })
                Note(item.at.moment(true))
                if (item.detail.isNotBlank()) Note(item.detail, Ink)
                HorizontalDivider(Modifier.padding(top = 5.dp), color = Hair)
            }
        }
        Note("每条告警保留最近 12 条处理与复查记录，优先保留最后一次状态设置。同期操作仅供对照。")
    }
}
