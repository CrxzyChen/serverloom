package dev.serverloom.android

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect

internal const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
internal fun LocalNetworkAction() {
    if (Build.VERSION.SDK_INT < 37) return
    val context = LocalContext.current
    val permission = LOCAL_NETWORK_PERMISSION
    var granted by remember { mutableStateOf(false) }
    var declined by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        granted = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        onPauseOrDispose {}
    }
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
            granted = result
            declined = !result
        }
    if (granted) Note("局域网连接权限已授予", Good)
    else {
        Note("访问局域网内的 SSH 主机需要本地网络权限。")
        OutlinedButton({
            if (declined)
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        ("package:" + context.packageName).toUri(),
                    )
                )
            else request.launch(permission)
        }) {
            Text(if (declined) "前往应用权限设置" else "允许访问局域网")
        }
    }
}

@Composable
internal fun SettingsScreen(vm: LoomModel) {
    var limits by remember { mutableStateOf(false) }
    var licenses by remember { mutableStateOf(false) }
    var drafts by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    Top("设置", "NodeTern · " + BuildConfig.VERSION_NAME) {
        if (vm.secured()) GlassAction(vm::lock) { Icon(Icons.Outlined.Lock, "锁定应用") }
    }
    Column(
        Modifier.fillMaxSize().phoneVertical(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        PhoneAppearance()
        PanelBox {
            Section("服务器与安全")
            Note(
                "${vm.inventory.hosts.size} 台服务器 · ${vm.inventory.hosts.map{it.group}.filter{it.isNotBlank()}.distinct().size} 个分组"
            )
            Note(
                if (vm.secured()) "已启用系统解锁。锁屏或后台停留 1 分钟会断开连接并锁定台账。"
                else "系统未设置安全锁屏。建议先设置锁屏密码，再导入私钥。",
                if (vm.secured()) Muted else Warning,
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton({ vm.navigate(Page.Import) }) { Text("导入桌面连接包") }
                OutlinedButton(
                    { vm.navigate(Page.Export) },
                    enabled = vm.inventory.hosts.isNotEmpty(),
                ) {
                    Text("导出连接包")
                }
            }
            Note("设备密钥保存在 Android Keystore。卸载前请确认保留了原始连接包或可使用其他授权凭据。")
            if (Build.VERSION.SDK_INT >= 37) LocalNetworkAction()
            TextButton({ drafts = true }) { Text("管理文件草稿") }
        }
        PanelBox {
            Section("巡检与通知")
            Note("手动巡检标记本次超限。启用手机计划后可独立检查和通知，桌面转发仍可单独使用。")
            TextButton({ vm.navigate(Page.Patrol) }) { Text("管理手机定时巡检") }
            TextButton({ limits = true }) { Text("设置手动巡检阈值") }
            HorizontalDivider(color = Hair)
            TextButton({ vm.navigate(Page.Pair) }) {
                Text(if (vm.alerts.hasPair) "管理通知配对" else "配对桌面通知")
            }
            Note("保留后台提醒需要允许系统通知。未连接推送分发器时，定期补读可能延迟。")
        }
        PanelBox {
            Section("关于")
            OutlinedButton({ vm.navigate(Page.Updates) }) {
                Icon(Icons.Outlined.SystemUpdate, null)
                Spacer(Modifier.width(8.dp))
                Text("版本与更新")
            }
            Note(
                "NodeTern 巡燕 · Android ${BuildConfig.VERSION_NAME} · 构建 ${BuildConfig.VERSION_CODE} · 协议 1\n终端通过 SSH 账户操作远端。关闭会话不保证终止已提交的命令。"
            )
            Note(
                "Codex Mobile Runtime ${BuildConfig.CMR_VERSION}。模型需要联网。离开助手即停止当前任务。锁屏或进入后台 1 分钟会关闭普通登录会话。如已勾选「在此设备记住登录」，解锁后打开助手会自动恢复账号。"
            )
            Note("仅对话模式无法调用服务器工具。绑定主机后，每次读取或执行都需确认，回传结果前还需单独审阅。")
            TextButton({ vm.navigate(Page.Assistant) }) { Text("打开 Codex 助手") }
            TextButton({ licenses = true }) { Text("开源许可与依赖") }
        }
        Spacer(Modifier.height(10.dp))
    }
    if (limits) LimitsDialog(vm) { limits = false }
    if (drafts) DraftManager(vm.files.drafts.store) { drafts = false }
    if (licenses) {
        val text = remember {
            listOf("terminal-licenses.txt", "licenses.txt")
                .mapNotNull { name ->
                    runCatching {
                        ctx.assets.open("generated/$name").bufferedReader().use {
                            it.readText()
                        }
                    }
                        .getOrNull()
                }
                .joinToString("\n\n")
        }
        AlertDialog(
            onDismissRequest = { licenses = false },
            title = { Text("开源许可") },
            text = {
                PhoneList {
                    val rows = text.chunked(2000)
                    items(rows.size) { Note(rows[it]) }
                }
            },
            confirmButton = { TextButton({ licenses = false }) { Text("关闭") } },
        )
    }
}

@Composable
internal fun LimitsDialog(
    vm: LoomModel,
    limits: List<Metric> = vm.inventory.metrics,
    update: (List<Metric>) -> Unit = vm::setLimits,
    close: () -> Unit,
) {
    fun fields(metrics: List<Metric>) = metrics.flatMap {
        listOf(amount(it.high), amount(it.clear))
    }
    var values by remember { mutableStateOf(fields(limits)) }
    val parsed = limits.mapIndexed { i, m ->
        m.copy(
            high = values[i * 2].toDoubleOrNull() ?: Double.NaN,
            clear = values[i * 2 + 1].toDoubleOrNull() ?: Double.NaN,
        )
    }
    val valid = parsed.all { it.validate() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("本机资源阈值") },
        text = {
            Column(
                Modifier.phoneVertical(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Note("恢复值须小于告警值。手动巡检标记本次超限，手机计划分别保存自己的阈值。")
                limits.forEachIndexed { index, m ->
                    Section(m.label + " · " + m.unit)
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf("告警", "恢复").forEachIndexed { j, label ->
                            val pos = index * 2 + j
                            OutlinedTextField(
                                values[pos],
                                { next ->
                                    val s = next.replace(',', '.')
                                    if (s.matches(Regex("[0-9]{0,8}([.][0-9]{0,2})?")))
                                        values = values.toMutableList().also { it[pos] = s }
                                },
                                Modifier.weight(1f),
                                label = { Text(label) },
                                singleLine = true,
                                isError = !parsed[index].validate(),
                                keyboardOptions =
                                    KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            )
                        }
                    }
                }
                TextButton({ values = fields(defaults) }) { Text("恢复建议值") }
            }
        },
        confirmButton = {
            TextButton(
                {
                    update(parsed)
                    close()
                },
                enabled = valid && !vm.writing,
            ) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(close) { Text("取消") } },
    )
}
