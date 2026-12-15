package dev.serverloom.android

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FileWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument
        get() = InstrumentationRegistry.getInstrumentation()

    private lateinit var vm: LoomModel
    private val files
        get() = vm.files

    private fun ui(block: () -> Unit) = instrument.runOnMainSync(block)

    private fun waitFor(block: () -> Boolean) {
        compose.waitUntil(15000) {
            var result = false
            ui { result = block() }
            result
        }
    }

    private fun checkChanged() {
        waitFor { !files.busy }
        assertNull(files.message, files.change)
        assertTrue(files.message, files.message.startsWith("已"))
    }

    private fun snap(name: String) {
        compose.waitForIdle()
        instrument.waitForIdleSync()
        android.os.SystemClock.sleep(360)
        val shot = instrument.uiAutomation.takeScreenshot() ?: return
        val scaled = Bitmap.createScaledBitmap(shot, 432, 432 * shot.height / shot.width, true)
        File(instrument.targetContext.filesDir, "qa-${name}Small.png").outputStream().use {
            scaled.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        shot.recycle()
        scaled.recycle()
    }

    @Test
    fun uploadEditRenameAndReadBack() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        check(vm.inventory.hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        val data = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
        val sample = vm.vault.preview(data, " 手机互通 Synthetic 2026 ", Inventory()).first().host
        val old = vm.inventory.hosts.find { it.user == "editor" }
        val editor = old ?: sample.copy(user = "editor", name = "files-lab")
        if (old == null) {
            ui { vm.saveHost(editor, "") }
            waitFor { !vm.writing }
        }
        assertTrue(vm.error, vm.current(editor))
        try {
            ui { vm.files.open(editor) }
            waitFor { !files.busy }
            assertNotNull(files.message, files.folder)
            val folder = "demo-" + newId().take(6)
            compose.onNodeWithText("新建目录").performClick()
            compose.onNodeWithText("名称").performTextInput(folder)
            compose.onNodeWithText("核对变更").performClick()
            compose.onNodeWithText("确认新建目录").performClick()
            checkChanged()
            assertTrue(files.folder!!.rows.any { it.name == folder })
            ui { files.list("/$folder") }
            waitFor { !files.busy }
            val ctx = instrument.targetContext
            val uri =
                ctx.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, "fixture-$folder.txt")
                        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    },
                )!!
            val body = "fixture=true\nperiod=30\n"
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(body.toByteArray()) }
            ui {
                files.beginPick()
                files.picked(uri)
            }
            waitFor { !files.busy }
            assertNotNull(files.message, files.change)
            ui { files.revise(files.change!!.copy(name = "status.txt")) }
            compose.onNodeWithText("核对变更").performClick()
            compose.onNodeWithText("确认上传文件").performClick()
            checkChanged()
            assertTrue(files.message, files.message.contains("SHA-256"))
            compose.onNodeWithText("status.txt").performClick()
            waitFor { !files.busy }
            assertEquals(body, files.text?.text)
            compose.onNodeWithText("跟随末尾").performClick()
            waitFor { files.following && files.followedAt > 0 }
            val first = files.followedAt
            waitFor { !files.following || files.followedAt > first }
            assertTrue(files.message, files.following)
            assertEquals(body, files.text?.text)
            compose.onNodeWithText("停止跟随").performClick()
            waitFor { !files.busy && !files.following }
            compose.onNodeWithText("筛选行").performClick()
            compose.onNodeWithText("按关键词筛选本段").performTextInput("PERIOD")
            compose.onNodeWithText("period=30").assertExists()
            compose.onNodeWithText("诊断草稿").performClick()
            compose.onNodeWithText("生成仅对话草稿").assertIsDisplayed()
            compose.onNodeWithContentDescription("关闭").performClick()
            compose.onNodeWithText("结束筛选").performClick()
            compose.onNodeWithText("编辑").performClick()
            val newBody = "fixture=true\nperiod=60\n"
            compose.onNodeWithText("查找替换").performScrollTo().performClick()
            compose.onNodeWithText("查找文本").performScrollTo().performTextInput("period=30")
            compose.onNodeWithText("替换为").performScrollTo().performTextInput("period=60")
            compose.onNodeWithText("全部替换").performScrollTo().performClick()
            assertEquals(newBody, files.change?.content)
            compose.onNodeWithText("撤销替换").performScrollTo().performClick()
            assertEquals(body, files.change?.content)
            assertFalse(files.drafts.enabled)
            compose.onNodeWithText("本机加密草稿").performScrollTo().performClick()
            compose.onNodeWithText("全部替换").performScrollTo().performClick()
            waitFor { files.drafts.saved }
            val stored = runBlocking { DraftStore(ctx).list() }.single { it.dir == "/$folder" }
            assertEquals(newBody, stored.body)
            val cipher =
                File(ctx.noBackupFilesDir, "$FILE_DRAFTS.vault").readBytes().decodeToString()
            assertFalse(cipher.contains(folder))
            assertFalse(cipher.contains("period=60"))
            assertFalse(cipher.contains(newBody.toByteArray().b64()))
            ui { vm.lock() }
            waitFor { files.change == null && !files.drafts.enabled && vm.interactive }
            ui { files.open(editor) }
            waitFor { !files.busy }
            ui { files.list("/$folder") }
            waitFor { !files.busy }
            compose.onNodeWithText("status.txt").performClick()
            waitFor { !files.busy }
            assertEquals(body, files.text?.text)
            compose.onNodeWithText("编辑").performClick()
            compose.onNodeWithText("恢复草稿").performScrollTo().performClick()
            compose.waitUntil(6000) {
                compose
                    .onAllNodes(hasText("status.txt") and hasClickAction())
                    .fetchSemanticsNodes()
                    .size == 1
            }
            compose.onNode(hasText("status.txt") and hasClickAction()).performClick()
            compose.onNodeWithText("载入本机草稿").assertExists()
            snap("file-restore")
            compose.onNodeWithText("载入本机草稿").performClick()
            assertEquals(newBody, files.change?.content)
            assertEquals(body, files.text?.text)
            compose.onNodeWithText("核对变更").performClick()
            compose.onNodeWithText("首处差异 · 第 2 行，第 8 列", substring = true).assertExists()
            snap("file-review")
            compose.onNodeWithText("备份并替换").performClick()
            checkChanged()
            assertFalse(runBlocking { DraftStore(ctx).list() }.any { it.id == stored.id })
            val backup = files.folder!!.rows.single { it.name.endsWith(".bak") }
            snap("file-write")
            ui { files.show(backup, 0) }
            waitFor { !files.busy }
            assertEquals(body, files.text?.text)
            ui { files.back() }
            compose.onNodeWithContentDescription("更多操作 status.txt").performClick()
            compose.onNodeWithText("重命名").performClick()
            compose.onNodeWithText("新名称").performTextReplacement("job.ini")
            compose.onNodeWithText("核对变更").performClick()
            compose.onNodeWithText("确认重命名").performClick()
            checkChanged()
            compose.onNodeWithText("job.ini").performClick()
            waitFor { !files.busy }
            assertEquals(newBody, files.text?.text)
            ui {
                files.back()
                files.begin(FileAction.Create)
                files.revise(files.change!!.copy(name = "job.ini", content = "collision"))
                files.enableDraft(files.change!!)
                files.commit(files.change!!)
            }
            waitFor { !files.busy }
            assertTrue(files.message, files.message.contains("已存在"))
            assertEquals("collision", files.change?.content)
            waitFor { files.drafts.saved }
            val conflict = runBlocking { DraftStore(ctx).list() }.single { it.dir == "/$folder" }
            assertEquals("collision", conflict.body)
            ui {
                files.revise(null)
                vm.navigate(Page.Settings)
            }
            compose.onNodeWithText("管理文件草稿").performScrollTo().assertIsDisplayed()
            snap("draft-settings")
            compose.onNodeWithText("管理文件草稿").performClick()
            snap("draft-library")
            compose.onNodeWithText("本机文件草稿").assertExists()
            val chosen =
                hasText("job.ini") and hasText(conflict.dir, substring = true) and hasClickAction()
            compose.waitUntil(6000) {
                compose.onAllNodes(chosen).fetchSemanticsNodes().size == 1
            }
            compose.onNode(chosen).performClick()
            compose.onNodeWithText(conflict.path).assertExists()
            compose.onNodeWithText("collision").assertExists()
            compose.onNodeWithText("移除").performClick()
            compose.onNodeWithText("确认移除").performClick()
            compose.waitUntil(6000) {
                runBlocking { DraftStore(ctx).list() }.none { it.id == conflict.id }
            }
        } finally {
            ui {
                files.close()
                if (old == null) vm.remove(editor)
            }
            waitFor { !vm.writing }
        }
    }
}
