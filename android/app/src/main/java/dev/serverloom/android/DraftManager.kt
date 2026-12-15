package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

@Composable
internal fun DraftControls(manager: RemoteFiles, edit: FileChange, recover: () -> Unit) {
    val session = manager.drafts
    var stop by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).toggleable(value = session.enabled, role = Role.Checkbox) {
                if (session.enabled) stop = true else manager.enableDraft(edit)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(session.enabled, null, Modifier.padding(end = 10.dp))
            Text("本机加密草稿", fontSize = 14.sp, modifier = Modifier.padding(vertical = 12.dp))
        }
        if (!session.enabled)
            TextButton(recover, enabled = edit.content == edit.before) { Text("恢复草稿") }
    }
    if (session.note.isNotEmpty())
        Note(
            session.note,
            when {
                session.saved -> Good
                session.note.contains("未") -> Warning
                else -> Muted
            },
        )
    if (!session.enabled) Note("勾选后才在手机上保留修改。未保存的编辑会在锁屏后关闭。")
    if (stop)
        Confirm("停止保留本机草稿？", "移除此编辑器的加密副本，编辑区和远端文件保持不变。", "停止并移除", { stop = false }) {
            stop = false
            session.disable()
        }
}

@Composable
internal fun DraftManager(
    store: DraftStore,
    edit: FileChange? = null,
    recover: ((LocalDraft) -> Unit)? = null,
    close: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<LocalDraft>?>(null) }
    var selected by remember { mutableStateOf<LocalDraft?>(null) }
    var error by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var check by remember { mutableIntStateOf(0) }
    LaunchedEffect(check) {
        try {
            rows = store.list().filter { edit == null || it.matches(edit) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "暂时无法读取加密草稿，本机记录已保留"
        }
    }
    val item = selected
    val back: () -> Unit = {
        if (!busy) {
            if (item == null) close()
            else {
                selected = null
                copied = false
                error = ""
            }
        }
    }
    AssistantSheet(if (edit == null) "本机文件草稿" else "恢复草稿", back) {
        if (error.isNotBlank()) {
            Note(error, Warning)
            TextButton({
                error = ""
                selected = null
                rows = null
                check++
            }) {
                Text("重试")
            }
        }
        if (item == null) {
            Note(
                if (edit == null) "仅保存在此手机，最多 32 份、合计 2 MiB。请回到原连接和文件恢复。移除不影响远端。"
                else "仅列出原连接与路径匹配的加密草稿。载入只会修改编辑区。"
            )
            val records = rows
            when {
                records == null && error.isBlank() ->
                    CircularProgressIndicator(Modifier.size(24.dp))
                records == null -> Unit
                records.isEmpty() -> Note(if (edit == null) "还没有本机文件草稿" else "没有匹配的本机草稿")
                else ->
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f, false),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(records, key = { it.id }) { row ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .background(Raised, MaterialTheme.shapes.medium)
                                    .clickable { selected = row }
                                    .padding(13.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(row.name, color = Ink, fontSize = 15.sp)
                                Note(row.label + " · " + row.dir)
                                Note(
                                    row.at.moment(true) + " · " + row.size.toLong().sizeLabel(),
                                    Accent,
                                )
                            }
                        }
                    }
            }
        } else {
            val match = remember(edit, item) { edit?.let { item.compare(it) } }
            Column(
                Modifier.fillMaxWidth().weight(1f, false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Note(item.label + " · " + item.at.moment(true))
                SelectionContainer {
                    Text(item.path, color = Accent, fontFamily = Mono, fontSize = 14.sp)
                }
                when (match) {
                    DraftMatch.Changed -> Note("原文或文件版本已变化。为避免覆盖，只能载入为新文件，原草稿保留。", Warning)
                    DraftMatch.Applied -> Note("打开的文件与草稿相同，无需再次写入。", Good)
                    DraftMatch.Restore ->
                        Note(
                            if (edit?.kind == FileAction.Edit) "原文与版本相符，保存时会再次核对。"
                            else "将恢复到新建文本编辑区，不覆盖已存在的文件。",
                            Good,
                        )
                    else -> Unit
                }
                Note("草稿内容 · " + item.size.toLong().sizeLabel())
                SelectionContainer {
                    Text(
                        item.body.take(8000).ifEmpty { "〔空文件〕" },
                        fontFamily = Mono,
                        fontSize = 14.sp,
                    )
                }
                if (item.body.length > 8000) Note("仅预览开头 8,000 字符。复制或载入会使用完整草稿。", Warning)
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(back, enabled = !busy) { Text("返回") }
                TextButton(
                    {
                        runCatching { copyText(ctx, item.body) }
                            .onSuccess { copied = true }
                            .onFailure { error = "未能复制完整草稿" }
                    },
                    enabled = item.body.isNotEmpty() && !busy,
                ) {
                    Text(if (copied) "已复制" else "复制草稿")
                }
                if (edit == null)
                    TextButton({ confirm = true }, enabled = !busy) { Text("移除", color = Warning) }
                else if (
                    recover != null && match in setOf(DraftMatch.Restore, DraftMatch.Changed)
                ) {
                    Button({ recover(item) }) {
                        Text(if (match == DraftMatch.Restore) "载入本机草稿" else "载入为新文件")
                    }
                }
            }
        }
    }
    if (confirm && item != null)
        Confirm(
            "移除此草稿？",
            "${item.label}\n${item.path}\n仅移除本机加密副本，此操作无法撤销。",
            "确认移除",
            { confirm = false },
        ) {
            confirm = false
            busy = true
            scope.launch {
                try {
                    store.remove(item.id, item.version)
                    rows = rows?.filterNot { it.id == item.id }
                    selected = null
                    copied = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = "未能移除，请刷新核对"
                } finally {
                    busy = false
                }
            }
        }
}
