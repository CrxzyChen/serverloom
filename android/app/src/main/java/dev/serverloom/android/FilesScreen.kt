package dev.serverloom.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun FilesScreen(vm: LoomModel) {
    val manager = vm.files
    val folder = manager.folder
    val preview = manager.text
    val busy = manager.busy
    val progress = manager.progress
    var pathDialog by remember { mutableStateOf(false) }
    var path by remember(folder?.path) { mutableStateOf(folder?.path ?: "/") }
    var q by remember(folder?.path, manager.filter) { mutableStateOf(manager.filter) }
    var inSearch by remember { mutableStateOf(false) }
    var lineQuery by remember(preview?.file?.name) { mutableStateOf("") }
    var filterLines by remember(preview?.file?.name) { mutableStateOf(false) }
    var diagnosis by remember { mutableStateOf<String?>(null) }
    val save =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) {
            manager.destination(it)
        }
    var download by remember { mutableStateOf<Entry?>(null) }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), manager::picked)
    val multiple = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        manager.batchPicked(it, false)
    }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        manager.batchPicked(listOfNotNull(it), true)
    }
    val transfer = Transfers.status
    val canBatch = !busy && manager.host?.unattended == true && transfer?.active != true
    var batchMenu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Entry?>(null) }
    var recycle by remember { mutableStateOf<Pair<Folder,Entry>?>(null) }
    var records by remember { mutableStateOf(false) }
    Top(preview?.file?.name ?: "文件", manager.host?.name.orEmpty() + " · SFTP", vm::back) {
        if (!busy) {
            if (preview == null) {
                GlassAction(
                    {
                        inSearch = !inSearch
                        if (!inSearch) {
                            q = ""
                            manager.page("")
                        }
                    },
                    enabled = folder != null,
                ) {
                    Icon(Icons.Outlined.Search, "搜索目录")
                }
                GlassAction({ manager.list(folder?.path ?: ".") }) {
                    Icon(Icons.Outlined.Refresh, "重新连接并刷新")
                }
                GlassAction({ vm.navigate(Page.Overview, manager.host) }) {
                    Icon(Icons.Outlined.Close, "关闭文件管理器")
                }
            } else GlassAction({ download = preview.file }) { Icon(Icons.Outlined.Download, "下载文件") }
        } else TextButton({ manager.cancel() }) {
            Text(when {
                manager.following -> "停止跟随"
                progress != null -> "停止传输"
                else -> "取消"
            })
        }
    }
    if (busy && progress == null && !manager.following)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    if (progress != null) {
        if (manager.bytes < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            LinearProgressIndicator(
                { (progress.toFloat() / maxOf(1, manager.bytes)).coerceIn(0f, 1f) },
                Modifier.fillMaxWidth(),
            )
        }
        Note(
            (if (manager.changing) "上传与校验" else "下载中") +
                " · ${progress.sizeLabel()}" +
                if (manager.bytes < 0) "" else " / ${manager.bytes.sizeLabel()}",
            modifier = Modifier.padding(16.dp),
        )
    }
    if (manager.message.isNotBlank()) {
        Note(
            manager.message,
            if (
                manager.message.startsWith("下载完成") ||
                    manager.message.startsWith("已完成") ||
                    manager.message.startsWith("已保存") ||
                    manager.message.startsWith("已创建") ||
                    manager.message.startsWith("已重命名")
            )
                Good
            else Warning,
            Modifier.padding(14.dp),
        )
    }
    if (transfer != null && transfer.target == manager.host?.binding()) {
        LaunchedEffect(transfer.id, transfer.active) {
            if (!transfer.active) manager.reloadReceipts(transfer.target)
        }
        BatchProgress(transfer)
    }
    if (manager.receipts.isNotEmpty() && !records)
        TextButton({ records = true }, enabled = !busy, modifier = Modifier.padding(horizontal = 8.dp)) {
            Icon(Icons.Outlined.History, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("核对与回收 · ${manager.receipts.size} 项")
        }
    if (folder != null && preview == null) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp).phoneGlass().padding(start = 5.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton({ manager.back() }, enabled = folder.path != "/" && !busy) {
                Icon(Icons.Outlined.ArrowUpward, "上级目录")
            }
            Text(
                folder.path,
                Modifier.weight(1f)
                    .clickable(!busy) { pathDialog = true }
                    .padding(vertical = 12.dp),
                color = Accent,
                fontFamily = Mono,
                fontSize = 14.sp,
            )
            IconButton({ pathDialog = true }, enabled = !busy) {
                Icon(Icons.Outlined.Edit, "输入绝对路径", tint = Muted)
            }
        }
        if (!inSearch) {
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
                    .phoneHorizontal(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                val width = veil.ui.LocalVeil.current.widthDp
                val buttonWidth = maxOf((width - 49).dp / 4f, (66 * scale).dp)
                FileShortcut("上传", "B065", buttonWidth, !busy) {
                    manager.beginPick()
                    pick.launch(arrayOf("*/*"))
                }
                FileShortcut("新建目录", "B056", buttonWidth, !busy) { manager.begin(FileAction.Folder) }
                FileShortcut("新建文本", "B057", buttonWidth, !busy) { manager.begin(FileAction.Create) }
                Box {
                    FileShortcut("批量传输", "B067", buttonWidth, !busy) { batchMenu = true }
                    DropdownMenu(batchMenu, { batchMenu = false }) {
                        if (!canBatch)
                            DropdownMenuItem({ Text(if (transfer?.active == true) "已有批次在传输" else "需免交互解锁的密钥") }, {}, enabled = false)
                        DropdownMenuItem({ Text("上传多个文件") }, {
                            batchMenu = false
                            manager.beginBatch()
                            multiple.launch(arrayOf("*/*"))
                        }, enabled = canBatch)
                        DropdownMenuItem({ Text("上传文件夹") }, {
                            batchMenu = false
                            manager.beginBatch()
                            tree.launch(null)
                        }, enabled = canBatch)
                    }
                }
            }
        }
        if (inSearch)
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    q,
                    { q = it.take(120) },
                    Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("搜索当前目录") },
                )
                TextButton({ manager.page(q) }, enabled = !busy) { Text("搜索") }
            }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Note(
                if (folder.total == 0) "0 项"
                else "${folder.offset+1}–${folder.offset+folder.rows.size} / ${folder.total} 项",
                modifier = Modifier.weight(1f),
            )
            TextButton(
                { manager.page(manager.filter, maxOf(0, folder.offset - 100)) },
                enabled = folder.offset > 0 && !busy,
            ) {
                Text("上一页")
            }
            TextButton(
                { manager.page(manager.filter, folder.offset + 100) },
                enabled = folder.offset + 100 < folder.total && !busy,
            ) {
                Text("下一页")
            }
        }
        if (folder.rows.isEmpty()) Note("当前目录或筛选结果为空", modifier = Modifier.padding(16.dp))
        key(folder.path, folder.offset, manager.filter) {
            PhoneList(
                Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 4.dp).phoneGlass(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                items(folder.rows, key = { it.name }) { f ->
                    val isDir = f.kind == "dir"
                    val isFile = f.kind == "file"
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(!busy && (isDir || isFile)) {
                                if (isDir) manager.list(f.path(folder.path))
                                else manager.show(f, if (f.name.endsWith(".log", true)) -1 else 0)
                            }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Symbol(
                            when {
                                isDir -> Icons.Outlined.Folder
                                isFile -> Icons.Outlined.Description
                                else -> Icons.Outlined.Link
                            },
                            tint = if (isDir) Accent else Muted,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                f.name,
                                fontWeight = FontWeight.Medium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Note(
                                when {
                                    isFile -> f.size.sizeLabel()
                                    isDir -> "目录"
                                    else -> "链接或特殊文件，禁止跟随"
                                } + " · " + f.mode
                            )
                            if (f.stamp > 0) Note(f.stamp.moment(true))
                        }
                        if (isFile)
                            IconButton({ download = f }, enabled = !busy) {
                                Icon(Icons.Outlined.Download, "下载 ${f.name}", tint = Accent)
                            }
                        if (isFile || isDir)
                            Box {
                                IconButton({ rename = f }, enabled = !busy) {
                                    Icon(Icons.Outlined.MoreVert, "更多操作 ${f.name}", tint = Muted)
                                }
                                DropdownMenu(rename == f, { rename = null }) {
                                    DropdownMenuItem(
                                        { Text("复制路径") },
                                        {
                                            copyText(vm.app, f.path(folder.path))
                                            rename = null
                                            vm.notice = "已复制完整路径"
                                        },
                                    )
                                    DropdownMenuItem(
                                        { Text("重命名") },
                                        {
                                            rename = null
                                            manager.begin(FileAction.Rename, f)
                                        },
                                    )
                                    DropdownMenuItem(
                                        { Text(if (isDir) "下载文件夹" else "后台下载") },
                                        {
                                            rename = null
                                            manager.beginBatch(f)
                                            tree.launch(null)
                                        },
                                        enabled = canBatch,
                                    )
                                    if (isFile && !f.name.startsWith(".serverloom-"))
                                        DropdownMenuItem(
                                            { Text("移入回收站", color = Warning) },
                                            { rename = null; recycle = folder to f },
                                        )
                                }
                            }
                        if (isDir) Icon(Icons.Outlined.ChevronRight, null, tint = Muted)
                    }
                    HorizontalDivider(color = Hair)
                }
            }
        }
    } else if (preview != null) {
        val shown =
            remember(preview, lineQuery) {
                if (lineQuery.isEmpty()) preview.text
                else
                    preview.text
                        .lineSequence()
                        .filter { it.contains(lineQuery, ignoreCase = true) }
                        .joinToString("\n")
            }
        Note(
            "字节 ${preview.start}–${preview.end} / ${preview.file.size} · UTF-8",
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (manager.following)
            Note(
                "每 5 秒核对末尾 32 KiB · ${manager.followedAt.moment()}",
                Accent,
                Modifier.padding(horizontal = 16.dp),
            )
        Row(Modifier.phoneHorizontal(rememberScrollState()).padding(horizontal = 8.dp)) {
            if (preview.file.size in 0..MAX_EDIT_BYTES.toLong())
                TextButton({ manager.begin(FileAction.Edit, preview.file) }, enabled = !busy) {
                    Text("编辑")
                }
            TextButton(
                {
                    filterLines = !filterLines
                    lineQuery = ""
                },
                enabled = !busy || manager.following,
            ) {
                Text(if (filterLines) "结束筛选" else "筛选行")
            }
            if (!manager.following) TextButton(manager::follow, enabled = !busy) { Text("跟随末尾") }
            TextButton({ diagnosis = shown }, enabled = !busy && shown.isNotBlank()) {
                Text("诊断草稿")
            }
            TextButton(
                {
                    copyText(vm.app, shown)
                    vm.notice = "已复制显示内容"
                },
                enabled = !busy && shown.isNotEmpty(),
            ) {
                Text(if (lineQuery.isEmpty()) "复制本段" else "复制筛选结果")
            }
            TextButton({ manager.show(preview.file, 0) }, enabled = !busy && preview.start > 0) {
                Text("开头")
            }
            TextButton(
                { manager.show(preview.file, maxOf(0, preview.start - 32768)) },
                enabled = !busy && preview.start > 0,
            ) {
                Text("上一段")
            }
            TextButton(
                { manager.show(preview.file, preview.end) },
                enabled = !busy && preview.end < preview.file.size,
            ) {
                Text("下一段")
            }
            TextButton({ manager.show(preview.file, -1) }, enabled = !busy) { Text("末尾") }
        }
        if (filterLines)
            OutlinedTextField(
                lineQuery,
                { lineQuery = it.take(256) },
                Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                singleLine = true,
                label = { Text("按关键词筛选本段") },
                supportingText = { Text("按行匹配，忽略大小写。仅筛选当前 32 KiB 文本。") },
            )
        key(preview.file.revision, preview.start, lineQuery) {
            val scroll = rememberScrollState()
            LaunchedEffect(manager.following, preview.end, scroll.maxValue) {
                if (manager.following && scroll.maxValue != Int.MAX_VALUE)
                    scroll.scrollTo(scroll.maxValue)
            }
            Column(Modifier.fillMaxSize().phoneVertical(scroll).padding(14.dp)) {
                SelectionContainer {
                    Text(
                        shown.ifEmpty { if (lineQuery.isNotEmpty()) "本段没有匹配行" else "（空文件）" },
                        fontFamily = Mono,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                    )
                }
            }
        }
    } else if (!busy)
        EmptyState(Icons.Outlined.FolderOff, "未打开目录", "请检查 SFTP 权限，或返回服务器概览核对连接。") {
            OutlinedButton({ manager.list(".") }) { Text("重试") }
        }
    diagnosis?.let { DraftReview(vm, it, "远端文本") { diagnosis = null } }
    if (records) FileRecoveryScreen(manager) { records = false }
    manager.transferPlan?.let { BatchReview(manager, it) }
    recycle?.let { (dir, entry) ->
        Confirm("移入回收站？",
            "${manager.host?.name}\n${entry.path(dir.path)}\n将文件改名为同目录隐藏文件，原路径会立即失效。仍占用空间，可从「核对与回收」恢复。",
            "确认移入", { recycle = null }) {
            recycle = null
            manager.recycle(entry, dir)
        }
    }
    if (!busy) manager.change?.let { edit -> ChangeDialog(manager, edit) }
    if (pathDialog)
        AlertDialog(
            onDismissRequest = { pathDialog = false },
            title = { Text("打开目录") },
            text = {
                OutlinedTextField(
                    path,
                    { path = it },
                    singleLine = true,
                    label = { Text("远端绝对路径") },
                )
            },
            confirmButton = {
                TextButton(
                    {
                        manager.list(path.trimEnd('/').ifEmpty { "/" })
                        pathDialog = false
                    },
                    enabled = path.startsWith('/'),
                ) {
                    Text("打开")
                }
            },
            dismissButton = { TextButton({ pathDialog = false }) { Text("取消") } },
        )
    download?.let { file ->
        Confirm(
            "下载到手机？",
            "目标主机 ${manager.host?.name}\n${file.path(folder?.path.orEmpty())}\n${file.size.sizeLabel()} · 请选择新文件，下载时请保持应用在前台。中断后可在「核对与回收」中选择原文档继续下载。",
            "选择保存位置",
            { download = null },
        ) {
            download = null
            manager.choose(file)
            save.launch(file.name)
        }
    }
}

@Composable
private fun FileShortcut(label: String, icon: String, width: androidx.compose.ui.unit.Dp, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(width).heightIn(min = 62.dp).phoneGlass("tool")
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        veil.ui.VeilIcon(icon, size = 20.dp, tint = if (enabled) Accent else Muted)
        Text(label, fontSize = 12.sp, lineHeight = 16.sp, color = if (enabled) Ink else Muted)
    }
}
