package dev.serverloom.android

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.*
import androidx.core.content.edit
import kotlinx.coroutines.*

internal enum class UpdateWork { Check, Review }

internal class AndroidUpdates(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)
    val abi = Build.SUPPORTED_64_BIT_ABIS.firstOrNull().orEmpty()
    var includeBeta by mutableStateOf(prefs.getBoolean("includeBeta", "-beta." in BuildConfig.VERSION_NAME))
        private set
    var work by mutableStateOf<UpdateWork?>(null)
        private set
    var offer by mutableStateOf<AndroidRelease?>(null)
        private set
    var checkedAt by mutableLongStateOf(0)
        private set
    var cached by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var review by mutableStateOf<ApkReview?>(null)
        private set
    var processed by mutableLongStateOf(0)
        private set
    var fileError by mutableStateOf("")
        private set
    private var job: Job? = null
    private var expiry: Job? = null

    fun restore() {
        if (work != null || offer != null) return
        val saved = prefs.getString("offer", null) ?: return
        val record = cachedOffer(saved, nowSeconds(), BuildConfig.VERSION_NAME, includeBeta, abi)
        if (record == null) {
            prefs.edit { remove("offer") }
            return
        }
        checkedAt = record.first
        offer = record.second
        cached = true
        scheduleExpiry()
    }

    private fun scheduleExpiry() {
        expiry?.cancel()
        expiry = scope.launch {
            delay((checkedAt + OFFER_LIFETIME - nowSeconds()).coerceIn(0, OFFER_LIFETIME) * 1000)
            prefs.edit { remove("offer") }
            offer = null
            cached = false
            checkedAt = 0
        }
    }

    fun chooseBeta(value: Boolean) {
        if (work != null || includeBeta == value) return
        close()
        includeBeta = value
        prefs.edit {
            remove("offer")
            putBoolean("includeBeta", value)
        }
    }

    fun check(fetch: suspend () -> String = ::readPublicReleases) {
        if (work != null) return
        close()
        work = UpdateWork.Check
        job = scope.launch {
            try {
                val json = fetch()
                offer = withContext(Dispatchers.Default) {
                    selectRelease(json, BuildConfig.VERSION_NAME, includeBeta, abi)
                }
                checkedAt = nowSeconds()
                val record = offer?.cacheEntry(checkedAt, BuildConfig.VERSION_NAME, includeBeta, abi)
                prefs.edit { putString("offer", record) }
                if (record != null) scheduleExpiry()
            } catch (_: ReleaseLimit) {
                if (isActive) error = "GitHub 暂时限制了访问，请稍后再试或打开发布页。"
            } catch (_: TimeoutCancellationException) {
                if (isActive) error = "检查超时，请检查网络后重试。"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive) error = "未能读取发布信息，请检查网络或稍后重试。"
            } finally {
                if (isActive) {
                    work = null
                    if (error.isNotEmpty()) restore()
                }
            }
        }
    }

    fun inspect(uri: Uri) {
        if (work != null) return
        review = null
        fileError = ""
        processed = 0
        work = UpdateWork.Review
        job = scope.launch {
            try {
                var next = 0L
                review = inspectApk(context, uri, abi, offer) { bytes ->
                    if (bytes >= next) {
                        next = bytes + 4 * 1024 * 1024
                        launch { if (work == UpdateWork.Review) processed = bytes }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) fileError =
                    if (e is IllegalArgumentException && e.message?.contains("384 MiB") == true)
                        "文件超过 384 MiB，请核对所选 APK。"
                    else "无法读取安装包，请检查文件、访问权限和本机剩余空间。"
            } finally {
                if (isActive) work = null
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        work = null
        processed = 0
    }

    fun close() {
        cancel()
        expiry?.cancel()
        expiry = null
        cached = false
        checkedAt = 0
        offer = null
        error = ""
        fileError = ""
        review = null
    }
}
