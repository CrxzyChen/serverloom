package dev.serverloom.android

import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import mobilecore.Link
import org.json.JSONObject

internal class RemoteFiles(private val vm: LoomModel, private val scope: CoroutineScope) {
    val drafts = DraftSession(vm.app, scope)
    private val journal = FileJournal(vm.app)
    var receipts by mutableStateOf<List<FileReceipt>>(emptyList())
        private set
    var reviewed by mutableStateOf<Pair<FileReceipt, WriteReview>?>(null)
        private set
    var pendingWrite by mutableStateOf<FileReceipt?>(null)
        private set
    val canSubmit get() = pendingWrite == null ||
        reviewed?.let { it.first == pendingWrite && it.second.target in setOf("original", "absent") } == true
    private var resumeRequest: Pair<FileReceipt, WriteReview>? = null
    var transferPlan by mutableStateOf<TransferPlan?>(null)
        private set
    private var batchPicker: Triple<Host, Folder, Entry?>? = null
    var host by mutableStateOf<Host?>(null)
        private set

    var folder by mutableStateOf<Folder?>(null)
        private set

    var text by mutableStateOf<TextPage?>(null)
        private set

    var filter by mutableStateOf("")
        private set

    var message by mutableStateOf("")
        private set

    var busy by mutableStateOf(false)
        private set

    var progress by mutableStateOf<Long?>(null)
        private set

    var bytes by mutableLongStateOf(0L)
        private set

    private var link: Link? = null
    private var job: Job? = null
    private var pending: Triple<Host, Folder, Entry>? = null
    private var downloadRequest: FileReceipt? = null
    private var picking: Pair<Host, Folder>? = null
    var change by mutableStateOf<FileChange?>(null)
        private set

    var changing by mutableStateOf(false)
        private set

    var following by mutableStateOf(false)
        private set

    var followedAt by mutableLongStateOf(0L)
        private set

    private var writingPath = ""
    private var operationId = 0

    fun open(h: Host) {
        close()
        host = h
        vm.navigate(Page.Files, h)
        list(".")
    }

    fun close() {
        batchPicker = null
        transferPlan = null
        receipts = emptyList()
        reviewed = null
        pendingWrite = null
        resumeRequest = null
        drafts.detach()
        cancel()
        pending = null
        downloadRequest = null
        picking = null
        change = null
        host = null
        folder = null
        text = null
        filter = ""
        message = ""
        link?.close()
        link = null
    }

    fun cancel() {
        operationId++
        job?.cancel()
        job = null
        if (busy) {
            message =
                if (following) "已停止跟随，当前片段已保留"
                else if (changing) "已取消，请刷新核实远端状态。" + writingPath
                else if (progress != null) "下载已中断。请在「核对与回收」检查记录，勿使用残缺文件。" else "读取已取消"
            link?.close()
            link = null
        }
        progress = null
        changing = false
        following = false
        busy = false
    }

    private fun launch(action: suspend (Host) -> Unit) {
        val h = host ?: return
        if (busy || !vm.current(h)) return
        operationId++
        busy = true
        message = ""
        job = scope.launch {
            try {
                action(h)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                link?.close()
                link = null
                message =
                    if (changing) e.present() + "。" + writingPath
                    else if (progress != null) "下载未完成，请勿使用残缺文件。" + e.present() else e.present()
            } finally {
                if (isActive) {
                    busy = false
                    changing = false
                    following = false
                    progress = null
                }
            }
        }
    }

    fun list(path: String) = launch { h -> refresh(h, path) }

    private suspend fun refresh(h: Host, path: String) {
        reloadReceipts(h.binding())
        link?.close()
        val next = vm.connect(h)
        link = next
        val result = Folder.read(next.io { list(path) })
        text = null
        folder = result
        filter = ""
    }

    fun page(q: String, offset: Int = 0) = launch {
        val active = checkNotNull(link) { "连接已断开，请刷新目录" }
        val result = Folder.read(active.io { page(q, offset.toLong()) })
        folder = result
        filter = q
    }

    fun show(file: Entry, start: Long) = launch { h ->
        val dir = folder ?: return@launch
        val next = link ?: vm.connect(h).also { link = it }
        val data = JSONObject(next.io { preview(file.path(dir.path), file.revision, start) })
        text = TextPage(file, data.getLong("offset"), data.getLong("end"), data.getString("text"))
    }

    fun follow() = launch { h ->
        val original = text?.file ?: return@launch
        val dir = folder ?: return@launch
        check(change == null && vm.interactive) { "请先关闭编辑框并返回文件页面" }
        following = true
        followedAt = 0L
        val channel = link ?: vm.connect(h).also { link = it }
        val path = original.path(dir.path)
        val initial = JSONObject(channel.io { preview(path, original.revision, -1) })
        var tail =
            TextPage(
                original,
                initial.getLong("offset"),
                initial.getLong("end"),
                initial.getString("text"),
            )
        check(tail.end == original.size) { "无法确认文件末尾，请刷新后重试" }
        text = tail
        followedAt = nowSeconds()
        while (vm.current(h) && vm.interactive && following) {
            delay(5000)
            if (!vm.current(h) || !vm.interactive || !following) break
            val update = JSONObject(channel.io { followTail(path, tail.end, tail.text) })
            val data = JSONObject(update.getString("page"))
            val file =
                original.copy(
                    size = data.getLong("size"),
                    stamp = update.getLong("time"),
                    mode = update.getString("mode"),
                    revision = update.getString("revision"),
                )
            val next =
                TextPage(file, data.getLong("offset"), data.getLong("end"), data.getString("text"))
            check(next.end == file.size) { "文件仍在快速变化，已暂停跟随" }
            if (next.start > tail.end) message = "新增内容超过单段容量，中间部分未显示"
            if (next.file != tail.file) {
                folder = dir.copy(rows = dir.rows.map { if (it.name == file.name) file else it })
                text = next
            }
            followedAt = nowSeconds()
            tail = next
        }
    }

    fun back(): Boolean {
        if (busy) {
            cancel()
            return true
        }
        message = ""
        if (text != null) {
            text = null
            return true
        }
        val path = folder?.path ?: return false
        if (path == "/") return false
        list(path.substringBeforeLast('/').ifBlank { "/" })
        return true
    }

    fun choose(file: Entry) {
        val h = host ?: return
        val dir = folder ?: return
        if (!busy && vm.current(h) && (file in dir.rows || file == text?.file)) pending = Triple(h, dir, file)
    }

    fun beginPick() {
        if (!busy) picking = (host ?: return) to (folder ?: return)
    }

    fun beginBatch(download: Entry? = null) {
        batchPicker = null
        if (busy || change != null || Transfers.status?.active == true) return
        val h = host ?: return
        val current = folder ?: return
        if (!vm.current(h) || !h.unattended || download != null && download !in current.rows) return
        batchPicker = Triple(h, current, download)
    }

    fun batchPicked(uris: List<Uri>, tree: Boolean) {
        val (selected, snapshot, download) = batchPicker ?: return
        batchPicker = null
        if (uris.isEmpty() || selected != host || snapshot !== folder || !vm.current(selected)) return
        launch { h ->
            message = "正在核对文件清单和大小…"
            val plan = if (download == null) uploadPlan(vm.app, h, snapshot.path, uris, tree)
                else {
                    val client = vm.connect(h)
                    try { downloadPlan(vm.app, h, snapshot.path, download, uris.single(), client) }
                    finally { client.close() }
                }
            message = ""
            if (vm.current(h) && folder === snapshot) transferPlan = plan
        }
    }

    fun cancelPlan() { transferPlan = null }

    fun submitPlan(plan: TransferPlan) {
        val h = host ?: return
        if (busy || plan !== transferPlan || plan.host != h.binding() || !vm.current(h) ||
            folder?.path != plan.dir || !h.unattended || !vm.interactive || Transfers.status?.active == true) return
        transferPlan = null
        Transfers.start(vm.app, plan)
    }

    suspend fun reloadReceipts(binding: Binding) {
        val latest = try {
            journal.list(binding)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (host?.binding() == binding) {
                receipts = emptyList()
                reviewed = null
                message = "本机核对记录暂时无法读取，原记录已保留。仍可浏览远端文件。"
            }
            return
        }
        if (host?.binding() == binding) receipts = latest
    }

    fun picked(uri: Uri?) {
        val (h, snapshot) = picking ?: return
        picking = null
        if (uri == null || !vm.current(h) || h != host || snapshot !== folder) return
        launch {
            change = pickedUpload(vm.app, h, snapshot.path, uri)
        }
    }

    fun begin(kind: FileAction, entry: Entry? = null) {
        val h = host ?: return
        val dir = folder ?: return
        if (busy || change != null || !vm.current(h) || kind == FileAction.Upload) return
        val preview = text
        if (kind == FileAction.Edit) {
            if (
                preview == null ||
                    entry == null ||
                    preview.file != entry ||
                    entry.size !in 0..MAX_EDIT_BYTES.toLong()
            )
                return
            if (preview.start != 0L || preview.end != entry.size) {
                launch {
                    val client = link ?: vm.connect(h).also { link = it }
                    val full = client.io { editableText(entry.path(dir.path), entry.revision) }
                    check(full.toByteArray().size.toLong() == entry.size) { "文件内容不完整，请刷新后重试" }
                    change = FileChange(kind, h.binding(), dir.path, entry, full)
                }
                return
            }
        }
        if (
            kind == FileAction.Rename &&
                (entry == null || entry !in dir.rows || entry.kind !in listOf("file", "dir"))
        )
            return
        change =
            FileChange(
                kind,
                h.binding(),
                dir.path,
                entry,
                if (kind == FileAction.Edit) preview!!.text else "",
            )
        message = ""
    }

    fun revise(next: FileChange?) {
        if (busy) return
        val old = change ?: return
        if (next == null) drafts.detach()
        else {
            if (next.host != old.host || next.dir != old.dir || !vm.interactive) return
            if (next.kind != old.kind) drafts.detach() else drafts.revise(next)
        }
        change = next
        if (next == null || next.target != old.target || next.content != old.content)
            pendingWrite = null
    }

    fun enableDraft(edit: FileChange) {
        val h = host ?: return
        if (
            busy ||
                !vm.interactive ||
                !vm.current(h) ||
                edit !== change ||
                drafts.enabled ||
                !edit.editing ||
                h.binding() != edit.host
        )
            return
        drafts.enable(h, edit)
    }

    fun restoreDraft(edit: FileChange, draft: LocalDraft) {
        val h = host ?: return
        if (
            busy ||
                !vm.interactive ||
                !vm.current(h) ||
                edit !== change ||
                drafts.enabled ||
                h.binding() != edit.host
        )
            return
        val next = draft.populate(edit) ?: return
        if (next.kind == edit.kind) drafts.enable(h, next, draft)
        else message = "远端版本已变化，已载入为新文件。请检查名称和内容。"
        change = next
    }

    fun commit(edit: FileChange) {
        if (
            edit !== change ||
                !canSubmit ||
                edit.issue() != null ||
                edit.host != host?.binding() ||
                edit.dir != folder?.path ||
                !vm.interactive
        )
            return
        drafts.flush()
        launch { h ->
            val token = newId()
            val operation = operationId
            pendingWrite = null
            reviewed = null
            val receipt = edit.receipt(vm.app, token)
            check(vm.current(h) && vm.interactive && edit === change)
            if (receipt != null) {
                receipts = journal.update(receipt, true)
                pendingWrite = receipt
            }
            changing = true
            writingPath =
                when (edit.kind) {
                    FileAction.Rename,
                    FileAction.Folder -> "请刷新核实。"
                    else ->
                        "如有暂存文件，名称为 .serverloom-$token.part" +
                            if (edit.kind == FileAction.Edit) "，备份名为 .serverloom-$token.bak" else ""
                }
            if (edit.kind in listOf(FileAction.Create, FileAction.Upload)) {
                progress = 0
                bytes = receipt?.size ?: edit.bytes
            }
            val channel = vm.connect(h)
            val result =
                try {
                    check(edit === change && vm.current(h) && vm.interactive)
                    channel.applyChange(vm.app, edit, token, receipt) { n ->
                        scope.launch {
                            if (operationId == operation && changing && progress != null)
                                progress = n
                        }
                    }
                } finally {
                    channel.close()
                }
            vm.alerts.activity(h, "file")
            val savedDraft = drafts.detach(keep = false)
            change = null
            progress = null
            text = null
            changing = false
            pendingWrite = null
            val recordNotice = if (receipt != null) finishReceipt(receipt) else ""
            val draftNotice =
                if (savedDraft == null) ""
                else
                    try {
                        drafts.store.remove(savedDraft)
                        ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        "。本机草稿未移除，请到设置中核对。"
                    }
            try {
                refresh(h, edit.dir)
                message = result + draftNotice + recordNotice
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = result + draftNotice + recordNotice + "。刷新失败，请重新连接后核实。"
            }
        }
    }

    private suspend fun finishReceipt(record: FileReceipt): String =
        try {
            receipts = journal.update(record, false)
            reviewed = null
            ""
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "。本机仍有核对记录，请稍后复查。"
        }

    private suspend fun verifyReceipt(h: Host, record: FileReceipt) {
        check(Transfers.status?.let { it.active && it.target == record.host } != true) {
            "请等当前批次结束后再核对"
        }
        check(h.binding() == record.host && record in journal.list(h.binding()) &&
            vm.current(h) && vm.interactive) { "连接或核对记录已变化" }
    }

    fun inspectReceipt(record: FileReceipt) = launch { h ->
        reviewed = null
        verifyReceipt(h, record)
        val channel = vm.connect(h)
        try {
            val result = channel.io {
                if (record.download != null) {
                    try {
                        check(fileOpen(record.target, record.download.revision, 0) == record.size) { "远端版本已变化" }
                    } finally { fileClose() }
                    return@io WriteReview("matches", "", "", "", record.download.received, record.download.revision)
                }
                WriteReview.read(JSONObject(
                if (record.recycle)
                    reviewMove(record.dir, record.name, record.token, record.recycleRevision)
                else reviewWrite(record.dir, record.name, record.token, record.expected, record.before)
                ))
            }
            if (vm.current(h) && vm.interactive) reviewed = record to result
        } finally {
            channel.close()
        }
    }

    fun forgetReceipt(record: FileReceipt) = launch { h ->
        verifyReceipt(h, record)
        receipts = journal.update(record, false)
        if (pendingWrite == record) pendingWrite = null
        if (reviewed?.first == record) reviewed = null
        message = "已移除本机记录，远端文件未改动"
    }

    fun recycle(entry: Entry, directory: Folder) = launch { h ->
        check(directory === folder && entry in directory.rows && entry.kind == "file" &&
            vm.interactive && change == null) { "目录或条目已变化" }
        val record = FileReceipt(newId(), h.binding(), directory.path, entry.name, entry.size, "",
            recycleRevision = entry.revision)
        val client = vm.connect(h)
        try {
            receipts = journal.update(record, true)
            check(vm.current(h) && vm.interactive)
            writingPath = "请在回收记录中核对 " + record.hidden
            changing = true
            client.io { renameEntry(record.dir, record.name, record.recycleRevision, record.hidden) }
        } finally {
            client.close()
        }
        changing = false
        refresh(h, directory.path)
        message = "已移入同目录的回收文件，可从「核对与回收」恢复"
    }

    fun restore(record: FileReceipt) = launch { h ->
        check(record.recycle && change == null && reviewed?.first == record &&
            reviewed?.second?.restorable == true) { "请先核对回收文件" }
        verifyReceipt(h, record)
        val client = vm.connect(h)
        try {
            reviewed = null
            changing = true
            writingPath = "请重新核对原路径和回收文件。"
            client.io { renameEntry(record.dir, record.hidden, record.recycleRevision, record.name) }
        } finally {
            client.close()
        }
        changing = false
        val notice = finishReceipt(record)
        refresh(h, record.dir)
        message = "已恢复到原路径 · ${record.target}$notice"
    }

    fun beginResume(record: FileReceipt) {
        val pair = reviewed ?: return
        if (!busy && pair.first == record && pair.second.resumable(record)) resumeRequest = pair
    }

    fun resumeUpload(uri: Uri?) {
        val pair = resumeRequest ?: return
        resumeRequest = null
        if (uri == null || reviewed != pair || change != null) return
        val (record, result) = pair
        launch { h ->
            verifyReceipt(h, record)
            val operation = operationId
            val source = sourceDigest(vm.app, uri)
            check(source == UploadSource(record.size, record.expected)) {
                "本机来源和原上传内容不一致，未续传"
            }
            val edit = FileChange(FileAction.Upload, record.host, record.dir,
                name = record.name, uri = uri, sourceSize = record.size)
            verifyReceipt(h, record)
            val client = vm.connect(h)
            val done = try {
                reviewed = null
                changing = true
                writingPath = "请重新核对暂存文件和目标。"
                progress = 0
                bytes = record.size
                client.applyChange(vm.app, edit, record.token, record, result) { n ->
                    scope.launch { if (operation == operationId && changing) progress = n }
                }
            } finally {
                client.close()
            }
            changing = false
            progress = null
            val notice = finishReceipt(record)
            refresh(h, record.dir)
            message = done + notice
        }
    }

    fun destination(uri: Uri?) {
        val (selected, dir, file) = pending ?: return
        pending = null
        if (uri == null || selected != host || folder !== dir || !vm.current(selected)) return
        launch { h ->
            val item = TransferItem(file.name, false, file.size, revision = file.revision)
            val record = vm.app.downloadReceipt(h.binding(), dir.path, item, uri)
            download(h, uri, record, false)
        }
    }

    fun beginDownloadResume(record: FileReceipt) {
        if (!busy && record.download != null && reviewed?.first == record) downloadRequest = record
    }

    fun resumeDownload(uri: Uri?) {
        val row = downloadRequest ?: return
        downloadRequest = null
        if (uri == null || row != reviewed?.first || change != null) return
        launch { h ->
            verifyReceipt(h, row)
            reviewed = null
            download(h, uri, row, true)
        }
    }

    private suspend fun download(h: Host, uri: Uri, record: FileReceipt, resume: Boolean) {
        val operation = operationId
        val transfer = vm.connect(h)
        try {
            if (resume) verifyReceipt(h, record)
            bytes = record.size
            progress = 0
            var last = 0L
            transfer.downloadTo(vm.app, uri, record, resume) { downloaded ->
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - last >= 100 || downloaded == bytes) {
                    last = now
                    scope.launch {
                        if (host == h && busy && progress != null && operation == operationId) progress = downloaded
                    }
                }
            }
            message = "下载完成 · ${record.name} · ${bytes.sizeLabel()}"
        } finally {
            transfer.close()
            scope.launch { reloadReceipts(h.binding()) }
        }
    }
}
