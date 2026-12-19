package dev.serverloom.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val comparison = mapOf(
    "matches" to "与预期一致", "original" to "与原文一致", "absent" to "未找到",
    "unsafe" to "非常规文件或过大", "different" to "不一致", "unknown" to "无法确认",
)

@Composable
internal fun ReceiptStatus(row: FileReceipt, review: WriteReview) {
    if (row.download != null) {
        Note("远端版本和长度相符。续传前还会核对本机原文档。", Good)
        return
    }
    val summary = when {
        row.recycle && review.restorable -> "回收文件版本相符，原路径空闲"
        row.recycle && review.target == "matches" && review.recycled == "absent" -> "文件在原路径"
        row.recycle -> "回收状态不明，禁止覆盖"
        review.target == "matches" -> "目标内容一致，请勿重复写入"
        review.target == "original" -> "目标仍为原文"
        review.resumable(row) -> "找到暂存文件，可选择原文件核对并续传"
        else -> "未能确认提交，请核对路径和内容"
    }
    Note(summary, if (review.target == "matches" || review.restorable) Good else Warning)
    val labels = if (row.recycle) listOf("原路径" to review.target, "回收文件" to review.recycled)
        else listOf("目标" to review.target, "暂存" to review.part, "备份" to review.backup)
    Note(labels.filter { it.second.isNotBlank() }.joinToString(" · ") {
        it.first + " " + (comparison[it.second] ?: "无法确认")
    })
}

@Composable
internal fun FileRecoveryScreen(manager: RemoteFiles, close: () -> Unit) {
    var restore by remember { mutableStateOf<FileReceipt?>(null) }
    var forget by remember { mutableStateOf<FileReceipt?>(null) }
    var resume by remember { mutableStateOf<FileReceipt?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), manager::resumeUpload)
    val partial = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), manager::resumeDownload)
    val transferring = Transfers.status?.let { it.active && it.target == manager.host?.binding() } == true
    val busy = manager.busy || transferring
    AssistantSheet("核对与回收", close) {
        Note(manager.host?.name.orEmpty() + " · 仅显示当前连接的记录")
        Note("核对只会读取远端。文件按 SHA-256 比对，回收文件核对版本。不会自动重试或清理。")
        if (manager.message.isNotBlank()) Note(manager.message, if (manager.message.startsWith("已")) Good else Warning)
        if (transferring) Note("正在传输，请等当前批次结束后再核对。")
        if (manager.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(manager::cancel) { Text("取消操作") }
        }
        if (manager.receipts.isEmpty()) Note("暂无待核对或可恢复的记录。")
        LazyColumn(Modifier.weight(1f, false)) {
            items(manager.receipts, key = { it.token }) { row ->
                val result = manager.reviewed?.takeIf { it.first == row }?.second
                HorizontalDivider(color = Hair)
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label(when {
                        row.recycle -> "回收文件"
                        row.download != null -> "下载中断"
                        else -> "待核对"
                    }, if (row.recycle) Muted else Warning)
                    SelectionContainer { Text(row.target, fontFamily = Mono, fontSize = 14.sp) }
                    Note(row.at.moment(true) + " · " + row.size.sizeLabel())
                    if (row.download != null) Note("上次保存进度 · " + row.download.received.sizeLabel())
                    else SelectionContainer { Note(row.hidden + if (row.before.isNotBlank()) "\n" + row.backup else "") }
                    if (result != null) ReceiptStatus(row, result)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ manager.inspectReceipt(row) }, enabled = !busy) { Text("只读核对") }
                        if (result?.restorable == true && row.recycle)
                            TextButton({ restore = row }, enabled = !busy) { Text("恢复原路径") }
                        if (result?.resumable(row) == true)
                            TextButton({ resume = row }, enabled = !busy) { Text("续传 " + result.partSize.sizeLabel()) }
                        if (result != null && row.download != null)
                            TextButton({ resume = row }, enabled = !busy) { Text("继续下载") }
                        TextButton({ forget = row }, enabled = !busy) { Text("移除记录", color = Muted) }
                    }
                }
            }
        }
    }
    restore?.let { row ->
        Confirm("恢复回收文件？", "将在 ${manager.host?.name} 恢复到\n${row.target}\n同名文件或版本变化会停止操作。",
            "恢复", { restore = null }) {
            restore = null
            manager.restore(row)
        }
    }
    resume?.let { row ->
        if (row.download != null) Confirm("继续下载到原文档？", "${manager.host?.name}\n${row.target}\n请选择上次未完成的原文档。核对通过后只会追加剩余内容，请保持应用在前台。",
            "选择原文档", { resume = null }) {
            resume = null
            manager.beginDownloadResume(row)
            partial.launch(arrayOf("*/*"))
        } else Confirm("从暂存位置续传？", "在 ${manager.host?.name} 继续上传到\n${row.target}\n请选择原文件。核对完整来源和暂存前缀后才续传，同名目标不覆盖。",
            "选择原文件", { resume = null }) {
            resume = null
            manager.beginResume(row)
            pick.launch(arrayOf("*/*"))
        }
    }
    forget?.let { row ->
        Confirm("仅移除本机记录？", "${row.target}\n远端文件和暂存内容仍保留。移除后将失去本记录的核对、恢复或续传入口。",
            "移除记录", { forget = null }) {
            forget = null
            manager.forgetReceipt(row)
        }
    }
}
