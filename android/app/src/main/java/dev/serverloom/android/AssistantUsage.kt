package dev.serverloom.android

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal data class QuotaWindow(val percent: Int, val minutes: Long?, val reset: Long?)
internal data class UsageReading(val text: String, val nextReset: Long? = null)

internal data class PlanQuota(
    val primary: QuotaWindow? = null,
    val secondary: QuotaWindow? = null,
    val allowed: Boolean? = null,
    val unavailable: Boolean = false,
) {
    fun display(at: Long, zone: ZoneId = ZoneId.systemDefault()): UsageReading {
        if (unavailable) return UsageReading("暂时无法读取套餐余量，请稍后刷新。")
        val lines = mutableListOf<String>()
        if (primary == null && secondary == null) lines += "当前套餐暂未提供余量。"
        var next: Long? = null
        var expired = false
        fun append(label: String, window: QuotaWindow?) {
            if (window == null) return
            val minutes = window.minutes
            val name = when {
                minutes == null || minutes <= 0L -> label
                minutes % 1440L == 0L -> "$label · ${minutes / 1440} 天"
                minutes % 60L == 0L -> "$label · ${minutes / 60} 小时"
                else -> "$label · $minutes 分钟"
            }
            val reset = window.reset
            if (reset != null && reset <= at) {
                expired = true
                lines += "$name · 已到重置时间，请刷新。"
                return
            }
            lines += "$name · 剩余 ${window.percent}%"
            if (reset != null) {
                next = minOf(next ?: reset, reset)
                val local = Instant.ofEpochMilli(reset).atZone(zone)
                lines += "重置时间 " + local.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA))
            }
        }
        append("主额度", primary)
        append("附加额度", secondary)
        if (allowed == false && !expired) lines += "服务暂不允许使用套餐内额度。"
        return UsageReading(lines.joinToString("\n"), next)
    }
}

// A reading belongs to one open account panel. Leaving the foreground discards it, including
// an in-flight result. No rememberSaveable, background refresh, model context or audit entry.
@Composable
internal fun AssistantUsage(
    chatGpt: Boolean,
    completed: Boolean,
    quota: suspend () -> PlanQuota?,
    recordBytes: suspend () -> Long?,
) {
    var visible by remember { mutableStateOf(false) }
    var visit by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visible = true
        onPauseOrDispose {
            visible = false
            visit++
        }
    }
    if (!visible) return
    key(visit) {
        if (chatGpt) {
            UsageQuery("查询 ChatGPT 套餐余量", "刷新套餐余量", quota) { sample ->
                sample.display(System.currentTimeMillis())
            }
        }
        if (completed) {
            UsageQuery("查看上一轮运行占用", "重新查看运行占用", recordBytes) { bytes ->
                UsageReading("上一轮本机运行记录约 ${bytes.sizeLabel()}，不含共享索引、对话库及操作记录。")
            }
        }
    }
}

@Composable
private fun <T : Any> UsageQuery(
    label: String,
    refresh: String,
    read: suspend () -> T?,
    display: (T) -> UsageReading,
) {
    var request by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    OutlinedButton(
        onClick = { message = ""; loading = true; request++ },
        modifier = Modifier.fillMaxWidth(),
        enabled = !loading,
    ) {
        Text(if (loading) "正在查询…" else if (request == 0) label else refresh)
    }
    if (message.isNotEmpty()) Note(message)
    if (request == 0) return
    LaunchedEffect(request) {
        val sample = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        loading = false
        if (sample == null) {
            message = "暂时无法读取，请稍后重试。"
            return@LaunchedEffect
        }
        // Recompute only the display at expiry. Only the button above starts another read.
        while (true) {
            val result = display(sample)
            message = result.text
            val next = result.nextReset ?: break
            delay((next - System.currentTimeMillis()).coerceAtLeast(1L))
        }
    }
}
