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
    fun resumeHistoryFromPreviousProcess() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomHistory") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready && vm.alerts.local.actions.any { it.stage == "review" } }
        check(vm.inventory.hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        val book = vm.alerts.local
        val target = book.actions.last { it.stage == "review" }.ref
        val h = checkNotNull(target.target.find(vm.inventory.hosts))
        assertTrue(book.activeCases().none { it.ref == target })
        assertTrue(book.actions.any { it.ref == target && it.verdict == "high" })
        compose.onNodeWithText("收藏").performClick()
        compose.onNodeWithContentDescription("取消收藏 " + h.name).assertIsDisplayed()
        compose.onAllNodesWithText("待复查").onFirst().performScrollTo().performClick()
        compose.onNodeWithText("此条告警已停止跟踪", substring = true).assertExists()
        compose.onNodeWithText("复查前已调整归档时段").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("只读复查").assertDoesNotExist()
        compose.onNodeWithText("关闭").performClick()

        val ai = vm.assistant
        ResponsesFixture { n, _ -> ResponsesFixture.message(n, "合成复盘") }.use { fixture ->
            fixture.models = listOf("synthetic-incident-review")
            ui { ai.open(fixture.connection) }
            waitFor { !ai.busy && ai.connected && ai.account != null }
            compose.onAllNodesWithText("待复查").onFirst().performScrollTo().performClick()
            compose.onNodeWithText("补充复盘信息 · 可选").performScrollTo().performClick()
            compose.onNodeWithText("粘贴相关日志").performScrollTo()
                .performTextInput("synthetic-only timeout\nNo space left on device")
            compose.onNodeWithText("预览 Codex 复盘草稿").performScrollTo().performClick()
            waitFor { vm.page == Page.Assistant && !ai.busy && ai.materials.isNotEmpty() }
            assertEquals(DiagnosticTargets(), ai.chat.targets)
            assertTrue(fixture.bodies.isEmpty())
            val evidence = ai.materials.single()
            assertTrue(ai.draft.isEmpty())
            assertTrue("空间不足 1 行" in evidence.text && "超时 1 行" in evidence.text)
            val privateText = listOf("synthetic-only", "No space left", h.host, h.name, "复查前已调整归档时段")
            assertTrue(privateText.none { it in ai.draft || it in evidence.text })
            // A new Responses connection must be confirmed before its first send.
            val model = fixture.models.single()
            compose.onNodeWithContentDescription("发送给 Codex").assertIsNotEnabled()
            compose.onNodeWithContentDescription("模型与目标").performClick()
            // A previous discussion may prefill the model without confirming this endpoint.
            if (ai.chat.options.model == model) {
                compose.onNodeWithText(model).assertIsDisplayed()
            } else {
                compose.onNodeWithText("请选择模型").performClick()
                compose.onNodeWithText(model).performClick()
            }
            compose.onNodeWithText("应用设置").performClick()
            waitFor { !ai.busy && ai.selectedModel == model }
            assertTrue(ai.materialReview)
            assertFalse(ai.canSend)
            val question = "请解释这两项日志计数。"
            compose.onNode(hasSetTextAction()).performTextInput(question)
            waitFor { ai.canSend && ai.draft == question }
            compose.onNodeWithContentDescription("发送给 Codex").assertIsEnabled().performClick()
            waitFor { ai.message.contains("重新核对接收方和模型") }
            assertTrue(fixture.bodies.isEmpty())
            assertEquals(question, ai.draft)
            assertEquals(listOf(evidence), ai.materials)
            compose.onNodeWithText("核对附件 · 已选 1").performClick()
            compose.onNodeWithText("允许本次交给该模型").performScrollTo().performClick()
            waitFor { !ai.materialReview }
            compose.onNodeWithText("返回草稿").performClick()
            assertTrue(fixture.bodies.isEmpty())
            assertEquals(question, ai.draft)
            assertEquals(DiagnosticTargets(), ai.chat.targets)
            compose.onNodeWithContentDescription("发送给 Codex").assertIsEnabled().performClick()
            waitFor { !ai.streaming && ai.chat.turns.size == 1 }
            val body = fixture.bodies.single()
            assertTrue(question in body && "空间不足 1 行" in body && "超时 1 行" in body)
            assertTrue(ai.materials.isEmpty())
            assertTrue(privateText.none { it in body })
            assertFalse(STATUS_TOOL in body || COMMAND_TOOL in body)
            ui { vm.lock() }
        }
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
            assertEquals(first.last, first.timing.automatic)
            assertEquals(0L, first.timing.manual)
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
            // The local fixture and emulator have independent clocks. Wait
            // beyond both first-second boundaries for a distinct server sample.
            val priorStamp = first.observations.getValue(hosts.first { it.user == "demo" }.id)
                .rules.getValue("disk").stamp
            compose.waitUntil(9500) { nowSeconds() >= maxOf(first.last, priorStamp) + 3 }
            ui { vm.alerts.checkNow(first) }
            waitFor { vm.alerts.reviewing == null && vm.alerts.items.any { it.plan == plan.id } }
            val event = vm.alerts.items.single { it.plan == plan.id }
            assertEquals(94.0, event.value)
            assertEquals("disk", event.rule)
            assertEquals("/", event.source)
            assertEquals("posted", event.delivery)
            assertEquals("manual", event.origin)
            assertEquals(first.last, vm.alerts.local.plans.first { it.id == plan.id }.timing.automatic)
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
            val pending = manager.activeNotifications.first { it.id == 1049 }.notification.contentIntent
            pending.send()
            waitFor { vm.page == Page.Events && vm.alerts.notificationBatch == event.batch }
            compose.onNodeWithText("磁盘使用率 · 触发记录").assertExists()
            snap("local-alert")
            compose.onNodeWithText("补充复盘信息 · 可选").performScrollTo().performClick()
            compose.onNodeWithText("粘贴相关日志").performScrollTo()
                .performTextInput("synthetic-only timeout\nNo space left on device")
            compose.onNodeWithText("空间不足 1 行 · 超时 1 行", substring = true).performScrollTo().assertIsDisplayed()
            snap("event-context")
            compose.onNodeWithText("清空日志").performScrollTo().performClick()
            val demo = hosts.single { it.id == event.hostId }
            val ref = event.caseRef()
            val note = "复查前已调整归档时段"
            compose.onNodeWithContentDescription("选择处理状态").performScrollTo().performClick()
            compose.onNodeWithText("处理中").performClick()
            compose.onNodeWithText("处理备注").performScrollTo().performTextInput(note)
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText("继续编辑").performClick()
            compose.onNodeWithText("保存记录").performScrollTo().performClick()
            waitFor { vm.alerts.local.actions.any { it.ref == ref && it.stage == "working" && it.note == note } }
            val disk = File(context.noBackupFilesDir, "patrol.vault")
            assertTrue(disk.exists())
            assertFalse(disk.readBytes().decodeToString().contains(note))
            assertFalse(incidentDraft(event).contains(note))
            val before = vm.alerts.local.plans.single { it.id == plan.id }.observations
            val stamp = before.getValue(demo.id).rules.getValue("disk").stamp
            val handled = vm.alerts.local.actions.last { it.ref == ref }.at
            compose.waitUntil(9500) { nowSeconds() >= maxOf(handled, event.at, stamp) + 3 }
            compose.onNodeWithText("只读复查").performScrollTo().performClick()
            waitFor { vm.alerts.local.actions.any { it.ref == ref && it.verdict.isNotEmpty() } }
            val after = vm.alerts.local
            assertEquals("high", after.actions.last { it.ref == ref }.verdict)
            assertEquals(before, after.plans.single { it.id == plan.id }.observations)
            compose.onAllNodesWithText("仍有异常", substring = true).onFirst().performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("选择处理状态").performScrollTo().performClick()
            compose.onNodeWithText("待复查").performClick()
            compose.onNodeWithText("处理备注").performScrollTo().performTextInput("复查补充")
            compose.onNodeWithText("服务状态").performScrollTo().performClick()
            waitFor { !vm.services.busy && vm.services.reading != null }
            compose.onNodeWithText("systemd").performClick()
            compose.onNodeWithText("告警前后 10 分钟内", substring = true).assertIsDisplayed()
            snap("service-incident")
            compose.onAllNodesWithText("填入备注").onFirst().performClick()
            compose.onNodeWithText("复查补充 · ", substring = true).assertExists()
            compose.onNodeWithText("查询 systemd · sync-worker.service", substring = true).assertExists()
            assertTrue(vm.alerts.local.actions.none { it.note.contains("sync-worker") })
            compose.onNodeWithText("保存记录").performScrollTo().performClick()
            waitFor { vm.alerts.local.actions.lastOrNull { it.ref == ref }?.stage == "review" }
            val saved = vm.alerts.local.actions.last { it.ref == ref }.note
            assertTrue(saved.startsWith("复查补充 · ") && saved.contains("sync-worker.service · 运行失败"))
            assertFalse(disk.readBytes().decodeToString().contains("sync-worker"))
            assertFalse(incidentDraft(event).contains("sync-worker"))
            assertEquals(before, vm.alerts.local.plans.single { it.id == plan.id }.observations)
            compose.onNodeWithText("故障时间线", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(note).performScrollTo().assertIsDisplayed()
            snap("handling")
            compose.onNodeWithText("关闭").performClick()
            ui { vm.navigate(Page.Fleet) }
            compose.onNodeWithText("需关注").performClick()
            if (demo.binding() !in vm.alerts.local.favorites) {
                compose.onNodeWithContentDescription("收藏 " + demo.name).performScrollTo().performClick()
                waitFor { demo.binding() in vm.alerts.local.favorites }
            }
            compose.onNodeWithText("收藏").performClick()
            val activeCase = compose.onNode(hasText("待复查") and hasText("触发", substring = true))
            activeCase.assertIsDisplayed()
            snap("operations")
            activeCase.performClick()
            compose.onNodeWithText("磁盘使用率 · 触发记录").assertIsDisplayed()
            compose.onNodeWithText(note).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("关闭").performClick()
            ui { vm.navigate(Page.Events) }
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
            val ledger = Patrol.read(context)
            assertTrue(ledger.activeCases().none { it.ref == ref })
            assertEquals(note, ledger.actions.first { it.ref == ref }.note)
            val json = ledger.json().toString()
            assertFalse(json.contains("127.0.0.1") || json.contains(hosts.first().keyBox))
            // The simulated inventory commit above intentionally invalidated the old star.
            Patrol.favorite(context, demo.binding(), true)
        } finally {
            Patrol.read(context).plans.find { it.id == plan.id }?.let { Patrol.remove(context, it) }
        }
    }
}
