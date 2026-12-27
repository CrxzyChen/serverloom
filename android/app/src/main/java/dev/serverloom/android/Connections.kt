package dev.serverloom.android

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import mobilecore.Mobilecore
import org.json.JSONObject

@Composable
internal fun EditScreen(vm: LoomModel) {
    val source = remember { vm.target ?: Host() }
    var name by remember { mutableStateOf(source.name) }
    var host by remember { mutableStateOf(source.host) }
    var port by remember { mutableStateOf(source.port.toString()) }
    var user by remember { mutableStateOf(source.user) }
    var group by remember { mutableStateOf(source.group) }
    var notes by remember { mutableStateOf(source.notes) }
    var pins by remember { mutableStateOf(source.pins) }
    var hostBlobs by remember { mutableStateOf(source.hostBlobs) }
    var rawKey by remember { mutableStateOf<ByteArray?>(null) }
    var emptyKey by remember { mutableStateOf(false) }
    var publicKey by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf("") }
    var probe by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sameEndpoint =
        source.host.equals(host.trim().removeSurrounding("[", "]"), true) &&
            source.port == port.toIntOrNull() &&
            source.user == user.trim()
    val existing = vm.target != null
    val canSave = !busy && !vm.writing && name.isNotBlank() && host.isNotBlank()
    fun checked(): Host {
        val temp =
            source.copy(
                name = name.trim(),
                host = host.trim(),
                port = port.toIntOrNull() ?: 0,
                user = user.trim(),
                group = group.trim(),
                pins = pins,
                hostBlobs = hostBlobs,
                notes = notes,
                revision = newId(),
            )
        val clean = Host.read(JSONObject(Mobilecore.checkTarget(temp.target().toString())))
        return temp.copy(
            name = clean.name,
            host = clean.host,
            group = clean.group,
            user = clean.user,
        )
    }
    fun run(task: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.error = e.present()
            } finally {
                busy = false
            }
        }
    }
    fun setKey(bytes: ByteArray?, public: String = "") {
        rawKey?.fill(0)
        rawKey = bytes
        emptyKey = bytes == null
        phrase = ""
        publicKey = public
    }
    fun save() {
        run {
            val clean = checked()
            val bytes = rawKey
            val final =
                when {
                    bytes != null ->
                        withContext(Dispatchers.IO) { vm.vault.attachKey(clean, bytes, phrase) }
                    emptyKey -> clean.copy(keyBox = "", encrypted = false)
                    else -> clean
                }
            if (final.encrypted && bytes == null && phrase.isNotEmpty())
                withContext(Dispatchers.IO) {
                    val key = vm.vault.openIdentity(source)
                    try {
                        Mobilecore.publicIdentity(key, phrase)
                    } finally {
                        key.fill(0)
                    }
                }
            vm.saveHost(
                if (existing && source.sameAccess(final)) final.copy(revision = source.revision)
                else final,
                phrase,
            )
        }
    }
    val keyPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null)
                run { setKey(withContext(Dispatchers.IO) { vm.app.readBounded(uri, 65536) }) }
        }
    DisposableEffect(Unit) { onDispose { rawKey?.fill(0) } }
    Top(if (existing) "连接设置" else "添加服务器", "本机加密保存", vm::back) {
        TextButton(
            {
                if (
                    existing &&
                        !sameEndpoint &&
                        !emptyKey &&
                        rawKey == null &&
                        source.keyBox.isNotEmpty()
                )
                    replace = true
                else save()
            },
            enabled = canSave,
        ) {
            Text("保存")
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Column(
        Modifier.fillMaxSize().phoneVertical(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PanelBox {
            Section("连接信息")
            OutlinedTextField(
                name,
                { name = it.take(80) },
                Modifier.fillMaxWidth(),
                label = { Text("名称") },
                singleLine = true,
                enabled = !busy,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    host,
                    {
                        host = it.take(253)
                        pins = emptyList()
                        hostBlobs = emptyList()
                    },
                    Modifier.weight(1f),
                    label = { Text("主机地址") },
                    singleLine = true,
                    enabled = !busy,
                )
                OutlinedTextField(
                    port,
                    {
                        port = it.filter(Char::isDigit).take(5)
                        pins = emptyList()
                        hostBlobs = emptyList()
                    },
                    Modifier.width(98.dp),
                    label = { Text("端口") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !busy,
                )
            }
            OutlinedTextField(
                user,
                { user = it.take(64) },
                Modifier.fillMaxWidth(),
                label = { Text("SSH 用户名") },
                singleLine = true,
                enabled = !busy,
            )
            OutlinedTextField(
                group,
                { group = it.take(40) },
                Modifier.fillMaxWidth(),
                label = { Text("分组（可留空）") },
                singleLine = true,
                enabled = !busy,
            )
            if (android.os.Build.VERSION.SDK_INT >= 37) LocalNetworkAction()
        }
        PanelBox {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Section("主机指纹")
                Spacer(Modifier.weight(1f))
                Label(if (pins.isEmpty()) "未核验" else "已固定", if (pins.isEmpty()) Warning else Good)
            }
            pins.forEach { SelectionContainer { Note(it) } }
            Note("探测仅获取公钥。请通过服务商控制台或管理员核对完整指纹，再决定是否信任。")
            OutlinedButton(
                {
                    run {
                        val h = checked()
                        val link = Mobilecore.newLink(h.target().toString())
                        try {
                            probe = JSONObject(link.io { probe() })
                        } finally {
                            link.close()
                        }
                    }
                },
                enabled = canSave,
            ) {
                Text("探测并核验指纹")
            }
        }
        PanelBox {
            Section("手机 SSH 身份")
            Note(
                when {
                    rawKey != null && publicKey.isNotEmpty() -> "已生成 Ed25519 密钥。请将公钥交给管理员授权。"
                    rawKey != null -> "已选择私钥，将在保存时验证。"
                    !emptyKey && source.keyBox.isNotEmpty() -> "已保存设备加密的私钥"
                    else -> "仅支持公钥登录。请选择服务器已授权的私钥，或生成密钥后让管理员授权公钥。"
                }
            )
            if (
                rawKey != null && publicKey.isEmpty() ||
                    (!emptyKey && source.encrypted && rawKey == null)
            )
                SecretInput(phrase, { phrase = it }, "私钥口令（无口令留空）")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    { keyPicker.launch(arrayOf("*/*")) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text("选取私钥")
                }
                OutlinedButton(
                    {
                        run {
                            val pair =
                                withContext(Dispatchers.IO) {
                                    JSONObject(Mobilecore.generateIdentity())
                                }
                            setKey(pair.getString("key").un64(), pair.getString("publicKey"))
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text("生成密钥")
                }
            }
            if (publicKey.isNotEmpty()) {
                SelectionContainer { Note(publicKey, Accent) }
                TextButton({
                    vm.app
                        .getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("SSH public key", publicKey))
                    vm.notice = "已复制公钥"
                }) {
                    Text("复制公钥")
                }
            } else if (source.keyBox.isNotEmpty() && rawKey == null && !emptyKey) {
                TextButton(
                    {
                        run {
                            publicKey =
                                withContext(Dispatchers.IO) {
                                    val bytes = vm.vault.openIdentity(source)
                                    try {
                                        Mobilecore.publicIdentity(bytes, phrase)
                                    } finally {
                                        bytes.fill(0)
                                    }
                                }
                        }
                    },
                    enabled = !busy,
                ) {
                    Text("查看公钥")
                }
            }
            if (rawKey != null || (!emptyKey && source.keyBox.isNotEmpty()))
                TextButton({ setKey(null) }, enabled = !busy) { Text("解除私钥绑定", color = Warning) }
        }
        OutlinedTextField(
            notes,
            { notes = it.take(2000) },
            Modifier.fillMaxWidth(),
            label = { Text("备注（保存在手机）") },
            maxLines = 5,
        )
        Button(
            {
                if (
                    existing &&
                        !sameEndpoint &&
                        !emptyKey &&
                        rawKey == null &&
                        source.keyBox.isNotEmpty()
                )
                    replace = true
                else save()
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = canSave,
        ) {
            Text("保存连接")
        }
        if (existing)
            TextButton(
                { remove = true },
                Modifier.align(Alignment.CenterHorizontally),
                enabled = !vm.writing,
            ) {
                Text("移除本机连接", color = Bad)
            }
    }
    if (remove) RemoveHostDialog(vm, source) { remove = false }
    if (replace)
        Confirm(
            "确认变更 SSH 目标",
            "新目标为 $host:$port。原有主机信任已清空，仍要保留原私钥绑定吗？",
            "保留并保存",
            { replace = false },
        ) {
            replace = false
            save()
        }
    probe?.let { o ->
        val next = o.getString("fingerprint")
        val changed = pins.isNotEmpty() && next !in pins
        val known = next in pins
        var confirmed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { probe = null },
            title = {
                Text(
                    when {
                        changed -> "主机密钥发生变化"
                        known -> "与已固定指纹一致"
                        else -> "核对主机指纹"
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Note("$host:$port · " + o.getString("algorithm"))
                    SelectionContainer { Text(next, color = if (changed) Bad else Accent) }
                    if (!known) {
                        if (changed) Note("新指纹将替换原记录。无法独立验证时，请取消并联系管理员。", Bad)
                        Row(
                            Modifier.clickable { confirmed = !confirmed },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(confirmed, { confirmed = it })
                            Text("已通过独立渠道逐字核对")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    {
                        if (!known) {
                            pins = listOf(next)
                            hostBlobs = emptyList()
                        }
                        hostBlobs = (hostBlobs + o.getString("hostBlob")).distinct()
                        probe = null
                    },
                    enabled = known || confirmed,
                ) {
                    Text(if (known) "完成" else if (changed) "替换并待保存" else "信任并待保存")
                }
            },
            dismissButton = { TextButton({ probe = null }) { Text("取消") } },
        )
    }
}

@Composable
internal fun RemoveHostDialog(vm: LoomModel, host: Host, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("删除「${host.name}」？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(host.address, color = Ink)
                Text("将删除本机连接并关闭相关会话。远端服务器和文件不受影响。")
                if (host.keyBox.isNotEmpty()) Text("本机为此连接保存的私钥也会删除，请先确认有其他登录方式。", color = Warning)
            }
        },
        confirmButton = {
            TextButton(
                {
                    dismiss()
                    vm.remove(host)
                },
                enabled = !vm.writing && vm.current(host),
            ) {
                Text("删除本机连接", color = Bad)
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
    )
}

@Composable
internal fun ImportScreen(vm: LoomModel) {
    val keyTarget = vm.target
    if (vm.scanning) {
        LanScanScreen(vm)
        return
    }
    var phrase by remember { mutableStateOf("") }
    var trust by remember(vm.preview) { mutableStateOf(false) }
    var selected by
        remember(vm.preview) {
            mutableStateOf(
                vm.preview
                    .filter { !it.conflict && (it.duplicate == null || keyTarget != null) }
                    .map { it.host.id }
                    .toSet()
            )
        }
    var replace by remember { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                vm.clearImport()
                vm.incoming = uri
            }
        }
    Top(if (keyTarget == null) "导入桌面连接" else "补充 SSH 私钥",
        if (vm.preview.isEmpty()) "局域网扫码或 .servers 文件" else "核对连接与指纹", vm::back)
    if (vm.previewBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (vm.preview.isEmpty()) {
        Column(
            Modifier.fillMaxSize().phoneVertical(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PanelBox {
                Symbol(Icons.Outlined.EnhancedEncryption)
                if (keyTarget != null) {
                    Section(keyTarget.name)
                    Note(keyTarget.address)
                    Note("只匹配这台主机的地址、端口和 SSH 用户名。保留手机上的名称、分组、备注和已核验的指纹。")
                }
                Section("在桌面版选择「迁移到我的设备」")
                Note("要沿用电脑的私钥文件，请在生成二维码或导出文件前勾选「包含私钥」。Windows SSH Agent 中的密钥无法导出。")
                Note("导入不包含定时任务、登录账户或巡检计划。")
            }
            veil.ui.VeilButton(
                if (keyTarget == null) "扫一扫" else "扫码补充私钥",
                { vm.scanMigration(keyTarget) },
                Modifier.fillMaxWidth(),
                enabled = !vm.previewBusy,
            )
            Note("也可导入加密连接包。请通过独立渠道传递口令。")
            OutlinedButton(
                { picker.launch(arrayOf("*/*")) },
                Modifier.fillMaxWidth(),
                enabled = !vm.previewBusy,
            ) {
                Text(if (vm.incoming == null) "选择 .servers 文件" else "已选择文件 · 更换")
            }
            SecretInput(phrase, { phrase = it.take(256) }, "连接包口令")
            Button(
                {
                    vm.reviewImport(phrase)
                    phrase = ""
                },
                Modifier.fillMaxWidth(),
                enabled = vm.incoming != null && phrase.length >= 10 && !vm.previewBusy,
            ) {
                Text("解密并预览")
            }
        }
        return
    }
    val pins = vm.preview.any { it.host.id in selected && it.host.pins.isNotEmpty() }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (keyTarget != null) Note("已找到匹配的连接。请核对下方账户和主机指纹，包内其他连接不会导入。")
        else Note("共 ${vm.preview.size} 台 · 已选 ${selected.size} 台。重复连接默认跳过，需要补充私钥时请勾选对应连接。")
        PhoneList(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(vm.preview, key = { it.host.id }) { row ->
                val h = row.host
                PanelBox {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (keyTarget == null)
                            Checkbox(
                                h.id in selected,
                                { checked ->
                                    selected = if (checked) selected + h.id else selected - h.id
                                    trust = false
                                },
                                enabled = !row.conflict,
                            )
                        Column(Modifier.weight(1f)) {
                            Text(h.name, fontWeight = FontWeight.SemiBold)
                            Note(h.address)
                            Note(h.group.ifEmpty { "未分组" })
                        }
                    }
                    if (row.conflict) Note("同一主机与端口的指纹冲突，已禁止导入", Bad)
                    else if (keyTarget != null) Note("已找到私钥", Good)
                    else if (row.suppliesMissingKey) Note("已存在，勾选可更新连接并补充私钥", Accent)
                    else if (row.duplicate != null) Note("已存在，选中将更新原连接", Warning)
                    if (row.warning.isNotEmpty()) Note(row.warning, Warning)
                    if (!row.conflict && h.keyBox.isEmpty())
                        Note("导入后需绑定私钥。可从新连接包补充，或在「编辑连接」中单独配置。", Warning)
                    else if (
                        !row.conflict &&
                            keyTarget == null &&
                            row.warning.isEmpty() &&
                            !row.suppliesMissingKey
                    )
                        Note("已包含私钥", Good)
                    if (h.pins.isEmpty()) Note("尚无可信指纹，登录前须核验", Warning)
                    h.pins.forEach { pin -> SelectionContainer { Note(pin, Accent) } }
                }
            }
        }
        if (pins)
            Row(
                Modifier.fillMaxWidth().clickable { trust = !trust },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(trust, { trust = it })
                Text("已核对并信任所选主机指纹")
            }
        Button(
            {
                if (
                    keyTarget == null &&
                        vm.preview.any { it.host.id in selected && it.duplicate != null }
                )
                    replace = true
                else vm.commitImport(selected, trust)
            },
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            enabled = selected.isNotEmpty() && (!pins || trust) && !vm.writing,
        ) {
            Text(if (keyTarget == null) "导入所选 ${selected.size} 台" else "确认补充私钥")
        }
    }
    if (replace)
        Confirm("确认更新已有连接", "将覆盖所选重复配置并断开对应会话。请确认新目标和凭据正确。", "更新", { replace = false }) {
            replace = false
            vm.commitImport(selected, trust)
        }
}
