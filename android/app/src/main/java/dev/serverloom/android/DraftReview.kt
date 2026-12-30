package dev.serverloom.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Treat log and terminal content as untrusted text. This handoff creates a
// new isolated draft only. No host bindings or server tools are inherited.
@Composable
internal fun DraftReview(
    vm: LoomModel,
    raw: String,
    source: String,
    attachTo: String? = null,
    close: () -> Unit,
) {
    val masked = remember(raw) { safeShare(raw) }
    var excerpt by
        remember(masked) {
            mutableStateOf(masked.take(10000).dropLastWhile { it.isHighSurrogate() })
        }
    val attach = attachTo != null
    val bytesUsed = vm.assistant.materials.sumOf { it.text.length } + excerpt.length
    AssistantSheet("核对诊断草稿", close) {
        Column(
            Modifier.weight(1f, fill = false).phoneVertical(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Note("本地隐藏了部分常见敏感字段。请删去仍可识别的地址、令牌和个人信息。", Warning)
            if (masked.length > 10000) Note("内容过长，草稿只取脱敏后的前 10000 字。可先筛选所需行。", Warning)
            OutlinedTextField(
                excerpt,
                { excerpt = it },
                Modifier.fillMaxWidth(),
                label = { Text(source) },
                minLines = 4,
                maxLines = 12,
                textStyle = LocalTextStyle.current.copy(fontFamily = Mono, fontSize = 13.sp),
            )
            Note(
                if (attach) "资料共 ${bytesUsed} / 30000 字 · 仅作为附件，仍需手动发送。"
                else "${excerpt.length} / 10000 字 · 仅对话模式。不会附加连接信息，进入助手后仍需手动发送。"
            )
        }
        Button(
            {
                if (attachTo != null) {
                    if (vm.assistant.chat.id != attachTo || !vm.interactive || !vm.assistant.attach(excerpt)) return@Button
                } else
                    vm.assistant.start(evidence = excerpt)
                close()
            },
            Modifier.fillMaxWidth(),
            enabled =
                excerpt.isNotBlank() &&
                    excerpt.length <= 10000 &&
                    (!attach || bytesUsed <= 30_000 && vm.assistant.materials.size < 8) &&
                    !vm.assistant.busy &&
                    !vm.assistant.streaming,
        ) {
            Text(if (attach) "加入当前草稿" else "生成仅对话草稿")
        }
    }
}
