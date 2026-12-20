package dev.serverloom.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class ApkIdentity(
    val id: String,
    val version: String,
    val code: Long,
    val signers: Set<String>,
    val debug: Boolean,
)

internal data class ApkDetails(
    val identity: ApkIdentity,
    val size: Long,
    val sha256: String,
    val abis: Set<String>,
    val minSdk: Int,
)

internal enum class ApkStatus(val title: String) {
    Verified("与发布文件和当前签名一致"),
    Local("应用与签名一致，待核对发布摘要"),
    Same("与当前版本相同"),
    Older("所选版本过旧"),
    DifferentApp("应用包名不符"),
    Signer("签名证书不符"),
    Invalid("无法核验安装包"),
    Unsupported("此安装包不适合本机"),
    Version("版本信息不一致"),
    Digest("与发布文件不符"),
}

internal data class ApkReview(
    val status: ApkStatus,
    val detail: String,
    val sha256: String,
    val size: Long,
    val version: String = "",
)

// Accept a bare value or one line copied from a published .sha256 sidecar.
// Never accept a partial match, multiple entries or arbitrary surrounding text.
internal fun expectedApkHash(value: String): String? {
    if (value.length > 256) return null
    val line = value.trim()
    val match = Regex("""(?:sha256:)?([A-Fa-f0-9]{64})(?:[ \t]+\*?[^\s/\\]+\.apk)?""").matchEntire(line)
    return match?.groupValues?.get(1)?.lowercase()
}

internal fun reviewApk(
    current: ApkIdentity,
    file: ApkDetails,
    abi: String,
    sdk: Int,
    release: AndroidRelease?,
): ApkReview {
    val apk = file.identity
    fun stop(status: ApkStatus, reason: String) = ApkReview(status, reason, file.sha256, file.size)
    if (apk.id != current.id || (apk.debug && !current.debug))
        return stop(ApkStatus.DifferentApp, "请选择当前应用的安装包。不要卸载现有版本。")
    if (current.signers.isEmpty() || apk.signers != current.signers)
        return stop(ApkStatus.Signer, "请停止安装，从项目发布页重新获取 APK。")
    val version = AndroidVersion.parse(apk.version)
    val installed = AndroidVersion.parse(current.version)
    if (version == null || installed == null || apk.code <= 0)
        return stop(ApkStatus.Version, "无法确认版本号或构建号，请核对发布说明。")
    val label = "${apk.version} · 构建 ${apk.code}"
    fun result(status: ApkStatus, detail: String) =
        ApkReview(status, detail, file.sha256, file.size, label)
    // A downgrade remains a downgrade even if the old APK used a different native layout.
    if (apk.code < current.code || version < installed)
        return result(ApkStatus.Older, "请保留当前版本，避免降级或卸载后丢失本机数据。")
    if (abi !in file.abis || file.minSdk > sdk)
        return stop(ApkStatus.Unsupported, "请核对 Android 系统版本和处理器架构，优先尝试通用包。")
    if (apk.code == current.code && version == installed)
        return result(ApkStatus.Same, "包名、签名证书和版本号一致，无需覆盖安装。")
    if (apk.code == current.code || version == installed || (release != null && release.version != apk.version))
        return result(ApkStatus.Version, "请核对所选 APK 是否对应本次更新的版本和构建号。")
    if (release != null) {
        val armOnly = file.abis == setOf("arm64-v8a")
        val asset = release.assets.singleOrNull { it.armOnly == armOnly }
        if (asset == null || asset.size != file.size || (asset.sha256 != null && asset.sha256 != file.sha256))
            return result(ApkStatus.Digest, "文件大小、架构或 SHA-256 与发布记录不一致，请停止安装。")
        if (asset.sha256 != null)
            return result(ApkStatus.Verified, "已核对 ${asset.name}。如需升级，请在文件管理器打开同一文件，由系统确认安装。")
    }
    return result(ApkStatus.Local, "请将下方 SHA-256 与可信来源的校验值逐字核对。未核对前请勿安装。")
}

private fun PackageInfo.identity(): ApkIdentity {
    val certificates = signingInfo?.apkContentsSigners.orEmpty().map {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hexString()
    }
    return ApkIdentity(
        packageName,
        versionName.orEmpty(),
        longVersionCode,
        certificates.toSet(),
        (requireNotNull(applicationInfo).flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
    )
}

internal fun InputStream.copyApk(
    destination: OutputStream,
    limit: Long = APK_LIMIT,
    progress: (Long) -> Unit,
): Pair<Long, String> {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128 * 1024)
    var size = 0L
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        require(n > 0 && n <= limit - size) { "文件读取异常或超过 384 MiB" }
        destination.write(buffer, 0, n)
        hash.update(buffer, 0, n)
        size += n
        progress(size)
    }
    require(size > 0) { "所选文件为空" }
    return size to hash.digest().hexString()
}

private val reviewLock = Mutex()

// Parse the same private snapshot that was hashed. The selected document can
// be a pipe or a cloud document and might change if opened a second time.
@Suppress("DEPRECATION")
internal suspend fun inspectApk(
    context: Context,
    uri: Uri,
    abi: String,
    release: AndroidRelease?,
    progress: (Long) -> Unit,
): ApkReview = withContext(Dispatchers.IO) {
    require(uri.scheme == "content") { "请从系统文件选择器选择 APK" }
    reviewLock.withLock {
        val snapshot = File(context.cacheDir, "selected-update.apk")
        try {
            val (size, digest) =
                requireNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r")).use { descriptor ->
                    require(descriptor.length <= APK_LIMIT) { "所选文件超过 384 MiB" }
                    descriptor.createInputStream().use { input ->
                        snapshot.outputStream().use { output ->
                            input.copyApk(output) { count ->
                                ensureActive()
                                progress(count)
                            }
                        }
                    }
                }
            ensureActive()
            val manager = context.packageManager
            val installed = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            // Some platform parsers (including Android 10) only collect the
            // certificates if GET_SIGNATURES is also set. Compare exclusively
            // signingInfo.apkContentsSigners, never the legacy first signer.
            val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
            val info = manager.getPackageArchiveInfo(snapshot.path, flags)
                ?: return@withLock ApkReview(
                    ApkStatus.Invalid, "系统无法核验 APK 的格式或签名，请从可信来源重新获取。", digest, size
                )
            ensureActive()
            val required = BuildConfig.CMR_LIBRARIES.split(',') + "libgojni.so"
            val abis = ZipFile(snapshot).use { zip ->
                setOf("arm64-v8a", "x86_64").filterTo(mutableSetOf()) { arch ->
                    required.all {
                        (zip.getEntry("lib/$arch/$it")?.size ?: 0) > 0
                    }
                }
            }
            val details = ApkDetails(info.identity(), size, digest, abis, requireNotNull(info.applicationInfo).minSdkVersion)
            reviewApk(installed.identity(), details, abi, Build.VERSION.SDK_INT, release)
        } finally {
            // This one app-owned scratch file never refers to the picked URI.
            if (snapshot.exists()) check(snapshot.delete()) { "未能释放应用内核对副本，请检查存储空间" }
        }
    }
}
