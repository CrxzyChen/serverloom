package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ChangeDialog(manager: RemoteFiles, edit: FileChange) {
    var review by remember { mutableStateOf(false) }
    var abandon by remember { mutableStateOf(false) }
    var recover by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf(false) }
    var needle by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var previous by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf("") }
    val problem = edit.issue()
    val replace = edit.kind == FileAction.Edit
    if (recover) {
        DraftManager(
            manager.drafts.store,
            edit,
            { draft ->
                previous = null
                result = ""
                manager.restoreDraft(edit, draft)
                recover = false
            },
        ) {
            recover = false
        }
        return
    }
    val dismiss = {
        when {
            review -> review = false
            manager.drafts.saved -> manager.revise(null)
            edit.editing && edit.content != edit.before -> abandon = true
            else -> manager.revise(null)
        }
    }
    AssistantSheet(if (review) "确认远端变更" else edit.kind.title, dismiss) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Section(manager.host?.name.orEmpty())
            Note(manager.host?.address.orEmpty())
            if (manager.message.isNotBlank()) Note(manager.message, Warning)
            manager.pendingWrite?.let { row ->
                Note("上次写入尚未核实。请先核对，避免重复操作。", Warning)
                OutlinedButton({ manager.inspectReceipt(row) }) { Text("只读核对上次写入") }
                manager.reviewed?.takeIf { it.first == row }?.let { ReceiptStatus(row, it.second) }
            }
            if (review) {
                Label(edit.kind.title, if (replace) Warning else Accent)
                if (edit.kind == FileAction.Rename) Note("原路径\n" + edit.original!!.path(edit.dir))
                SelectionContainer { Text(edit.target, fontFamily = Mono, fontSize = 15.sp) }
                if (edit.editing) {
                    if (replace) {
                        Note(
                            "将以新文件替换原路径，在同目录保留 .bak 硬链接备份。会核对原文、权限、属主和属组。ACL、扩展属性及其他硬链接不会转移。编辑时请避免他人同时写入。",
                            Warning,
                        )
                    }
                    ChangeReview(edit)
                }
                if (edit.kind == FileAction.Upload) {
                    Note("来源  ${edit.sourceName}")
                    Note(
                        if (edit.sourceSize >= 0) edit.sourceSize.sizeLabel()
                        else "大小未知，超过 256 MiB 会中断"
                    )
                }
                if (!replace) Note("同名目标将停止操作。请保持应用在前台。上传中断可能留下 .part 暂存文件。")
            } else {
                Note(edit.dir, Accent)
                if (!replace) {
                    if (edit.kind == FileAction.Rename) Note("原名称  ${edit.original?.name}")
                    OutlinedTextField(
                        edit.name,
                        { manager.revise(edit.copy(name = it.take(255))) },
                        Modifier.fillMaxWidth(),
                        label = { Text(if (edit.kind == FileAction.Rename) "新名称" else "名称") },
                        singleLine = true,
                    )
                } else Note(edit.name)
                if (edit.editing) {
                    OutlinedTextField(
                        edit.content,
                        {
                            previous = null
                            result = ""
                            manager.revise(edit.copy(content = it))
                        },
                        Modifier.fillMaxWidth(),
                        minLines = 6,
                        maxLines = 14,
                        label = { Text("UTF-8 文本") },
                        textStyle =
                            LocalTextStyle.current.copy(fontFamily = Mono, fontSize = 14.sp),
                    )
                    Note(
                        "${edit.bytes.sizeLabel()} / 256 KiB · ${edit.content.count{it=='\n'}+1} 行"
                    )
                    DraftControls(manager, edit) { recover = true }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ replacing = !replacing }) {
                            Text(if (replacing) "收起替换" else "查找替换")
                        }
                        previous?.let { old ->
                            TextButton({
                                manager.revise(edit.copy(content = old))
                                previous = null
                                result = ""
                            }) {
                                Text("撤销替换")
                            }
                        }
                    }
                    if (replacing) {
                        OutlinedTextField(
                            needle,
                            {
                                needle = it.take(256)
                                result = ""
                            },
                            Modifier.fillMaxWidth(),
                            label = { Text("查找文本") },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            replacement,
                            {
                                replacement = it.take(1024)
                                result = ""
                            },
                            Modifier.fillMaxWidth(),
                            label = { Text("替换为") },
                            singleLine = true,
                        )
                        val hits =
                            remember(needle, edit.content) {
                                if (needle.isEmpty()) 0
                                else {
                                    var count = 0
                                    var pos = edit.content.indexOf(needle)
                                    while (pos >= 0) {
                                        count++
                                        pos = edit.content.indexOf(needle, pos + needle.length)
                                    }
                                    count
                                }
                            }
                        Note("区分大小写 · $hits 处匹配。替换仅修改草稿。")
                        OutlinedButton(
                            {
                                val after = replaceLiteral(edit.content, needle, replacement)
                                if (after == null) result = "替换后超过 256 KiB，未修改"
                                else {
                                    previous = edit.content
                                    manager.revise(edit.copy(content = after))
                                    result = "已替换 $hits 处"
                                }
                            },
                            enabled = hits > 0 && needle != replacement,
                        ) {
                            Text("全部替换")
                        }
                        if (result.isNotEmpty()) Note(result, Accent)
                    }
                    if (replace)
                        TextButton({
                            manager.revise(
                                edit.copy(
                                    kind = FileAction.Create,
                                    original = null,
                                    before = "",
                                    name = edit.name + ".new",
                                )
                            )
                        }) {
                            Text("改为另存新文件")
                        }
                }
                if (problem != null && edit.name.isNotEmpty()) Note(problem, Warning)
                if (edit.kind == FileAction.Upload) Note("上传后会回读文件核对 SHA-256，需额外下载等量数据。")
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(dismiss) { Text(if (review) "返回修改" else "取消") }
            Spacer(Modifier.weight(1f))
            Button(
                { if (review) manager.commit(edit) else review = true },
                    enabled = problem == null && manager.canSubmit,
            ) {
                Text(if (!review) "核对变更" else if (replace) "备份并替换" else "确认" + edit.kind.title)
            }
        }
    }
    if (abandon) {
        val local = manager.drafts.enabled
        Confirm(
            if (local) "关闭编辑器？" else "放弃草稿？",
            if (local) "仅已完成加密的副本可以恢复。若要保留最新改动，请等到显示「本机已加密」再关闭。" else "尚未写入远端。",
            if (local) "仍然关闭" else "放弃",
            { abandon = false },
        ) {
            manager.revise(null)
        }
    }
}
