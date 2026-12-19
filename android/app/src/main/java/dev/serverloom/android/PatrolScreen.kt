package dev.serverloom.android

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay

@Composable
internal fun patrolClock(): Long {
    var now by remember { mutableLongStateOf(nowSeconds()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15000)
            now = nowSeconds()
        }
    }
    return now
}

private fun periodLabel(n: Int) =
    when {
        n == 1440 -> "每天"
        n >= 60 -> "${n/60} 小时"
        else -> "$n 分钟"
    }

@Composable
internal fun PatrolScreen(vm: LoomModel) {
    val a = vm.alerts
    val book = a.local
    val now = patrolClock()
    var editing by remember { mutableStateOf<PatrolPlan?>(null) }
    var removing by remember { mutableStateOf<PatrolPlan?>(null) }
    var creating by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it && notificationsAllowed(vm.app)
        }
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) {
        allowed = notificationsAllowed(vm.app)
        a.refresh()
        onPauseOrDispose {}
    }
    fun create() {
        creating = true
        editing = PatrolPlan(limits = vm.inventory.metrics)
    }
    Top("手机定时巡检", "${book.plans.count { it.enabled }} / ${book.plans.size} 项已启用", vm::back) {
        IconButton({ create() }, enabled = book.plans.size < 16 && !a.syncing) {
            Icon(Icons.Outlined.Add, "新建计划", tint = Accent)
        }
    }
    if (a.syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            PanelBox {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Symbol(Icons.Outlined.Schedule)
                    Column(Modifier.weight(1f)) {
                        Section("本机检查与通知")
                        Note("无需开启电脑或登录 Codex")
                    }
                }
                Note("Android 最短间隔 15 分钟。省电、休眠或网络限制可能推迟检查，计划启用后会尽快执行首次检查。")
                if (!allowed) {
                    Note("通知未开启。应用内仍会记录告警和恢复。", Warning)
                    OutlinedButton({
                        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
                            Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else
                            context.startActivity(
                                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    .putExtra(Settings.EXTRA_CHANNEL_ID, ALERT_CHANNEL)
                            )
                    }) {
                        Text("允许巡检通知")
                    }
                }
                if (Build.VERSION.SDK_INT >= 37) LocalNetworkAction()
                Button(
                    { create() },
                    Modifier.fillMaxWidth(),
                    enabled = book.plans.size < 16 && !a.syncing,
                ) {
                    Text("新建手机巡检计划")
                }
            }
        }
        items(book.plans, key = { it.id }) { p ->
            var expanded by remember { mutableStateOf(false) }
            PanelBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        p.name,
                        Modifier.weight(1f),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Label(if (p.enabled) "已启用" else "已暂停", if (p.enabled) Good else Muted)
                }
                Note("${p.targets.size} 台 · ${periodLabel(p.minutes)} · ${p.open} 项未恢复")
                if (p.pausedForChange) Note("连接已更改，请重新核对并授权。", Warning)
                if (p.timing.automatic > 0) Note("后台检查  ${p.timing.automatic.moment(true)}")
                else if (p.enabled) Note("等待首次后台检查")
                if (p.timing.manual > 0) Note("手动检查  ${p.timing.manual.moment(true)}")
                if (p.last > 0 && p.timing.manual == 0L && p.timing.automatic == 0L)
                    Note("先前检查  ${p.last.moment(true)} · 来源未记录")
                p.warning(maxOf(now, nowSeconds()))?.let { Note(it, Warning) }
                if (a.reviewing == p.id) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        {
                            creating = false
                            editing = p
                        },
                        enabled = !a.syncing,
                    ) {
                        Text(if (p.enabled) "编辑" else "核对并启用")
                    }
                    if (p.enabled) {
                        TextButton({ a.checkNow(p) }, enabled = a.reviewing == null && !a.syncing) {
                            Text("检查一次")
                        }
                        TextButton({ a.savePlan(p.copy(enabled = false)) }, enabled = !a.syncing) {
                            Text("暂停")
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton({ expanded = !expanded }) {
                        Icon(
                            if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            "计划详情",
                        )
                    }
                }
                if (expanded) {
                    HorizontalDivider(color = Hair)
                    if (p.timing.successful > 0)
                        Note("后台取得全部主机状态  ${p.timing.successful.moment(true)}")
                    p.targets.forEach { target ->
                        val status = p.observations[target.id]
                        Note(
                            (target.find(vm.inventory.hosts)?.name ?: "原连接已变化") +
                                "  ·  " +
                                if (status == null) "待检查"
                                else
                                    Status(status.state, "").labelForPlan() +
                                        " · ${status.rules.values.count{it.since>0}} 项未恢复"
                        )
                        if (status != null && status.automaticState.isNotEmpty() && p.timing.automatic > 0)
                            Note("上轮后台 · " + Status(status.automaticState, "").labelForPlan())
                        if (status != null && status.goodSample > 0)
                            Note("最近正常采样  ${status.goodSample.moment(true)}")
                    }
                    Note("告警 / 恢复")
                    p.limits.forEach { m ->
                        Note(m.label + "  " + m.display(m.high) + " / " + m.display(m.clear))
                    }
                    TextButton({ removing = p }, enabled = !a.syncing) { Text("移除计划", color = Bad) }
                }
            }
        }
        val active = book.mutes.filter { it.until > nowSeconds() }
        if (active.isNotEmpty())
            item {
                PanelBox {
                    Section("通知静音")
                    active.forEach { mute ->
                        val title = mute.target.find(vm.inventory.hosts)?.name ?: "原连接已变化"
                        Note(
                            title +
                                " · " +
                                (rules[mute.rule] ?: "全部规则") +
                                " · 至 " +
                                mute.until.moment(true)
                        )
                        TextButton({ a.mute(mute.target, mute.rule, 0) }) { Text("恢复通知") }
                    }
                }
            }
        item {
            Note("持续 2 次异常触发告警，连接查询连续失败 3 次告警，连续 2 次达到恢复条件后通知。重复采样不计数。手机与桌面独立判断，2 分钟内匹配的跨端提醒会合并，两条记录都保留。")
        }
    }
    editing?.let { plan -> PatrolEditor(vm, plan, creating) { editing = null } }
    removing?.let { plan ->
        Confirm("移除手机计划？", "停止检查「${plan.name}」，已有告警记录保留。", "移除", { removing = null }) {
            a.removePlan(plan)
            removing = null
        }
    }
}

private fun Status.labelForPlan() = if (state == "ok") "采集正常" else label(emptyList(), nowSeconds())

@Composable
private fun PatrolEditor(
    vm: LoomModel,
    original: PatrolPlan,
    creating: Boolean,
    close: () -> Unit,
) {
    val hosts = vm.inventory.hosts
    var draft by
        remember(original.id) {
            mutableStateOf(
                original.copy(
                    targets = original.targets.filter { it.find(hosts)?.unattended == true }
                )
            )
        }
    var consent by remember { mutableStateOf(false) }
    var limits by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val filtered = hosts.filter {
        query.isBlank() || it.name.contains(query, true) || it.group.contains(query, true)
    }
    fun change(update: PatrolPlan) {
        consent = false
        draft = update
    }
    AssistantSheet(if (creating) "新建手机计划" else "核对手机计划", close) {
        LazyColumn(
            Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                OutlinedTextField(
                    draft.name,
                    { change(draft.copy(name = it.take(48))) },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("计划名称") },
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    patrolIntervals.forEach { n ->
                        FilterChip(
                            draft.minutes == n,
                            { change(draft.copy(minutes = n)) },
                            { Text(periodLabel(n)) },
                        )
                    }
                }
                OutlinedButton({ limits = true }, Modifier.fillMaxWidth()) { Text("本计划告警和恢复阈值") }
                Note(
                    draft.limits.joinToString(" · ") {
                        it.label + " " + it.display(it.high) + "/" + it.display(it.clear)
                    }
                )
                if (
                    !creating &&
                        (draft.targets != original.targets || draft.limits != original.limits)
                )
                    Note("调整主机或阈值会重新累计，历史事件保留。", Warning)
            }
            item {
                Section("目标服务器  ${draft.targets.size} / 32")
                Note("仅可选择已固定指纹且无需口令的身份。手机不会替你保存私钥口令。")
                if (hosts.isEmpty()) Note("请先添加 SSH 连接并核验指纹。", Warning)
                if (hosts.size > 4)
                    OutlinedTextField(
                        query,
                        { query = it.take(80) },
                        Modifier.fillMaxWidth(),
                        label = { Text("搜索名称或分组") },
                        singleLine = true,
                    )
            }
            items(filtered, key = { it.id }) { h ->
                val ref = h.binding()
                val selected = ref in draft.targets
                val can = h.unattended && (selected || draft.targets.size < 32)
                Row(
                    Modifier.fillMaxWidth()
                        .background(Raised, RoundedCornerShape(12.dp))
                        .clickable(can) {
                            change(
                                draft.copy(
                                    targets =
                                        if (selected) draft.targets - ref else draft.targets + ref
                                )
                            )
                        }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(selected, null, enabled = can)
                    Column(Modifier.weight(1f)) {
                        Text(h.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Note(h.missing ?: if (h.encrypted) "私钥需要口令" else h.address)
                    }
                }
            }
            item {
                Note("授权后，即使锁屏或离开应用，系统也可使用所选 SSH 身份查询采集器。仅执行固定监控查询。更改连接会暂停相关计划。", Warning)
                Row(
                    Modifier.fillMaxWidth().clickable { consent = !consent },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(consent, { consent = it })
                    Text("允许后台只读巡检所选主机", fontSize = 14.sp)
                }
            }
        }
        Button(
            {
                vm.alerts.savePlan(draft.copy(enabled = true, name = draft.name.trim()), creating)
                close()
            },
            Modifier.fillMaxWidth(),
            enabled =
                consent &&
                    draft.name.isNotBlank() &&
                    draft.authorized(vm.inventory) != null &&
                    !vm.writing &&
                    !vm.alerts.syncing,
        ) {
            Text("保存并启用")
        }
    }
    if (limits)
        LimitsDialog(vm, draft.limits, { change(draft.copy(limits = it)) }) { limits = false }
}
