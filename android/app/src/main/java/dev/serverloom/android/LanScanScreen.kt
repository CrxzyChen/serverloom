package dev.serverloom.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun LanScanScreen(vm: LoomModel) {
    BackHandler { vm.clearImport() }
    Top("扫一扫", vm.target?.let { "仅补充「" + it.name + "」的私钥" } ?: "从局域网迁移服务器", vm::clearImport)
    Column(
        Modifier.fillMaxSize().phoneVertical(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (vm.previewBusy) {
            PanelBox {
                Symbol(Icons.Outlined.Lock)
                if (vm.pairingCode.isEmpty()) {
                    Section("正在核验电脑身份")
                } else {
                    Section("请核对两端的数字")
                    Text(
                        vm.pairingCode.chunked(3).joinToString(" "),
                        fontSize = 34.sp, fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.sp, color = Accent,
                    )
                    Note("数字一致时，在电脑上点「确认发送」。不一致请立即取消。")
                    Note("请保持本页开启。接收后需预览并确认，才会保存到手机。")
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            OutlinedButton(vm::clearImport, Modifier.fillMaxWidth()) { Text("取消迁移") }
        } else {
            PanelBox {
                Symbol(Icons.Outlined.QrCodeScanner)
                Section("扫描电脑上的迁移二维码")
                Note("在同一局域网的巡燕桌面版打开「迁移到我的设备」，选择「扫码迁移到手机」。")
            }
            LanCamera(vm::receiveMigration)
            OutlinedButton(vm::clearImport, Modifier.fillMaxWidth()) { Text("改用 .servers 文件") }
        }
    }
}

@Composable
private fun LanCamera(onScan: (String) -> Unit) {
    val context = LocalContext.current
    val permissions = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 37) add(LOCAL_NETWORK_PERMISSION)
        }
    }
    fun missing() = permissions.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    var needed by remember { mutableStateOf(missing()) }
    var failed by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        needed = missing()
    }
    LifecycleResumeEffect(Unit) {
        needed = missing()
        onPauseOrDispose {}
    }
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) || failed) {
        Note("无法使用相机。请检查相机是否被占用，或改用加密连接包。", Warning)
        if (failed) TextButton({ failed = false }) { Text("重试相机") }
    } else if (needed.isNotEmpty()) {
        val label = when {
            needed.size > 1 -> "相机和局域网"
            Manifest.permission.CAMERA in needed -> "相机"
            else -> "局域网"
        }
        Note("扫码需要" + label + "权限。画面只在手机上识别，不保存照片。")
        Button({ request.launch(needed.toTypedArray()) }, Modifier.fillMaxWidth()) { Text("允许访问$label") }
        TextButton({
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + context.packageName).toUri()))
        }) { Text("前往应用权限设置") }
    } else {
        CameraPreview(onScan) { failed = true }
        Note("请将完整二维码放入取景框。不要扫描他人转发的图片。")
    }
}

@Composable
private fun CameraPreview(onScan: (String) -> Unit, onFailure: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    AndroidView(
        factory = { view },
        modifier = Modifier.widthIn(max = 348.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)),
    )
    DisposableEffect(view, owner) {
        val main = ContextCompat.getMainExecutor(context)
        val executor = Executors.newSingleThreadExecutor()
        val active = AtomicBoolean(true)
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        var provider: ProcessCameraProvider? = null
        var state: LiveData<CameraState>? = null
        val observer = Observer<CameraState> {
            if (it.error != null && active.getAndSet(false)) onFailure()
        }
        val decoder = QRCodeReader()
        var lastFrame = -1L
        analysis.setAnalyzer(executor) { frame ->
            try {
                if (!active.get()) return@setAnalyzer
                val now = android.os.SystemClock.elapsedRealtime()
                if (lastFrame >= 0 && now - lastFrame < 140) return@setAnalyzer
                lastFrame = now
                val value = readFrame(frame, decoder) ?: return@setAnalyzer
                main.execute { if (active.getAndSet(false)) onScan(value) }
            } catch (_: Exception) {
                main.execute { if (active.getAndSet(false)) onFailure() }
            } finally {
                frame.close()
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!active.get()) return@addListener
            try {
                val cameras = future.get()
                provider = cameras
                val selector = if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                    CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                val camera = cameras.bindToLifecycle(owner, selector, preview, analysis)
                state = camera.cameraInfo.cameraState
                state?.observe(owner, observer)
            } catch (_: Exception) {
                if (active.getAndSet(false)) onFailure()
            }
        }, main)
        onDispose {
            active.set(false)
            state?.removeObserver(observer)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }
}

private fun readFrame(frame: ImageProxy, decoder: QRCodeReader): String? {
    val plane = frame.planes.first()
    val luminance = plane.buffer.duplicate()
    val width = frame.width
    val height = frame.height
    if (plane.pixelStride != 1 || plane.rowStride < width) return null
    val offset = luminance.position()
    val bytes = ByteArray(width * height)
    try {
        for (row in 0 until height) {
            luminance.position(offset + row * plane.rowStride)
            luminance.get(bytes, row * width, width)
        }
        return decodeMigrationQr(bytes, width, height, decoder)
    } finally {
        bytes.fill(0)
    }
}

internal fun decodeMigrationQr(luma: ByteArray, width: Int, height: Int, decoder: QRCodeReader = QRCodeReader()): String? {
    val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
    return try {
        decoder.decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: ReaderException) {
        null
    } finally {
        decoder.reset()
    }
}
