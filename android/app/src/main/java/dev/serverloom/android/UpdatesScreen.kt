package dev.serverloom.android

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri

@Composable
internal fun UpdatesScreen(updates: AndroidUpdates, back: () -> Unit) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val busy = updates.work != null
    val checking = updates.work == UpdateWork.Check
    val inspecting = updates.work == UpdateWork.Review
    val offer = updates.offer
    var message by remember { mutableStateOf("") }
    var pickerError by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) updates.inspect(uri)
    }
    fun open(url: String) {
        message = ""
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: Exception) {
            message = "无法打开链接，请确认已安装浏览器。"
        }
    }
    LaunchedEffect(updates.review, updates.fileError, inspecting) {
        if (updates.review != null || updates.fileError.isNotEmpty() || inspecting) {
            withFrameNanos { }
            scroll.animateScrollTo(scroll.maxValue)
        }
    }
    Top("版本与更新", "NodeTern 巡燕 · Android", back)
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PanelBox {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Note("当前版本")
                    Text(BuildConfig.VERSION_NAME, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                }
                Label("构建 ${BuildConfig.VERSION_CODE}")
            }
            Note(if (updates.abi == "arm64-v8a") "ARM64 · 优先使用手机包" else "${updates.abi} · 使用通用包")
            HorizontalDivider(color = Hair)
            Row(
                Modifier.fillMaxWidth().toggleable(
                    value = updates.includeBeta, enabled = !busy, role = Role.Switch,
                    onValueChange = updates::chooseBeta,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Section("接收 Beta 公测版")
                    Note(if (updates.includeBeta) "检查公测版和正式版" else "只检查正式版")
                }
                Switch(updates.includeBeta, onCheckedChange = null, enabled = !busy)
            }
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (updates.error.isNotBlank()) Note(updates.error, Warning)
            if (updates.checkedAt > 0) {
                val status = when {
                    updates.cached -> "上次检查发现更新"
                    offer == null -> "当前通道暂无适用更新"
                    else -> "发现新版本"
                }
                Note("$status · ${updates.checkedAt.moment(true)}", if (offer == null) Muted else Good)
                if (updates.cached) Note("发布信息保留 24 小时。可重新检查，获取最新记录。")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (checking) OutlinedButton(updates::cancel) { Text("取消检查") }
                else Button({ message = ""; updates.check() }, enabled = !busy) {
                    Text(if (updates.error.isBlank()) "检查更新" else "重新检查")
                }
                TextButton({ open(offer?.page ?: RELEASES) }) {
                    Text("发布页")
                    Spacer(Modifier.width(5.dp))
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp))
                }
            }
            if (offer == null) Note("手动检查时会连接 GitHub。不会自动下载或安装。")
            if (message.isNotBlank()) Note(message, Warning)
        }
        if (offer != null) {
            PanelBox {
                Section("Android ${offer.version}")
                val apk = offer.recommended
                Note(apk.name)
                Button({ open(offer.download) }, Modifier.fillMaxWidth(), enabled = !busy) {
                    val kind = if (apk.armOnly) "手机包" else "通用包"
                    Text("浏览器下载$kind · ${apk.size.sizeLabel()}")
                }
                if (apk.sha256 != null) HashValue("发布文件 SHA-256", apk.sha256)
                else Note("此发布记录未附 SHA-256，请从可信来源另行核对。", Warning)
            }
        }
        PanelBox(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Section("核对本地 APK")
            Note(
                if (offer == null) "可离线检查包名、签名证书、版本和架构。仅在本机读取所选文件。"
                else "选择刚下载的文件，对照签名证书、版本、架构和发布记录。"
            )
            if (inspecting) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Note("正在核对 · 已读取 ${updates.processed.sizeLabel()}")
                OutlinedButton(updates::cancel) { Text("取消核对") }
            } else {
                updates.review?.let { result ->
                    val color = when (result.status) {
                        ApkStatus.Verified -> Good
                        ApkStatus.Same -> Accent
                        ApkStatus.Local, ApkStatus.Older -> Warning
                        else -> Bad
                    }
                    HorizontalDivider(color = Hair)
                    Label(result.status.title, color)
                    if (result.version.isNotEmpty()) Note("${result.version} · ${result.size.sizeLabel()}")
                    Note(result.detail)
                    HashValue("本地文件 SHA-256", result.sha256)
                    if (result.status == ApkStatus.Local || result.status == ApkStatus.Same)
                        CompareHash(result.sha256)
                }
                if (updates.fileError.isNotEmpty()) Note(updates.fileError, Warning)
                if (pickerError) Note("无法打开系统文件选择器。", Warning)
                OutlinedButton({
                    try {
                        message = ""
                        pickerError = false
                        picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
                    } catch (_: Exception) {
                        pickerError = true
                    }
                }, enabled = !busy) {
                    Icon(Icons.Outlined.FolderOpen, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(if (updates.review == null) "选择 APK" else "重新选择 APK")
                }
            }
        }
    }
}

@Composable
private fun CompareHash(actual: String) {
    var value by remember(actual) { mutableStateOf("") }
    val expected = expectedApkHash(value)
    OutlinedTextField(
        value, { value = it.take(257) },
        label = { Text("比对 SHA-256（可选）") },
        placeholder = { Text("粘贴校验值或 .sha256 文件内容") },
        modifier = Modifier.fillMaxWidth(),
        minLines = 1, maxLines = 4,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        isError = value.isNotBlank() && expected != actual,
    )
    if (value.isNotBlank()) when {
        expected == null -> Note("请粘贴 64 位十六进制值，或仅含一个 APK 的校验行。", Warning)
        expected != actual -> Note("与输入的校验值不符，请停止安装。", Bad)
        else -> Note("与输入的校验值一致。请确认校验值来自可信来源。", Good)
    }
}

@Composable
private fun HashValue(title: String, digest: String) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Note(title, Modifier.weight(1f))
            IconButton({ copyText(context, digest) }) {
                Icon(Icons.Outlined.ContentCopy, "复制$title", Modifier.size(18.dp), tint = Accent)
            }
        }
        Text(digest, fontFamily = Mono, fontSize = 12.sp, lineHeight = 17.sp)
    }
}
