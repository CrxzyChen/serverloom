package dev.serverloom.android

import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

// Requires a fresh dedicated AVD and a fresh loopback fixture. No calls to
// ServiceMonitoring.run, forced jobs, UI activity or clock changes.
@RunWith(AndroidJUnit4::class)
class ServicePeriodTest {
    @Test
    fun realPeriodicAlertDedupAndRecovery() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomServicePeriod") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        val instrument = InstrumentationRegistry.getInstrumentation()
        val ctx = instrument.targetContext
        val data = Vault(ctx, "inventory")
        check(!data.exists && !Vault(ctx, SERVICE_VAULT).exists)
        val input = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
        val host = data.preview(input, " 手机互通 Synthetic 2026 ", Inventory()).first().host.copy(user = "service-cycle")
        check(host.host == "127.0.0.1" && host.port == 34227 && host.unattended)
        val inventory = Inventory(hosts = listOf(host))
        Patrol.writeInventory(ctx, inventory) { data.save(inventory.json()) }
        if (Build.VERSION.SDK_INT >= 33) instrument.uiAutomation.grantRuntimePermission(
            ctx.packageName, android.Manifest.permission.POST_NOTIFICATIONS,
        )
        val manager = ctx.getSystemService(NotificationManager::class.java)
        val item = ServiceItem("edffa138".repeat(8), "edge-api", "running", "healthy")
        val kind = ServiceKind.Docker
        val now = nowSeconds()
        val reading = ServiceReading(now, mapOf(kind to ServiceSource("ok", listOf(item))))
        val book = ServiceBook().add(host.binding(), kind, item.id, reading, now)
        ServiceMonitoring.saveForeground(ctx, book)
        fun entry() = ServiceMonitoring.read(ctx).rows.single()
        fun state() = checkNotNull(entry().watch)
        fun notice() = manager.activeNotifications.firstOrNull { it.id == 1051 }
        val times = mutableListOf<Long>()
        try {
            ServiceMonitoring.configure(ctx, entry(), MonitorMode.Notify)
            runBlocking {
                repeat(5) { i ->
                    val before = times.lastOrNull() ?: 0L
                    withTimeout(if (i == 0) 100_000L else 29 * 60_000L) {
                        while (state().checkedAt <= before) delay(if (i == 0) 400L else 4500L)
                    }
                    val watch = state()
                    times += watch.checkedAt
                    println("Periodic service check ${i+1} at ${watch.checkedAt}, events ${watch.events.size}")
                    if (i > 0) assertTrue(times[i] - times[i-1] >= 14 * 60)
                    assertEquals(if (i < 3) "健康检查失败" else "运行正常", watch.status)
                    assertEquals(watch.checkedAt, watch.validAt)
                    assertEquals(if (i < 3) "b" else "g", watch.health?.state)
                    assertEquals(listOf("pending", "alert", "alert", "alert", "healthy")[i],
                        watch.category(watch.checkedAt))
                    assertEquals(i+1, watch.timeline(watch.checkedAt, 1).sumOf { bin ->
                        bin.points.count { it.code == "b" || it.code == "g" }
                    })
                    assertEquals(listOf(0,1,1,1,2)[i], watch.events.size)
                    assertEquals(i in 1..3, watch.since > 0)
                    if (i == 0) assertNull(notice())
                    if (i > 0) {
                        assertEquals("posted", watch.events.first().delivery)
                        val text = notice()?.notification?.extras?.getCharSequence("android.text").toString()
                        assertTrue(text.contains(if (i < 4) "1 项异常" else "1 项恢复"))
                        assertFalse(text.contains(item.name) || text.contains(host.name))
                    }
                    assertEquals(1, entry().history.size)
                }
            }
            val events = state().events
            assertTrue(events.first().recovery)
            assertFalse(events.last().recovery)
            assertEquals(events.first().since, events.last().at)
            assertNotEquals(events.first().batch, events.last().batch)
            val work = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(SERVICE_WORK).get(10, TimeUnit.SECONDS)
            assertEquals(1, work.count { !it.state.isFinished })
            println("Real service schedule passed in ${times.last()-times.first()} seconds")
        } finally {
            if (entry().watch?.enabled == true) ServiceMonitoring.configure(ctx, entry(), MonitorMode.Pause)
        }
    }
}
