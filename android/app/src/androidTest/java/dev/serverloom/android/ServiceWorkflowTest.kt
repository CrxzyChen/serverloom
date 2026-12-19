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
        val follows = monitor.follows
        fun pin(user: String, service: String) {
            start(user)
            waitFor { follows.ready }
            val target = vm.inventory.hosts.single { it.user == user }.binding()
            if (follows.book.rows.none { it.target == target && it.name == service }) {
                compose.onNodeWithContentDescription("关注 $service").performScrollTo().performClick()
                waitFor { !follows.saving && follows.book.rows.any { it.target == target && it.name == service } }
            }
            compose.onNodeWithContentDescription("取消关注 $service").assertIsDisplayed()
            compose.onNodeWithContentDescription("关闭服务状态").performClick()
        }
        pin("demo", "jobs-worker")
        pin("demo", "sync-worker.service")
        pin("limited", "sync-worker.service")
        val saved = ServiceBook.read(Vault(instrument.targetContext, SERVICE_VAULT).load())
        assertEquals(3, saved.rows.size)
        ui {
            vm.navigate(Page.Fleet)
            vm.group = null
            vm.pause()
            vm.resume()
            follows.load()
        }
        waitFor { follows.ready }
        assertEquals(saved, follows.book)
        compose.onNodeWithText("关注服务").performClick()
        compose.onNodeWithText("待核对 3").assertIsDisplayed()
        compose.onNodeWithText("刷新 · 2 台").performClick()
        waitFor { !follows.running && follows.live.size == 2 }
        compose.onNodeWithText("异常 3").assertIsDisplayed()
        compose.onNodeWithText("待核对 0").performClick()
        compose.onNodeWithText("刷新 · 0 台").assertIsNotEnabled()
        compose.onNodeWithText("全部 3").performClick()
        compose.onNodeWithContentDescription("变化记录 jobs-worker edge-01").performClick()
        compose.onNodeWithText("开始关注 · 异常退出").performScrollTo().assertIsDisplayed()
        snap("following")
        // Use a real periodic work request. The first failed sample remains
        // unconfirmed. Foreground refresh and process-local reads cannot open it.
        fun monitored() = follows.book.rows.single { it.name == "jobs-worker" }.watch
        if (monitored()?.enabled == true) {
            if (monitored()?.maintenance(nowSeconds()) == true) {
                compose.onNodeWithText("管理静默").performScrollTo().performClick()
                compose.onNodeWithText("确认结束静默").performClick()
                waitFor { !follows.saving && monitored()?.quietUntil == 0L }
            }
            compose.onNodeWithText("暂停监控").performScrollTo().performClick()
            waitFor { !follows.saving && monitored()?.enabled == false }
        }
        val enable = if (monitored() == null) "开启监控" else "继续监控"
        compose.onNodeWithText(enable).performScrollTo().performClick()
        compose.onNodeWithText("开启后台监控").assertIsDisplayed()
        snap("monitor-consent")
        compose.onNodeWithText("取消").performClick()
        assertTrue(follows.book.activeWatches.isEmpty())
        compose.onNodeWithText(enable).performScrollTo().performClick()
        compose.onNodeWithText("仅记录").performClick()
        waitFor { !follows.saving && monitored()?.enabled == true && (monitored()?.pendingAt ?: 0) > 0 }
        val prior = monitored()
        assertFalse(prior!!.notify)
        assertTrue(prior.events.isEmpty())
        compose.onNodeWithText("异常待确认 1/2").performScrollTo().assertIsDisplayed()
        snap("monitor-pending")
        compose.onNodeWithText("上次有效读数", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("监控历史").performScrollTo().performClick()
        compose.onNodeWithText("7 天").performScrollTo().performClick()
        compose.onNodeWithContentDescription("检查时段 28 ·", substring = true).performScrollTo().performClick()
        compose.onNodeWithText(prior.checkedAt.moment() + " · 异常读数").performScrollTo().assertIsDisplayed()
        snap("monitor-history")
        compose.onNodeWithText("24 小时").performScrollTo().performClick()
        compose.onNodeWithContentDescription("检查时段 24 ·", substring = true).assertExists()
        compose.onNodeWithText("监控历史").performScrollTo().performClick()
        compose.onNodeWithText("刷新 · 2 台").performClick()
        waitFor { !follows.running && follows.live.size == 2 }
        assertEquals(prior, monitored())
        compose.onNodeWithText("开启通知").performScrollTo().performClick()
        waitFor { !follows.saving && monitored()?.notify == true }
        compose.onNodeWithText("维护静默").performScrollTo().performClick()
        compose.onNodeWithText("此主机当前监控项").performScrollTo().performClick()
        compose.onNodeWithText("30 分钟").performClick()
        snap("monitor-quiet")
        compose.onNodeWithText("确认维护静默").performClick()
        waitFor { !follows.saving && monitored()?.maintenance(nowSeconds()) == true }
        assertEquals(prior.checkedAt, monitored()!!.checkedAt)
        assertEquals(1800L, monitored()!!.let { it.quietUntil - it.quietFrom })
        compose.onNodeWithText("管理静默").performScrollTo().performClick()
        compose.onNodeWithText("确认结束静默").performClick()
        waitFor { !follows.saving && monitored()?.quietUntil == 0L }
        fun top() {
            if (compose.onAllNodesWithContentDescription("返回关注筛选").fetchSemanticsNodes().isNotEmpty())
                compose.onNodeWithContentDescription("返回关注筛选").performClick()
            compose.waitForIdle()
        }
        top()
        compose.onNodeWithContentDescription("后台诊断").performScrollTo().performClick()
        compose.waitUntil(15000) { compose.onAllNodesWithText("WorkManager ·", substring = true)
            .fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("默认网络 · 已连接").assertExists()
        if (Build.VERSION.SDK_INT >= 37) compose.onNodeWithText("局域网权限 · ", substring = true).assertExists()
        compose.onNodeWithText("应用后台限制", substring = true).assertExists()
        snap("monitor-doctor")
        compose.onNodeWithText("关闭诊断").performClick()
        assertEquals(prior.checkedAt, monitored()!!.checkedAt)
        compose.onNodeWithText("暂停监控").performScrollTo().performClick()
        waitFor { !follows.saving && monitored()?.enabled == false }
        assertEquals(0L, monitored()!!.pendingAt)
        assertTrue(ServiceMonitoring.read(vm.app).activeWatches.isEmpty())
        compose.onNodeWithText("继续监控").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("取消关注").performScrollTo().performClick()
        compose.onNodeWithText("保留").performClick()
        assertEquals(3, follows.book.rows.size)
        compose.onNodeWithText("取消关注").performClick()
        compose.onNodeWithText("确认取消关注").performClick()
        waitFor { follows.book.rows.size == 2 }
        top()
        compose.onNodeWithContentDescription("批量管理").performScrollTo().performClick()
        compose.onNodeWithText("启用仅记录").performClick()
        compose.onNodeWithText("已选 2 台 · 2 项").assertIsDisplayed()
        compose.onNodeWithText("取消全选").performScrollTo().performClick()
        compose.onNodeWithText("确认启用仅记录").assertIsNotEnabled()
        compose.onNodeWithText("全选").performClick()
        snap("monitor-batch")
        compose.onNodeWithText("确认启用仅记录").performClick()
        waitFor { !follows.saving && follows.book.activeWatches.size == 2 }
        assertTrue(follows.book.activeWatches.all { it.watch?.notify == false })
        compose.onNodeWithText("监控中 2").assertExists()
        compose.onNodeWithContentDescription("批量管理").performClick()
        compose.onNodeWithText("开启通知").performScrollTo().performClick()
        compose.onNodeWithText("确认开启通知").performClick()
        waitFor { !follows.saving && follows.book.activeWatches.count { it.watch?.notify == true } == 2 }
        compose.onNodeWithContentDescription("批量管理").performClick()
        compose.onNodeWithText("确认暂停监控").performClick()
        waitFor { !follows.saving && follows.book.activeWatches.isEmpty() }
        compose.onNodeWithContentDescription("关闭关注服务").performClick()
        compose.onNodeWithContentDescription("筛选已暂停 2 项").performScrollTo().performClick()
        compose.onNodeWithText("刷新 · 2 台").assertIsDisplayed()
        compose.waitUntil(10000) { compose.onAllNodes(
            hasContentDescription("筛选已暂停 2 项") and isSelected()).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("搜索关注服务").performClick()
        compose.onNodeWithText("主机、服务或容器 ID").performTextInput("batch")
        compose.onNodeWithText("刷新 · 1 台").assertIsDisplayed()
        ui {
            follows.refresh(vm.inventory.hosts)
            vm.pause()
            vm.resume()
        }
        waitFor { !follows.running }
        assertTrue(follows.live.isEmpty())
        compose.onNodeWithContentDescription("关闭关注服务").performClick()
        assertEquals(2, ServiceBook.read(Vault(instrument.targetContext, SERVICE_VAULT).load()).rows.size)
    }
}
