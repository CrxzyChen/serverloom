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

/**
 * Opt-in test on a dedicated empty emulator. No foreground activity, clock changes, mocked
 * WorkManager, forced job or connection to a production host.
 */
@RunWith(AndroidJUnit4::class)
class PatrolPeriodTest {
    @Test
    fun backgroundRecoveryAfterRealPeriod() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomPeriod") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val inventory = Vault(context, "inventory")
        val previous = inventory.load()?.let(Inventory::read) ?: Inventory()
        check(
            previous.hosts.all { it.host == "127.0.0.1" && it.port == 34230 } &&
                Patrol.read(context).plans.isEmpty()
        )
        val bytes = instrument.context.assets.open("periodic.servers").use { it.readBytes() }
        val sample =
            inventory.preview(bytes, " 手机互通 Synthetic 2026 ", Inventory()).take(2).map { it.host }
        check(sample.size == 2 && sample.all { it.host == "127.0.0.1" && it.port == 34230 })
        val targets = listOf(sample[0].copy(user = "cycle"), sample[1])
        val next = Inventory(hosts = targets)
        Patrol.writeInventory(context, next) { inventory.save(next.json()) }
        if (Build.VERSION.SDK_INT >= 33)
            instrument.uiAutomation.grantRuntimePermission(
                context.packageName,
                android.Manifest.permission.POST_NOTIFICATIONS,
            )
        val plan =
            PatrolPlan(
                name = "周期回归",
                targets = targets.map(Host::binding),
                minutes = 15,
                enabled = true,
            )
        val manager = context.getSystemService(NotificationManager::class.java)
        fun active() = Patrol.read(context).plans.single { it.id == plan.id }
        fun notices() =
            manager.activeNotifications
                .firstOrNull { it.id == 1049 }
                ?.notification
                ?.extras
                ?.getCharSequence("android.text")
                .toString()
        fun emitted() = Patrol.read(context).events.filter { it.plan == plan.id }
        val times = mutableListOf<Long>()
        try {
            Patrol.save(context, plan, true)
            runBlocking {
                withTimeout(75_000L) { while (active().last <= 0) delay(400) }
                val first = active()
                times.add(first.last)
                assertEquals(first.last, first.timing.automatic)
                assertEquals(0L, first.timing.manual)
                assertEquals(1, first.observations[targets[0].id]!!.rules["disk"]!!.count)
                suspend fun another() {
                    withTimeout(10000L) {
                        while (nowSeconds() <= times.last()) delay(300)
                        while (!Patrol.run(context, first.id, first.revision)) delay(300)
                    }
                    times.add(active().last)
                }
                another()
                assertEquals(1, active().open)
                assertEquals(94.0, emitted().single().value)
                assertEquals("manual", emitted().single().origin)
                assertEquals("posted", emitted().single().delivery)
                assertEquals(first.last, active().timing.automatic)
                assertEquals(times.last(), active().timing.manual)
                withTimeout(8000L) { while (!notices().contains("1 条告警")) delay(400) }
                val ref = emitted().single().caseRef()
                val request = CaseRequest(ref, first.revision, null)
                Patrol.handle(context, request, coroutineContext.job, "review", "周期复查")
                assertEquals(0, active().observations[targets[0].id]!!.rules["disk"]!!.count)
                another()
                assertEquals(1, active().open)
                assertEquals(1, emitted().size)
                val wm = WorkManager.getInstance(context)
                val info =
                    wm.getWorkInfosForUniqueWork("serverloom-patrol-" + plan.id)
                        .get(6, TimeUnit.SECONDS)
                check(info.any { !it.state.isFinished })
                // The fourth observation must arrive through the next real
                // periodic Worker. The UI stays closed for the entire test.
                withTimeout(30 * 60_000L) { while (active().last <= times.last()) delay(5000) }
                times.add(active().last)
                val elapsed = times.last() - times.first()
                assertTrue("unexpected elapsed $elapsed", elapsed >= 14 * 60)
                assertEquals(0, active().open)
                val rows = emitted()
                assertEquals(2, rows.size)
                assertTrue(rows.first().recovery)
                assertEquals("scheduled", rows.first().origin)
                assertEquals(active().last, active().timing.automatic)
                assertEquals(times[times.lastIndex - 1], active().timing.manual)
                assertEquals(rows.last().since, rows.first().since)
                assertEquals(63.0, rows.first().value)
                assertEquals(ref, rows.first().caseRef())
                val book = Patrol.read(context)
                val timeline = incidentTimeline(book, rows.first(), null)
                assertTrue(timeline.any { it.title == "巡检已确认恢复" })
                assertTrue(timeline.any { it.title == "待复查" && it.detail == "周期复查" })
                assertTrue(timeline.any { it.title == "指标采样" })
                assertFalse(book.activeCases().any { it.ref == ref })
                withTimeout(8000L) { while (!notices().contains("1 条恢复")) delay(350) }
                assertFalse(notices().contains("127.0.0.1"))
                println("Wall-clock periodic recovery $elapsed seconds")
            }
        } finally {
            Patrol.read(context).plans.find { it.id == plan.id }?.let { Patrol.remove(context, it) }
        }
    }
}
