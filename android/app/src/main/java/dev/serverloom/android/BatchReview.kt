package dev.serverloom.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BatchReview(manager: RemoteFiles, plan: TransferPlan) {
    AssistantSheet(if (plan.download) "核对下载清单" else "核对上传清单", manager::cancelPlan) {
        Section(manager.host?.name.orEmpty() + " · " + manager.host?.address.orEmpty())
        Note(if (plan.download) "从 ${plan.dir} 下载到本机「${plan.destinationName}」"
            else "上传到 ${plan.dir}")
        Note("${plan.items.count { !it.directory }} 个文件 · ${plan.items.count { it.directory }} 个目录 · ${plan.size.sizeLabel()}", Accent)
        LazyColumn(Modifier.weight(1f, false)) {
            items(plan.items, key = { it.relative }) { item ->
                HorizontalDivider(color = Hair)
                Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.relative, Modifier.weight(1f))
                    Note(if (item.directory) "目录" else item.bytes.sizeLabel())
                }
            }
        }
        Note("确认后允许本批次在后台和锁屏时继续传输。遇到同名或失败即停止，保留已完成项。可在文件页或系统通知中停止。", Warning)
        Note(if (plan.download) "中断时本机可能留下不完整文件，请到「核对与回收」核对后续传。"
            else "上传会回读核对内容，中断后可到「核对与回收」检查暂存文件。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(manager::cancelPlan) { Text("取消") }
            Button({ manager.submitPlan(plan) }, enabled = Transfers.status?.active != true) {
                Text(if (plan.download) "确认后台下载" else "确认后台上传")
            }
        }
    }
}

@Composable
internal fun BatchProgress(status: TransferStatus) {
    var dismissed by remember(status.id) { mutableStateOf(false) }
    if (dismissed) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Note("批量传输 · ${status.completed} / ${status.count} 项",
                if (status.active) Accent else if (status.completed == status.count) Good else Warning)
            if (status.current.isNotEmpty()) Note(status.current)
            if (status.active) {
                if (status.size > 0) Note("${status.transferred.sizeLabel()} / ${status.size.sizeLabel()}")
                LinearProgressIndicator({
                    if (status.size == 0L) status.completed.toFloat() / status.count
                    else status.transferred.toFloat() / status.size
                }, Modifier.fillMaxWidth())
            } else Note(status.note)
        }
        if (status.active) TextButton({ Transfers.stop(status.id) }) { Text("停止传输") }
        else TextButton({ dismissed = true }) { Text("收起") }
    }
}
