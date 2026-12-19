package dev.serverloom.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ServiceWatchPanel(vm: LoomModel, row: FollowState, now: Long, batch: String) {
    val follows = vm.services.follows
    val entry = row.entry
    val monitor = entry.watch
    val available = !follows.running && !follows.saving && follows.ready
    var confirming by remember(entry.uid) { mutableStateOf(false) }
    var all by remember(entry.uid) { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(notificationsAllowed(vm.app)) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it && notificationsAllowed(vm.app)
    }
    LaunchedEffect(now, monitor?.notify) {
        allowed = notificationsAllowed(vm.app)
    }
    fun choose(mode: MonitorMode) {
        confirming = false
        follows.configure(entry, mode)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Outlined.Notifications, null, tint = Accent, modifier = Modifier.size(18.dp))
        Text("后台监控", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        if (monitor?.enabled == true) {
            TextButton({ choose(if (monitor.notify) MonitorMode.Silent else MonitorMode.Notify) },
                enabled = available) { Text(if (monitor.notify) "仅记录" else "开启通知") }
            TextButton({ choose(MonitorMode.Pause) }, enabled = available) { Text("暂停监控") }
        } else TextButton({ confirming = true }, enabled = available && row.host.unattended) {
            Text(if (monitor == null) "开启监控" else "继续监控")
        }
    }
    if (!row.host.unattended) Note("此连接需要交互解锁或未配置完整，无法后台监控。", Warning)
    if (monitor != null) {
        if (monitor.since > 0) Note("${monitor.since.moment(true)} 起未恢复", Bad)
        if (!monitor.enabled) Note("已暂停，保留原监控记录。")
        else {
            Note("约每 15 分钟 · " + when {
                !monitor.notify -> "仅记录"
                !allowed -> "系统未允许通知"
                else -> "通知已开启"
            })
            if (monitor.notify && !allowed) {
                Note("系统通知已关闭，检查结果仍会保存。", Warning)
                TextButton({
                    if (Build.VERSION.SDK_INT >= 33 &&
                        vm.app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        request.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else runCatching {
                        vm.app.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, vm.app.packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Text("允许系统通知") }
            }
        }
        if (monitor.checkedAt > 0)
            Note("上次尝试 · ${monitor.checkedAt.moment(true)} · ${monitor.status}")
        if (monitor.enabled) {
            val last = monitor.checkedAt.takeIf { it >= monitor.startedAt } ?: monitor.startedAt
            when {
                now - last !in -5L..SERVICE_LATE -> Note("后台检查已延迟，请核对网络、时间和省电设置。", Warning)
                monitor.checkedAt == 0L -> Note("等待首次后台检查")
                monitor.pendingAt > 0 -> Note(if (monitor.since > 0) "恢复待确认 1/2" else "异常待确认 1/2", Warning)
                monitor.since > 0 && monitor.requiresHealth -> Note("需两次健康检查通过，单独显示运行中不会确认恢复。")
            }
        }
        ServiceContinuity(vm, row, now, batch, available)
        val events = monitor.events
        for (e in if (all || batch.isNotEmpty()) events else events.take(3)) {
            HorizontalDivider(color = Hair)
            if (e.batch == batch && batch.isNotEmpty()) Note("本次通知", Accent)
            Text((if (e.recovery) "服务恢复" else "服务异常") + " · " + e.status,
                color = if (e.recovery) Good else Bad, fontSize = 14.sp)
            val result = watchReceipt(e.delivery)
            Note("${e.at.moment(true)} · $result")
            if (e.stageAt > 0) Note("标为${serviceStages[e.stage]} · ${e.stageAt.moment(true)}")
            if (e.recovery) Note("对应 ${e.since.moment(true)} 的异常")
        }
        if (events.size > 3 && batch.isEmpty()) TextButton({ all = !all }) {
            Text(if (all) "收起监控记录" else "查看全部 ${events.size} 条监控记录")
        }
    }
    HorizontalDivider(color = Hair)
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("开启后台监控") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${row.host.name} · ${entry.kind.title} · ${entry.name}", fontWeight = FontWeight.Medium)
                Text("允许手机在应用关闭或锁定时使用此连接，通过 SSH 只读查询该来源。约每 15 分钟一次，系统省电策略可能延迟执行。")
                Text("连续两次明确异常或恢复才确认。长时间没有有效读数时单独提醒。监控记录仅在本机保存，通知只显示数量。")
                if (!allowed) Note("系统通知当前关闭。可在开启监控后允许通知。", Warning)
            }
        },
        confirmButton = { TextButton({ choose(MonitorMode.Notify) }, enabled = available) { Text("监控并通知") } },
        dismissButton = {
            TextButton({ confirming = false }) { Text("取消") }
            TextButton({ choose(MonitorMode.Silent) }, enabled = available) { Text("仅记录") }
        },
    )
}
