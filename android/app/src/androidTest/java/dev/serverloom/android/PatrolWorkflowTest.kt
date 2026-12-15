package dev.serverloom.android

import android.app.NotificationManager
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PatrolWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument
        get() = InstrumentationRegistry.getInstrumentation()

    private lateinit var vm: LoomModel

    private fun ui(block: () -> Unit) = instrument.runOnMainSync(block)

    private fun waitFor(block: () -> Boolean) {
        compose.waitUntil(45000) {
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
        val preview =
            Bitmap.createScaledBitmap(bitmap, 432, 432 * bitmap.height / bitmap.width, true)
        File(instrument.targetContext.filesDir, "qa-${name}Small.png").outputStream().use {
            preview.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        preview.recycle()
        bitmap.recycle()
    }

    @Test
    fun realPeriodicJobHasScopedAlertsAndRejectsRevisedHosts() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        val context = instrument.targetContext
        check(vm.inventory.hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        val data = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
        val rows = vm.vault.preview(data, " 手机互通 Synthetic 2026 ", Inventory())
        if (vm.inventory.hosts.isEmpty()) {
            rows.forEach { row ->
                ui { vm.saveHost(row.host, "") }
                waitFor { !vm.writing }
            }
        }
        val hosts = vm.inventory.hosts.filter { it.user in setOf("demo", "db") }
        require(hosts.size == 2)
        if (Build.VERSION.SDK_INT >= 33)
            instrument.uiAutomation.grantRuntimePermission(
                context.packageName,
                android.Manifest.permission.POST_NOTIFICATIONS,
            )
        val plan =
            PatrolPlan(
                name = "回环巡检",
                targets = hosts.map(Host::binding),
                minutes = 15,
                enabled = true,
            )
        try {
            ui {
                vm.navigate(Page.Patrol)
                vm.alerts.savePlan(plan, true)
            }
            waitFor {
                !vm.alerts.syncing &&
                    vm.alerts.local.plans.any { it.id == plan.id && it.last != 0L }
            }
            val first = vm.alerts.local.plans.first { it.id == plan.id }
            assertEquals(setOf("ok"), first.observations.values.map { it.state }.toSet())
            assertEquals(
                1,
                first.observations[hosts.first { it.user == "demo" }.id]!!.rules["disk"]!!.count,
            )
            val work =
                WorkManager.getInstance(context)
                    .getWorkInfosForUniqueWork("serverloom-patrol-" + plan.id)
                    .get(6, TimeUnit.SECONDS)
            assertTrue(work.any { !it.state.isFinished })
            snap("patrol")
            compose.waitUntil(4000) { nowSeconds() > first.last }
            ui { vm.alerts.checkNow(first) }
            waitFor { vm.alerts.reviewing == null && vm.alerts.items.any { it.plan == plan.id } }
            val event = vm.alerts.items.single { it.plan == plan.id }
            assertEquals(94.0, event.value)
            assertEquals("disk", event.rule)
            assertEquals("/", event.source)
            val manager = context.getSystemService(NotificationManager::class.java)
            compose.waitUntil(6000) { manager.activeNotifications.any { it.id == 1049 } }
            val text =
                manager.activeNotifications
                    .first { it.id == 1049 }
                    .notification
                    .extras
                    .getCharSequence("android.text")
                    .toString()
            assertTrue("94" !in text && "127.0.0.1" !in text && hosts.none { it.name in text })
            ui { vm.navigate(Page.Events) }
            snap("local-alert")
            ui { vm.alerts.markRead(event.key) }
            waitFor {
                vm.alerts.items.firstOrNull { it.key == event.key }?.read == true &&
                    !vm.alerts.syncing
            }
            val current = vm.alerts.local.plans.first { it.id == plan.id }
            ui { vm.alerts.savePlan(current.copy(enabled = false)) }
            waitFor {
                vm.alerts.local.plans.firstOrNull { it.id == plan.id }?.enabled == false &&
                    !vm.alerts.syncing
            }
            assertFalse(runBlocking { Patrol.run(context, first.id, first.revision) })
            val paused = vm.alerts.local.plans.first { it.id == plan.id }
            ui { vm.alerts.savePlan(paused.copy(enabled = true)) }
            waitFor {
                vm.alerts.local.plans.firstOrNull { it.id == plan.id }?.enabled == true &&
                    !vm.alerts.syncing
            }
            val resumed = vm.alerts.local.plans.first { it.id == plan.id }
            val simulated =
                vm.inventory.copy(
                    hosts =
                        vm.inventory.hosts.map {
                            if (it.id == hosts.first().id) it.copy(revision = newId()) else it
                        }
                )
            Patrol.writeInventory(context, simulated) {}
            val blocked = Patrol.read(context).plans.first { it.id == plan.id }
            assertTrue(!blocked.enabled && blocked.pausedForChange)
            assertFalse(runBlocking { Patrol.run(context, resumed.id, resumed.revision) })
            val json = Patrol.read(context).json().toString()
            assertFalse(json.contains("127.0.0.1") || json.contains(hosts.first().keyBox))
        } finally {
            Patrol.read(context).plans.find { it.id == plan.id }?.let { Patrol.remove(context, it) }
        }
    }
}
