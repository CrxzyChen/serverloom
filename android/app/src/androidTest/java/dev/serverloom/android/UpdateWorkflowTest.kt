package dev.serverloom.android

import android.graphics.Bitmap
import android.os.Build
import android.provider.DocumentsContract
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun snapshot(name: String) {
        compose.waitForIdle()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(360)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val scaled = Bitmap.createScaledBitmap(image, 432, 432 * image.height / image.width, true)
        File(instrumentation.targetContext.filesDir, "qa-${name}Small.png").outputStream().use {
            scaled.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        image.recycle()
        scaled.recycle()
    }

    @Test fun channelCancellationAndOfflineReview() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomUpdates") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        val ctx = instrumentation.targetContext
        checkNotNull(ctx.getExternalFilesDir(null))
        lateinit var vm: LoomModel
        compose.runOnIdle { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        val updates = vm.updates
        fun waitFor(test: () -> Boolean) {
            compose.waitUntil(60_000) {
                var ok = false
                instrumentation.runOnMainSync { ok = test() }
                ok
            }
        }
        waitFor { vm.ready }
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("版本与更新").performScrollTo().performClick()
        waitFor { vm.page == Page.Updates }
        compose.runOnIdle { updates.chooseBeta(false); updates.chooseBeta(true) }
        compose.onNodeWithText("检查更新").assertIsEnabled()
        compose.onNodeWithText("选择 APK").assertIsEnabled()
        snapshot("updates")
        compose.onNodeWithText("接收 Beta 公测版").performClick()
        waitFor { !updates.includeBeta }
        assertFalse(ctx.getSharedPreferences("app-updates", 0).getBoolean("includeBeta", true))
        val blocked = CompletableDeferred<String>()
        compose.runOnIdle { updates.check { blocked.await() } }
        compose.onNodeWithText("取消检查").performClick()
        blocked.complete("[]")
        compose.runOnIdle {
            assertNull(updates.work)
            assertEquals(0, updates.checkedAt)
            updates.check { error("private/network/path") }
        }
        compose.onNodeWithText("重新检查").assertIsEnabled()
        assertFalse(updates.error.contains("private"))
        compose.runOnIdle { updates.check { "[]" } }
        waitFor { updates.checkedAt > 0 }
        compose.onNodeWithText("当前通道暂无适用更新", substring = true).assertExists()
        compose.onNodeWithText("接收 Beta 公测版").performClick()
        val current = checkNotNull(AndroidVersion.parse(BuildConfig.VERSION_NAME))
        val next = "${current.major}.${current.minor}.${current.patch + 1}-beta.1"
        val name = "NodeTern-Android-$next.apk"
        val link = "$RELEASES/download/v$next/$name"
        compose.runOnIdle {
            assertTrue(updates.includeBeta)
            assertEquals(0, updates.checkedAt)
            updates.check {
                """[{"draft":false,"prerelease":true,"tag_name":"v$next","assets":[
                   {"name":"$name","state":"uploaded","size":254372126,"browser_download_url":"$link",
                    "digest":"sha256:${bodyDigest("loopback-only")}"}
                ]}]"""
            }
        }
        waitFor { updates.offer != null || updates.error.isNotBlank() }
        assertEquals(link, updates.offer?.download)
        compose.onNodeWithText(name).assertExists()
        compose.onNodeWithContentDescription("复制发布文件 SHA-256").assertExists()
        snapshot("offer")
        compose.onNodeWithContentDescription("返回").performClick()
        waitFor { vm.page == Page.Settings }
        assertNull(updates.offer)
        compose.onNodeWithText("版本与更新").performScrollTo().performClick()
        waitFor { updates.cached }
        assertEquals(link, updates.offer?.download)
        compose.runOnIdle { updates.check { throw ReleaseLimit() } }
        waitFor { updates.cached && updates.error.isNotEmpty() }
        assertEquals(link, updates.offer?.download)
        compose.runOnIdle { updates.chooseBeta(false); updates.chooseBeta(true) }
        assertFalse(ctx.getSharedPreferences("app-updates", 0).contains("offer"))
        val root = File(ctx.cacheDir, "synthetic-trees")
        root.mkdirs()
        fun uri(file: File) = DocumentsContract.buildDocumentUri(ctx.packageName + ".testtree", file.name)
        val invalid = File(root, newId() + ".apk").apply { writeText("not an APK") }
        compose.runOnIdle { updates.inspect(uri(invalid)) }
        waitFor { updates.work == null }
        assertEquals(updates.fileError, ApkStatus.Invalid, updates.review?.status)
        val fixture = File(root, newId() + ".apk")
        File(ctx.applicationInfo.sourceDir).copyTo(fixture)
        compose.runOnIdle {
            updates.inspect(uri(fixture))
            updates.cancel()
            assertNull(updates.review)
            updates.inspect(uri(fixture))
        }
        waitFor { updates.work == null }
        assertEquals("API ${Build.VERSION.SDK_INT} ${updates.fileError}", ApkStatus.Same, updates.review?.status)
        assertEquals(fixture.length(), updates.review?.size)
        assertFalse(File(ctx.cacheDir, "selected-update.apk").exists())
        compose.onNodeWithText("与当前版本相同").assertExists()
        compose.onNodeWithContentDescription("复制本地文件 SHA-256").assertExists()
        snapshot("apk")
        val field = compose.onNode(hasSetTextAction())
        field.performScrollTo().performTextReplacement("0".repeat(64))
        compose.onNodeWithText("与输入的校验值不符", substring = true).assertExists()
        field.performTextReplacement(updates.review!!.sha256 + "  sample.apk")
        compose.onNodeWithText("与输入的校验值一致", substring = true).assertExists()
        compose.runOnIdle { vm.lock() }
        assertNull(updates.review)
        assertNull(updates.offer)
        assertNull(updates.work)
    }
}
