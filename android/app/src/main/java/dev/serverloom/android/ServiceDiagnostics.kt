package dev.serverloom.android

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class BackgroundCheck(
    val jobs: List<WorkInfo.State>?, val online: Boolean?, val notifications: Boolean?,
    val saving: Boolean?, val restricted: Boolean?, val optimized: Boolean?,
)

private fun localCheck(ctx: Context): BackgroundCheck {
    val power = ctx.getSystemService(PowerManager::class.java)
    val jobs = runCatching {
        WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(SERVICE_WORK).get(3, TimeUnit.SECONDS)
            .map { it.state }.filterNot { it.isFinished }
    }.getOrNull()
    return BackgroundCheck(jobs, serviceNetwork(ctx), runCatching { notificationsAllowed(ctx) }.getOrNull(),
        runCatching { power.isPowerSaveMode }.getOrNull(),
        runCatching { ctx.getSystemService(ActivityManager::class.java).isBackgroundRestricted }.getOrNull(),
        runCatching { !power.isIgnoringBatteryOptimizations(ctx.packageName) }.getOrNull())
}

@Composable
private fun SettingLine(title: String, value: Boolean?, yes: String, no: String, caution: Boolean?) {
    val status = when (value) { true -> yes; false -> no; null -> "无法读取" }
    Note("$title · $status", if (caution != null && value == caution) Warning else Muted)
}

@Composable
internal fun ServiceDiagnostics(vm: LoomModel, now: Long, close: () -> Unit) {
    val book = vm.services.follows.book
    val active = book.activeWatches.mapNotNull { it.watch }
    val counts = book.healthCounts(now)
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<BackgroundCheck?>(null) }
    LifecycleResumeEffect(Unit) {
        retry++
        onPauseOrDispose {}
    }
    LaunchedEffect(retry, active.size, now / 30) {
        data = withContext(Dispatchers.IO) { localCheck(vm.app) }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("后台诊断") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("本机服务监控 · 全部分组", fontWeight = FontWeight.Medium, fontSize = 15.sp)
                Note("监控中 ${active.size} 项 · 延迟 ${counts["late"]} 项 · 检查中断 ${counts["interrupted"]} 项")
                if (active.isNotEmpty()) {
                    Note("最近一次尝试 · " + active.maxOf { it.checkedAt }.moment(true))
                    Note("最近有效读数 · " + active.maxOf { it.validAt }.moment(true))
                    val oldest = active.minOf { it.anchor }
                    Note("最久未更新 · ${(now - oldest).coerceAtLeast(0) / 60} 分钟（从启用或最近有效读数算起）")
                    if (active.any { it.interrupted(now) })
                        Note("长时间没有有效读数。请按“检查中断”筛选，核对主机网络、连接和读取权限。", Warning)
                    else if (active.any { it.category(now) == "late" })
                        Note("检查已经延迟，请核对本机时间、后台权限和省电设置。", Warning)
                }
                HorizontalDivider(color = Hair)
                val check = data
                if (check == null) Note("正在读取系统设置…")
                else {
                    val jobs = check.jobs
                    val state = when {
                        jobs == null -> "无法读取"
                        jobs.isEmpty() && active.isNotEmpty() -> "未发现任务，请核对监控设置"
                        jobs.isEmpty() -> "未启用"
                        jobs.size > 1 -> "检测到多项任务，请重新核对"
                        jobs.single() == WorkInfo.State.RUNNING -> "检查中"
                        jobs.single() == WorkInfo.State.ENQUEUED -> "等待系统调度"
                        else -> "暂未就绪"
                    }
                    Text("WorkManager · $state", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    SettingLine("默认网络", check.online, "已连接", "离线", false)
                    if (Build.VERSION.SDK_INT >= 37) {
                        val lan = vm.app.checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED
                        SettingLine("局域网权限", lan, "已授予", "未授予，可能影响内网主机", false)
                    }
                    SettingLine("通知权限及类别", check.notifications, "已允许", "已关闭", false)
                    SettingLine("系统省电模式", check.saving, "已开启", "未开启", true)
                    SettingLine("应用后台限制", check.restricted, "受限制", "未发现限制", true)
                    SettingLine("电池优化", check.optimized, "已启用", "已豁免", null)
                }
                Note("约每 15 分钟检查一次，系统可能延迟。超过 20 分钟没有尝试会标记延迟，超过 30 分 10 秒没有有效读数会标记中断。中断和静默可能与其他状态重叠。")
                Note("只读取本机设置，网络状态不能证明主机可达。刷新诊断不会发起 SSH 连接。")
                if (failed) Note("无法打开应用设置，请在系统设置中查看。", Warning)
                TextButton({
                    failed = runCatching {
                        vm.app.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", vm.app.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.isFailure
                }) { Text("应用设置") }
            }
        },
        confirmButton = { TextButton(close) { Text("关闭诊断") } },
        dismissButton = { TextButton({ data = null; retry++ }) { Text("刷新诊断") } },
    )
}
