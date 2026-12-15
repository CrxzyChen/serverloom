package dev.serverloom.android

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import mobilecore.Mobilecore
import org.json.JSONArray

internal suspend fun exportConnections(
    selected: List<Host>,
    phrase: String,
    notes: Boolean,
): ByteArray =
    withContext(Dispatchers.Default) {
        val portable = selected.map { h ->
            h.target().put("hostBlobs", JSONArray(h.hostBlobs)).apply {
                if (notes) put("notes", h.notes)
            }
        }
        Mobilecore.encodeBundle(JSONArray(portable).toString(), phrase, notes)
    }

internal suspend fun writeBundle(context: Context, uri: Uri, data: ByteArray) =
    withContext(Dispatchers.IO) {
        require(uri.scheme == "content" && data.isNotEmpty()) { "请选择新的文档位置" }
        val resolver = context.contentResolver
        val fd = checkNotNull(resolver.openFileDescriptor(uri, "rw")) { "无法打开目标文档" }
        if (fd.statSize != 0L) {
            fd.close()
            error("目标非空或无法核实，请另选新文件")
        }
        ParcelFileDescriptor.AutoCloseOutputStream(fd).use { it.write(data) }
        val verified =
            checkNotNull(resolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(65536)
                var at = 0
                while (at < data.size) {
                    val count = input.read(buffer)
                    if (count <= 0 || count > data.size - at) return@use false
                    for (i in 0 until count) if (data[at + i] != buffer[i]) return@use false
                    at += count
                }
                input.read() == -1
            }
        check(verified) { "写入结果未通过回读校验，请勿使用该文件" }
    }

@Composable
internal fun ExportScreen(vm: LoomModel) {
    val hosts = vm.inventory.hosts
    var picked by remember(hosts) { mutableStateOf(emptySet<String>()) }
    var notes by remember { mutableStateOf(false) }
    var phrase by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { pending?.fill(0) } }
    fun perform(action: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pending?.fill(0)
                pending = null
                vm.error = e.present()
            } finally {
                busy = false
            }
        }
    }
    val picker =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri ->
            val data = pending
            pending = null
            if (uri == null || data == null || vm.locked || vm.page != Page.Export) {
                data?.fill(0)
                if (uri != null) vm.error = "导出已过期，请重新选择连接"
            } else
                perform {
                    try {
                        writeBundle(vm.app, uri, data)
                        vm.navigate(Page.Settings)
                        vm.notice = "加密连接包已保存并回读校验，不含私钥"
                    } finally {
                        data.fill(0)
                    }
                }
        }
    Top("导出连接包", "已选 ${picked.size} / 100 台", vm::back)
    val selected = hosts.filter { it.id in picked }
    val missing = selected.count { it.hostBlobs.isEmpty() || it.hostBlobs.size != it.pins.size }
    val valid =
        phrase.length in 10..256 &&
            phrase.isNotBlank() &&
            phrase == repeat &&
            phrase.encodeToByteArray().decodeToString() == phrase
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                PanelBox {
                    Section("迁移到电脑或另一台手机")
                    Note(
                        "导出名称、地址、端口、用户、分组和可验证的主机公钥。不含 SSH 私钥、解锁口令、Codex 账户、对话和巡检计划。目标设备需另配 SSH 身份。"
                    )
                    if (missing > 0) Note("$missing 台缺少完整主机公钥。可先在编辑页重新核验并保存，或在目标设备重新核验。", Warning)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(enabled = !busy) { notes = !notes },
                    ) {
                        Checkbox(notes, null, enabled = !busy)
                        Text("包含所选服务器的备注")
                    }
                    if (notes) Note("请确认备注中不含口令、密钥或其他机密。", Warning)
                    SecretInput(phrase, { if (!busy) phrase = it.take(257) }, "连接包口令 · 10–256 位")
                    SecretInput(repeat, { if (!busy) repeat = it.take(257) }, "再次输入口令")
                    if (repeat.isNotEmpty() && repeat != phrase) Note("两次口令不一致", Warning)
                    if (phrase.length > 256) Note("口令不能超过 256 位", Warning)
                    Note("保留空格。请通过不同渠道传递口令，遗忘后无法找回。")
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("选择连接", Modifier.weight(1f))
                    TextButton(
                        {
                            picked =
                                if (picked.isEmpty()) hosts.take(100).map { it.id }.toSet()
                                else emptySet()
                        },
                        enabled = !busy,
                    ) {
                        Text(
                            if (picked.isNotEmpty()) "清空选择"
                            else if (hosts.size > 100) "选择前 100 台" else "全选"
                        )
                    }
                }
            }
            items(hosts, key = { it.id }) { h ->
                val on = h.id in picked
                val allowed = !busy && (on || picked.size < 100)
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = allowed) {
                            picked = if (on) picked - h.id else picked + h.id
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(on, null, enabled = allowed)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.name)
                        Note(h.address)
                    }
                    if (h.hostBlobs.isEmpty()) Note("需重验", Warning)
                }
            }
        }
        Button(
            {
                val password = phrase
                val include = notes
                phrase = ""
                repeat = ""
                perform {
                    check(selected.all(vm::current)) { "连接已更改，请重新选择" }
                    pending = exportConnections(selected, password, include)
                    check(vm.interactive && selected.all(vm::current)) { "导出已过期" }
                    picker.launch("NodeTern-${nowSeconds()}.servers")
                }
            },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            enabled = !busy && pending == null && valid && selected.size in 1..100,
        ) {
            Text(if (busy) "处理中…" else "加密导出 ${picked.size} 台")
        }
    }
}
