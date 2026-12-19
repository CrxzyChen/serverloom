package dev.serverloom.android

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServiceWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var vm: LoomModel

    private fun ui(block: () -> Unit) = instrument.runOnMainSync(block)

    private fun waitFor(block: () -> Boolean) {
        compose.waitUntil(40_000) {
            var done = false
            ui { done = block() }
            done
        }
    }

    private fun snap(name: String) {
        compose.waitForIdle()
        instrument.waitForIdleSync()
        android.os.SystemClock.sleep(360)
        val bitmap = instrument.uiAutomation.takeScreenshot() ?: return
        val preview = Bitmap.createScaledBitmap(bitmap, 432, 432 * bitmap.height / bitmap.width, true)
        File(instrument.targetContext.filesDir, "qa-${name}Small.png").outputStream().use {
            preview.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        preview.recycle()
        bitmap.recycle()
    }

    @Test fun foregroundQueryAndIsolation() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        check(vm.inventory.hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        if (vm.inventory.hosts.isEmpty()) {
            val data = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
            for (row in vm.vault.preview(data, " 手机互通 Synthetic 2026 ", Inventory())) {
                ui { vm.saveHost(row.host, "") }
                waitFor { !vm.writing }
            }
        }
        val monitor = vm.services
        val docker = ServiceKind.Docker
        val system = ServiceKind.Systemd
        fun start(user: String): ServiceReading {
            val host = vm.inventory.hosts.single { it.user == user }
            ui { vm.navigate(Page.Overview, host) }
            compose.onNodeWithText("服务状态").performScrollTo().performClick()
            waitFor { !monitor.busy && (monitor.error.isNotEmpty() || monitor.reading != null) }
            assertNull(monitor.prior)
            assertFalse(monitor.auto)
            return checkNotNull(monitor.reading) { monitor.error }
        }
        val first = start("demo")
        assertEquals(4, first.sources.getValue(docker).items.size)
        assertEquals(4, first.sources.getValue(system).items.size)
        compose.onNodeWithText("jobs-worker").assertIsDisplayed()
        compose.onNodeWithText("sync-worker.service").assertIsDisplayed()
        snap("services")
        compose.onNodeWithText("Docker").performClick()
        compose.onNodeWithText("sync-worker.service").assertDoesNotExist()
        compose.onNodeWithText("2fde40ca2fde", substring = true).assertExists()
        compose.onNodeWithText("刷新").performClick()
        waitFor { !monitor.busy && monitor.prior == first }
        compose.onNodeWithText("变化 1").performClick()
        compose.onNodeWithText("edge-api").assertIsDisplayed()
        compose.onNodeWithText("jobs-worker").assertDoesNotExist()
        snap("services-change")
        compose.onNodeWithText("全部 4").performClick()
        compose.onNodeWithContentDescription("搜索服务").performClick()
        compose.onNodeWithText("名称、容器 ID 或状态").performTextInput("JOBS")
        compose.onNodeWithText("jobs-worker").assertExists()
        compose.onNodeWithText("edge-api").assertDoesNotExist()
        compose.onNodeWithContentDescription("收起服务搜索").performClick()
        compose.onNodeWithText("每 30 秒刷新").performClick()
        val last = monitor.reading
        compose.mainClock.advanceTimeBy(30_100)
        waitFor { monitor.prior == last && !monitor.busy }
        assertTrue(monitor.auto)
        ui {
            monitor.refresh()
            monitor.cancel()
            assertFalse(monitor.busy)
            assertFalse(monitor.auto)
        }
        compose.onNodeWithText("已取消查询").assertExists()
        compose.onNodeWithContentDescription("关闭服务状态").performClick()
        assertNull(monitor.reading)
        assertNull(monitor.owner)
        val limited = start("limited")
        assertEquals("denied", limited.sources.getValue(docker).state)
        assertTrue(limited.sources.getValue(system).complete)
        compose.onNodeWithText("权限不足").assertExists()
        compose.onNodeWithText("sync-worker.service").assertIsDisplayed()
        compose.onNodeWithText("private-fixture", substring = true).assertDoesNotExist()
        snap("services-denied")
        assertEquals("absent", start("missing").sources.getValue(docker).state)
        val large = start("legacy").sources.getValue(system)
        assertTrue(large.partial)
        assertEquals(512, large.items.size)
        compose.onNodeWithText("systemd").performClick()
        compose.onNodeWithText("最多显示 512 项", substring = true).assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(510)
        compose.onNodeWithContentDescription("返回服务筛选").assertIsDisplayed().performClick()
        compose.onNodeWithText("全部 512").assertIsDisplayed()
        compose.onNodeWithText("刷新").performClick()
        waitFor { !monitor.busy && monitor.prior != null }
        compose.onNodeWithText("变化 0").assertExists()
        assertTrue(start("clock").sources.getValue(system).skew)
        ui {
            monitor.auto = true
            monitor.refresh()
            vm.pause()
            vm.resume()
        }
        compose.waitForIdle()
        assertNull(monitor.owner)
        assertNull(monitor.prior)
        assertNull(monitor.reading)
        assertFalse(monitor.auto)
        assertFalse(monitor.busy)
    }
}
