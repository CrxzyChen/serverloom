package dev.serverloom.android

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.*
import mobilecore.Link
import org.json.JSONObject

internal data class ConnectionResult(
    val step: String,
    val label: String,
    val success: Boolean,
    val elapsed: Long,
)

// Never probe or accept a new host key. Test subsystems on the authenticated
// connection only. All channels are closed when the sheet is dismissed.
internal suspend fun connectionChecks(
    vm: LoomModel,
    h: Host,
    withPty: Boolean,
    stage: (String) -> Unit,
    report: (ConnectionResult) -> Unit,
) {
    fun verify() {
        check(vm.current(h) && vm.interactive && vm.page == Page.Overview && vm.target == h) {
            "连接已更改或页面已关闭"
        }
    }
    verify()
    stage("核验主机和 SSH 身份")
    val t = SystemClock.elapsedRealtime()
    val client =
        try {
            withTimeoutOrNull(18_000) { vm.connect(h) } ?: error("SSH 连接超时")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(
                ConnectionResult("SSH 身份", e.present(), false, SystemClock.elapsedRealtime() - t)
            )
            return
        }
    try {
        report(ConnectionResult("SSH 身份", "固定指纹与私钥认证通过", true, SystemClock.elapsedRealtime() - t))
        suspend fun test(name: String, call: suspend Link.() -> Pair<Boolean, String>) {
            verify()
            stage(name)
            val start = SystemClock.elapsedRealtime()
            val detail =
                try {
                    withTimeoutOrNull(20_000) { client.call() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false to e.present()
                }
            verify()
            report(
                ConnectionResult(
                    name,
                    detail?.second ?: "超时，已停止后续检查",
                    detail?.first == true,
                    SystemClock.elapsedRealtime() - start,
                )
            )
            check(detail != null) { "连接超时，请重新诊断" }
        }
        test("SFTP") {
            io { testSFTP() }
            true to "子系统和默认目录可用"
        }
        test("监控查询") {
            val status = Status.read(JSONObject(io { status() }))
            if (status.state == "ok") true to "采集器响应正常"
            else false to status.label(vm.inventory.metrics, nowSeconds())
        }
        if (withPty)
            test("交互终端") {
                io { openTerminal(80, 24) }
                true to "已分配 PTY 并启动 Shell"
            }
    } finally {
        client.close()
    }
}

@Composable
internal fun ConnectionChecks(vm: LoomModel, h: Host, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val results = remember(h) { mutableStateListOf<ConnectionResult>() }
    var phase by remember { mutableStateOf("") }
    var warning by remember { mutableStateOf("") }
    var withPty by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val busy = job?.isActive == true
    LifecycleStartEffect(h) {
        onStopOrDispose { job?.cancel() }
    }
    AssistantSheet("连接分项诊断", close) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(h.name)
            Note(h.address)
            Note("检查 SSH 认证、SFTP 默认目录和采集器响应。不会读取文件内容或修改采集配置。")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(withPty, { withPty = it }, enabled = !busy)
                Text("同时测试交互终端")
            }
            if (withPty) Note("会短暂打开 Shell，登录脚本可能运行。诊断不会发送键盘输入。", Warning)
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Note("正在检查 · $phase", Accent)
            }
            results.forEach { r ->
                HorizontalDivider(color = Hair)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.step, Modifier.weight(1f))
                    Note("${r.elapsed} ms")
                }
                Note(r.label, if (r.success) Good else Warning)
            }
            if (warning.isNotEmpty()) Note(warning, Warning)
        }
        Button(
            {
                if (busy) job?.cancel()
                else {
                    results.clear()
                    warning = ""
                    job = scope.launch {
                        try {
                            connectionChecks(vm, h, withPty, { phase = it }, { results.add(it) })
                        } catch (e: CancellationException) {
                            warning = "已停止诊断"
                            throw e
                        } catch (e: Exception) {
                            warning = e.present()
                        } finally {
                            job = null
                            phase = ""
                        }
                    }
                }
            },
            Modifier.fillMaxWidth(),
        ) {
            Text(if (busy) "停止诊断" else if (results.isEmpty()) "开始分项诊断" else "重新诊断")
        }
    }
}
