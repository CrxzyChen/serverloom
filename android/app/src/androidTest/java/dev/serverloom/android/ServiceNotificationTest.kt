package dev.serverloom.android

import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// Exercises real host-scoped system notifications after a seeded first
// observation. Use an isolated emulator with the local service fixture only.
@RunWith(AndroidJUnit4::class)
class ServiceNotificationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun parallelHostsRemainDistinctAndNavigationIsReadOnly() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        val instrument = InstrumentationRegistry.getInstrumentation()
        val ctx = instrument.targetContext
        val vm = ViewModelProvider(compose.activity)[LoomModel::class.java]
        fun waitFor(check: () -> Boolean) = compose.waitUntil(35_000) {
            var result = false
            instrument.runOnMainSync { result = check() }
            result
        }
        waitFor { vm.ready && vm.services.follows.ready }
        if (Build.VERSION.SDK_INT >= 33) instrument.uiAutomation.grantRuntimePermission(
            ctx.packageName, android.Manifest.permission.POST_NOTIFICATIONS,
        )
        val inventory = vm.inventory
        check(inventory.hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        val hosts = inventory.hosts.filter { it.user == "demo" || it.user == "limited" }
        val old = ServiceMonitoring.read(ctx)
        check(hosts.size == 2 && old.activeWatches.isEmpty())
        val now = nowSeconds() - 900
        val kind = ServiceKind.Systemd
        val id = "sync-worker.service"
        val service = ServiceItem(id, id, "failed", sub = "failed", load = "loaded", result = "exit-code")
        val source = ServiceSource("ok", listOf(service))
        val reading = ServiceReading(now, mapOf(kind to source))
        var initial = old
        for (host in hosts) {
            if (initial.rows.none { it.id == id && it.target == host.binding() })
                initial = initial.add(host.binding(), kind, id, reading, now)
        }
        val sample = ServiceBook(initial.rows.map { row ->
            if (row.id == id && hosts.any { it.binding() == row.target }) row.copy(
                watch = ServiceWatch().configure(MonitorMode.Notify, now).advance(row, source, now, newId())
            ) else row
        })
        assertEquals(2, sample.activeWatches.size)
        synchronized(ServiceMonitoring) { Vault(ctx, SERVICE_VAULT).save(sample.json()) }
        try {
            val failed = runCatching {
                ServiceMonitoring.writeInventory(ctx, Inventory()) { error("simulated inventory write failure") }
            }
            assertTrue(failed.isFailure)
            assertEquals(sample, ServiceMonitoring.read(ctx))
            runBlocking { assertTrue(ServiceMonitoring.run(ctx)) }
            val result = ServiceMonitoring.read(ctx)
            assertEquals(2,result.openWatches)
            val events = result.activeWatches.map { it.watch!!.events.single() }
            assertEquals(2, events.map { it.batch }.distinct().size)
            assertTrue(events.all { !it.recovery && it.delivery == "posted" })
            val notifications = ctx.getSystemService(NotificationManager::class.java)
            compose.waitUntil(10_000) { notifications.activeNotifications.count { it.id == 1051 } >= 2 }
            val notices = notifications.activeNotifications.filter { it.id == 1051 }
            assertTrue(notices.distinctBy { it.tag }.size >= 2)
            notices.forEach {
                val text = it.notification.extras.getCharSequence("android.text").toString()
                assertTrue(text.contains("1 项异常"))
                assertFalse(text.contains(id) || hosts.any { h -> text.contains(h.name) || text.contains(h.host) })
            }
            // An older foreground save must not erase an already posted receipt.
            assertEquals(result, ServiceMonitoring.saveForeground(ctx, initial))
            val selected = result.activeWatches.first()
            val batch = selected.watch!!.events.single().batch
            instrument.runOnMainSync {
                compose.activity.startActivity(Intent(compose.activity, MainActivity::class.java)
                    .setAction(OPEN_SERVICES).setIdentifier(batch).putExtra("batch",batch)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
            waitFor { vm.services.follows.noticeBatch == batch }
            compose.onNodeWithText("服务异常 · 运行失败").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("未恢复 2").assertExists()
            val name = selected.target.find(hosts)!!.name
            compose.onNodeWithContentDescription("变化记录 $id $name").assertExists()
            val before = ServiceMonitoring.read(ctx)
            compose.waitForIdle()
            android.os.SystemClock.sleep(380)
            val image = checkNotNull(instrument.uiAutomation.takeScreenshot())
            val preview = Bitmap.createScaledBitmap(image, 432, 432 * image.height/image.width, true)
            File(ctx.filesDir, "qa-monitor-noticeSmall.png").outputStream().use {
                preview.compress(Bitmap.CompressFormat.PNG,100,it)
            }
            preview.recycle()
            image.recycle()
            compose.onNodeWithContentDescription("关闭关注服务").performClick()
            assertEquals(before,ServiceMonitoring.read(ctx))
            assertFalse(Vault(ctx,SERVICE_VAULT).load().toString().contains("private-fixture"))
        } finally {
            for (row in ServiceMonitoring.read(ctx).activeWatches)
                ServiceMonitoring.configure(ctx,row,MonitorMode.Pause)
        }
    }
}
