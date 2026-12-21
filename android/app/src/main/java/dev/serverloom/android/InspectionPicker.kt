package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun InspectionPicker(vm: LoomModel, close: () -> Unit) {
    val ai = vm.assistant
    val source = remember { ai.chat }
    val original = remember { ai.draft }
    val input = original.ifBlank { source.turns.lastOrNull()?.prompt.orEmpty() }
    var filter by remember { mutableStateOf(inspectionAddress(input).orEmpty()) }
    var picked by remember { mutableStateOf<Binding?>(null) }
    val hosts = vm.inventory.hosts.assistantMatches(filter)
    val host = picked?.find(hosts)
    var reading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Status?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val sample = result
    val ready = host != null && vm.available(host) && !vm.writing && ai.draft == original
    AssistantSheet(if (sample == null) "选择巡检主机" else "本机巡检结果", close) {
        if (sample == null) {
            val focus = LocalFocusManager.current
            // Keep room for a complete, tappable result even with a tall software keyboard.
            var editing by remember { mutableStateOf(false) }
            if (!editing) Note("按名称、分组或 IP 前缀在手机上查找。只读检查通过 SSH 读取采集器，结果先留在手机上。")
            OutlinedTextField(
                filter,
                {
                    filter = it.take(80)
                    picked = null
                    error = ""
                },
                Modifier.fillMaxWidth().onFocusChanged { editing = it.isFocused },
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                enabled = !reading,
                singleLine = true,
                label = { Text("搜索名称、地址或分组") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = {
                    if (filter.isNotEmpty())
                        IconButton(
                            {
                                filter = ""
                                picked = null
                                error = ""
                            },
                            enabled = !reading,
                        ) {
                            Icon(Icons.Outlined.Close, "清除搜索")
                        }
                },
            )
            when {
                vm.inventory.hosts.isEmpty() -> Note("请先在服务器页添加或导入连接。", Warning)
                hosts.isEmpty() -> Note("没有匹配的主机。请核对 IP 前缀或换用名称搜索。", Warning)
                else -> if (!editing) Note("共 ${hosts.size} 台 · 请选择一台并核对登录地址", Accent)
            }
            LazyColumn(
                Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(hosts, key = { it.id }) { row ->
                    val selected = row.binding() == picked
                    val available = vm.available(row)
                    Row(
                        Modifier.fillMaxWidth()
                            .background(
                                if (selected) MaterialTheme.colorScheme.secondaryContainer
                                else Raised,
                                RoundedCornerShape(12.dp),
                            )
                            .selectable(
                                selected,
                                enabled = !reading && available,
                                role = Role.RadioButton,
                            ) {
                                focus.clearFocus()
                                picked = row.binding()
                                error = ""
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RadioButton(selected, null, enabled = !reading && available)
                        Column(Modifier.weight(1f)) {
                            Text(row.name)
                            Note(row.address, if (selected) Ink else Muted)
                            row.missing?.let { Note(it, Warning) }
                        }
                        if (!available && row.missing == null)
                            TextButton({ vm.requireAuth(row) {} }, enabled = !reading) {
                                Text("解锁")
                            }
                    }
                }
            }
            if (error.isNotBlank()) Note(error, Warning)
            if (reading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(
                {
                    if (host != null && !reading) {
                        reading = true
                        error = ""
                        scope.launch {
                            try {
                                result = ai.previewInspection(source, host)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.present()
                            } finally {
                                reading = false
                            }
                        }
                    }
                },
                Modifier.fillMaxWidth(),
                enabled = ready && !reading,
            ) {
                Text(if (reading) "正在读取采集器…" else "只读检查并预览")
            }
            if (!editing && original.isNotBlank())
                TextButton(
                    {
                        if (ai.chat == source && ai.draft == original) {
                            close()
                            ai.send()
                        }
                    },
                    Modifier.fillMaxWidth(),
                    enabled = !reading && ai.canSend,
                ) {
                    Text("仅发送原文，不查主机")
                }
        } else if (host == null || !ready) {
            Note("连接或草稿已变化，请关闭后重新选择。", Warning)
        } else {
            val draft =
                remember(sample) {
                    inspectionQuestion(original, source) +
                        "\n\nS1\n" +
                        diagnostic(sample, vm.inventory.metrics, nowSeconds())
                }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Section("S1 · " + host.name)
                Note(host.address)
                if (sample.state != "ok" || sample.readings.isEmpty()) Note(sample.detail, Warning)
                LocalDiskReadings(sample, vm.inventory.metrics.first { it.id == "disk" })
                HorizontalDivider(color = Hair)
                Note("下方内容将放入新的只读巡检对话。旧对话保留，检查草稿后再手动发送。", Accent)
                Text(draft)
                if (draft.length > 12000) Note("内容超过 12000 字，请缩短问题后重试。", Warning)
                Note("如需查看分区容量或目录，请在新对话发送前打开「模型与目标」，关闭规划模式并选择「逐次审批」。")
                if (error.isNotBlank()) Note(error, Warning)
            }
            Button(
                {
                    if (ai.useInspection(source, host, draft)) close()
                    else error = "无法创建巡检对话，请核对主机和草稿后重试。"
                },
                Modifier.fillMaxWidth(),
                enabled = draft.length <= 12000,
            ) {
                Text("带到新对话")
            }
            TextButton({ result = null }, Modifier.fillMaxWidth()) { Text("重新选择主机") }
        }
    }
}

// Mount names remain on this screen. Only diagnostic() can build the shareable summary.
@Composable
private fun LocalDiskReadings(sample: Status, metric: Metric) {
    val disks =
        sample.values["disk"]
            .orEmpty()
            .entries
            .filter { it.value in 0.0..100.0 }
            .sortedByDescending { it.value }
    if (disks.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val stale = sample.expired(nowSeconds()) || sample.state == "stale"
    Column(
        Modifier.fillMaxWidth().background(Raised, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Note("分区使用率 · 路径仅在本机显示")
        if (stale) Note("读数已过期", Warning)
        if ("disk" in sample.partial) Note("部分分区缺测", Warning)
        for ((mount, value) in if (expanded) disks else disks.take(3)) {
            val color = if (stale) Muted else if (value >= metric.high) Bad else Accent
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(visibleControl(mount), Modifier.weight(1f), fontFamily = Mono)
                Text(metric.display(value), color = color)
            }
            LinearProgressIndicator(
                progress = { (value / 100).toFloat() },
                modifier = Modifier.fillMaxWidth(),
                color = color,
                trackColor = Hair,
                drawStopIndicator = {},
            )
        }
        if (disks.size > 3)
            TextButton({ expanded = !expanded }) {
                Text(if (expanded) "收起" else "显示全部 ${disks.size} 个分区")
            }
    }
}
