package dev.serverloom.android

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import mobilecore.Link
import org.json.JSONObject

internal class RemoteFiles(private val vm: LoomModel, private val scope: CoroutineScope) {
    val drafts = DraftSession(vm.app, scope)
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
    private var pending: Pair<Host, Entry>? = null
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
        drafts.detach()
        cancel()
        pending = null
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
                else if (progress != null) "下载已中断，目标文件可能不完整" else "读取已取消"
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
        host?.let { pending = it to file }
    }

    fun beginPick() {
        if (!busy) picking = (host ?: return) to (folder ?: return)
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
                bytes = edit.bytes
            }
            val channel = vm.connect(h)
            val result =
                try {
                    check(edit === change && vm.current(h) && vm.interactive)
                    channel.applyChange(vm.app, edit, token) { n ->
                        scope.launch {
                            if (operationId == operation && changing && progress != null)
                                progress = n
                        }
                    }
                } finally {
                    channel.close()
                }
            val savedDraft = drafts.detach(keep = false)
            change = null
            progress = null
            text = null
            changing = false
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
                message = result + draftNotice
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = result + draftNotice + "。刷新失败，请重新连接后核实。"
            }
        }
    }

    fun destination(uri: Uri?) {
        val request = pending ?: return
        pending = null
        val dir = folder ?: return
        if (uri == null || request.first != host || !vm.current(request.first)) return
        val file = request.second
        launch { h ->
            val operation = operationId
            check(uri.scheme == "content") { "请选择系统文档位置" }
            bytes = file.size
            progress = 0
            val transfer = vm.connect(h)
            try {
                val size = transfer.io { fileOpen(file.path(dir.path), file.revision, 0) }
                check(size == file.size) { "源文件已变化，请刷新" }
                val path = vm.app.contentResolver
                transfer.io {
                    val target = checkNotNull(path.openFileDescriptor(uri, "rw")) { "无法打开下载位置" }
                    // Only use the fresh, empty document created by ACTION_CREATE_DOCUMENT.
                    if (target.statSize != 0L) {
                        target.close()
                        error("目标非空或无法验证为空，请另选本机新文件")
                    }
                    ParcelFileDescriptor.AutoCloseOutputStream(target).use { stream ->
                        var downloaded = 0L
                        var last = 0L
                        while (downloaded < size) {
                            val chunk = fileRead(65536)
                            check(!chunk.isNullOrEmptyBytes()) { "文件提前结束" }
                            stream.write(chunk)
                            downloaded += chunk.size
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - last >= 100 || downloaded == size) {
                                last = now
                                val confirmed = downloaded
                                scope.launch {
                                    if (
                                        host == h &&
                                            busy &&
                                            progress != null &&
                                            operation == operationId
                                    )
                                        progress = confirmed
                                }
                            }
                        }
                        stream.flush()
                        fileVerify()
                        fileClose()
                    }
                }
                message = "下载完成 · ${file.name} · ${size.sizeLabel()}"
            } finally {
                transfer.close()
            }
        }
    }
}

private fun ByteArray?.isNullOrEmptyBytes() = this == null || isEmpty()
