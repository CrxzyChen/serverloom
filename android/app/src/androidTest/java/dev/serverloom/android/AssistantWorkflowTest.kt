package dev.serverloom.android

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument
        get() = InstrumentationRegistry.getInstrumentation()

    private lateinit var vm: LoomModel
    private val ai
        get() = vm.assistant

    private fun main(block: () -> Unit) = instrument.runOnMainSync(block)

    private fun waitFor(label: String, block: () -> Boolean) {
        try {
            compose.waitUntil(20000L) {
                var checked = false
                main { checked = block() }
                checked
            }
        } catch (err: Throwable) {
            throw AssertionError("$label · ${ai.phase} · ${ai.message} · ${vm.error}", err)
        }
    }

    private fun snap(name: String) {
        compose.waitForIdle()
        instrument.waitForIdleSync()
        android.os.SystemClock.sleep(330)
        val shot = instrument.uiAutomation.takeScreenshot() ?: return
        for (scale in listOf(true, false)) {
            val bitmap =
                if (scale)
                    Bitmap.createScaledBitmap(shot, 432, 432 * shot.height / shot.width, true)
                else shot
            val out =
                File(
                    instrument.targetContext.filesDir,
                    "qa-$name" + (if (scale) "Small" else "") + ".png",
                )
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun loadFixture(): Host {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        main { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor("inventory") { vm.ready }
        val data = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
        check(vm.inventory.hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        if (vm.inventory.hosts.isEmpty()) {
            val rows = vm.vault.preview(data, " 手机互通 Synthetic 2026 ", vm.inventory)
            for (row in rows) {
                main { vm.saveHost(row.host, "") }
                waitFor("save host") { !vm.writing }
            }
        }
        val host = vm.inventory.hosts.first { it.user == "demo" }
        check(host.host == "127.0.0.1" && host.port == 34227)
        return host
    }

    @Test
    fun selectPreviewAndInspectWithoutSharingTheInventory() {
        val host = loadFixture()
        val missing = vm.inventory.hosts.first { it.user == "missing" }
        val limited = vm.inventory.hosts.first { it.user == "limited" }
        val prompt = "IP 地址以 `127.` 开头的那台服务器"
        val check = "只读检查并预览"
        val field = "搜索名称、地址或分组"
        fun preview() {
            compose.onNodeWithText(check).performClick()
            compose.waitUntil(15_000L) {
                compose.onAllNodesWithText("本机巡检结果").fetchSemanticsNodes().isNotEmpty()
            }
        }
        CoreFixture { n, _ ->
            when (n) {
                1 -> CoreFixture.message(n, "仅对话没有检查主机。")
                2 ->
                    CoreFixture.call(
                        n,
                        "servers_monitor_query",
                        obj("id" to "S1", "op" to "history", "metric" to "disk", "hours" to 6),
                    )
                3 -> CoreFixture.message(n, "已核对 S1 的磁盘趋势。")
                else -> CoreFixture.message(n, "仅对话")
            }
        }
            .use { fixture ->
                main { ai.open(fixture.config) }
                waitFor("core") { !ai.busy && ai.connected && ai.account != null }
                main {
                    vm.navigate(Page.Assistant)
                    ai.newChat()
                    ai.draft = "磁盘空间不足，请帮我查一下。old-note"
                    ai.send()
                }
                waitFor("first exchange") { !ai.streaming && ai.chat.turns.size == 1 }
                val old = ai.chat
                val calls = ai.book.audit.size
                assertEquals(Access.Isolated, old.targets.access)
                main { ai.draft = "查 IP 以 80. 开头的那台服务器" }
                compose.onNodeWithContentDescription("发送给 Codex").performClick()
                compose.onNodeWithText("没有匹配的主机", substring = true).assertExists()
                compose.onNodeWithText(check).assertIsNotEnabled()
                compose.onNodeWithContentDescription("关闭").performClick()
                assertTrue("80." in ai.draft)
                main { ai.draft = prompt }
                compose.onNodeWithContentDescription("发送给 Codex").performClick()
                compose.onNodeWithText(field).assertTextContains("127.")
                compose.onNodeWithText(check).assertIsNotEnabled()
                compose.onNodeWithText(host.name).performClick()
                compose.onNodeWithText(check).assertIsEnabled()
                snap("inspection-picker")
                compose.onNodeWithText(field).performTextReplacement(missing.name)
                compose.onNodeWithText(check).assertIsNotEnabled()
                assertEquals(calls, ai.book.audit.size)
                assertEquals(1, fixture.bodies.size)
                compose.onNodeWithText(missing.address).performClick()
                preview()
                compose.onNodeWithText("未安装采集器", substring = true).assertExists()
                compose.onNodeWithText("重新选择主机").performClick()
                compose.onNodeWithText(field).performTextReplacement(limited.name)
                compose.onNodeWithText(limited.address).performClick()
                preview()
                compose.onNodeWithText("磁盘余量不足，采集已暂停").assertExists()
                compose.onNodeWithText("采集器报告磁盘余量不足", substring = true).assertExists()
                compose.onNodeWithText("94%", substring = true).assertDoesNotExist()
                snap("inspection-paused")
                compose.onNodeWithContentDescription("关闭").performClick()
                assertEquals(old, ai.chat)
                assertEquals(prompt, ai.draft)
                compose.onNodeWithText("选主机巡检").performClick()
                compose.onNodeWithText(host.name).performClick()
                preview()
                compose.onNodeWithText("/data").assertExists()
                compose.onNodeWithText("46%").assertExists()
                compose.onNodeWithText("94%").assertExists()
                snap("inspection-preview")
                assertEquals(1, fixture.bodies.size)
                assertEquals(old, ai.chat)
                compose.onNodeWithText("带到新对话").performClick()
                assertNotEquals(old.id, ai.chat.id)
                assertTrue(ai.chat.turns.isEmpty())
                assertTrue(old in ai.book.history)
                assertEquals(CoreScope(listOf(host.binding()), Access.Monitor), ai.chat.targets)
                main {
                    ai.choose(CoreScope(listOf(missing.binding()), Access.Monitor), ai.chat.options)
                    assertEquals(listOf(host.binding()), ai.chat.targets.targets)
                    ai.choose(ai.chat.targets.copy(access = Access.Confirm), ai.chat.options)
                    assertEquals(Access.Confirm, ai.chat.targets.access)
                    ai.choose(ai.chat.targets.copy(access = Access.Monitor), ai.chat.options)
                }
                assertTrue("94%" in ai.draft && "S1" in ai.draft && "6 小时" in ai.draft)
                // /data is a fixture mount, but also the root of Android application paths
                // in Core's own instructions. Verify the exact text prepared by the app.
                assertFalse("127." in ai.draft || "old-note" in ai.draft || "/data" in ai.draft)
                assertEquals(1, fixture.bodies.size)
                compose.onNodeWithContentDescription("发送给 Codex").performClick()
                waitFor("history") { !ai.streaming && ai.chat.turns.isNotEmpty() }
                assertEquals(3, fixture.bodies.size)
                assertTrue("94%" in fixture.bodies[1] && "分段均值" in fixture.bodies[2])
                fixture.bodies.drop(1).forEachIndexed { request, body ->
                    listOf(
                            "old-note",
                            "127.0.0.1",
                            host.keyBox,
                            host.name,
                            host.pins.first(),
                            "servers_exec",
                            "servers_file_read",
                            "servers_files_list",
                        )
                        .forEachIndexed { field, privateValue ->
                            assertFalse(
                                "request $request contained private field $field",
                                privateValue in body,
                            )
                        }
                }
                assertEquals(host.binding(), ai.book.audit.first().target)
                main {
                    ai.restore(old)
                    ai.draft = prompt
                }
                compose.onNodeWithContentDescription("发送给 Codex").performClick()
                compose.onNodeWithText("仅发送原文，不查主机").performClick()
                waitFor("plain chat") { !ai.streaming && ai.chat.turns.size == 2 }
                assertEquals(Access.Isolated, ai.chat.targets.access)
                assertEquals(prompt, ai.chat.turns.last().prompt)
                assertEquals(4, fixture.bodies.size)
                assertTrue(fixture.errors.isEmpty())
                compose.onNodeWithText("选主机巡检").performClick()
                compose.onNodeWithText(field).assertTextContains("127.")
                compose.onNodeWithContentDescription("关闭").performClick()
                val rejected = listOf(
                    host.copy(revision = newId()),
                    host.copy(keyBox = ""),
                    host.copy(encrypted = true),
                )
                main {
                    for (invalid in rejected) {
                        assertFalse(ai.useInspection(ai.chat, invalid, "S1"))
                    }
                    assertEquals(Access.Isolated, ai.chat.targets.access)
                }
                main { vm.lock() }
            }
    }

    @Test
    fun inspectApproveWithholdResumeAndCancel() {
        val host = loadFixture()
        val question = "查询 S1 的磁盘占用和内存趋势，再核实运行时间。"
        val answer = "### 磁盘占用超限\nS1 的使用率已达到 **94%**。建议先核实近期写入量，再检查日志轮转策略。\n\n```sh\ndf -h /\n```"
        CoreFixture { n, _ ->
            when (n) {
                1 ->
                    CoreFixture.call(
                        n,
                        "servers_monitor_query",
                        obj("id" to "S1", "op" to "status"),
                    )
                2 ->
                    CoreFixture.call(
                        n,
                        "servers_monitor_query",
                        obj("id" to "S1", "op" to "history", "metric" to "memory", "hours" to 6),
                    )
                3,
                5,
                11 -> CoreFixture.call(n, "servers_exec", obj("id" to "S1", "command" to "uptime"))
                4 -> CoreFixture.message(n, answer)
                6 -> CoreFixture.message(n, "没有再次执行。")
                7 -> CoreFixture.call(n, "servers_files_list", obj("id" to "S1", "path" to "/"))
                8 -> CoreFixture.message(n, "目录结果已留在手机上。")
                9 ->
                    CoreFixture.call(
                        n,
                        "servers_file_read",
                        obj("id" to "S1", "path" to "/logs/task-204.txt"),
                    )
                10 -> CoreFixture.message(n, "用户只分享了核实后的结果。")
                else -> CoreFixture.message(n, "结束")
            }
        }
            .use { fixture ->
                main { ai.open(fixture.config) }
                waitFor("core") { !ai.busy }
                assertTrue(ai.message, ai.connected)
                assertNotNull(ai.message, ai.account)
                val priorApprovals =
                    ai.book.audit.count { it.action == "SSH 命令" && it.outcome == "已批准一次" }
                main {
                    vm.navigate(Page.Fleet)
                    vm.inspect(vm.inventory.hosts.take(2))
                }
                waitFor("fleet") { !vm.groupRunning && vm.statuses.size >= 2 }
                compose.onNodeWithContentDescription("对比巡检结果").performClick()
                snap("fleet-review")
                compose.onNodeWithText("预览脱敏摘要").performClick()
                compose.onNodeWithText("带到 Codex 诊断").performClick()
                waitFor("isolated") { vm.page == Page.Assistant && ai.draft.contains("S2") }
                assertEquals(Access.Isolated, ai.chat.targets.access)
                assertTrue("94%" in ai.draft && host.name !in ai.draft && "127.0.0.1" !in ai.draft)
                assertTrue(fixture.bodies.isEmpty())
                main { ai.newChat() }
                waitFor("home") { vm.page == Page.Assistant }
                snap("assistant")
                main {
                    ai.choose(
                        CoreScope(listOf(host.binding()), Access.Confirm),
                        ai.chat.options.copy(plan = false),
                    )
                    ai.draft = question
                    ai.send()
                }
                waitFor("command approval") { ai.pending?.kind == ConsentKind.Execute }
                assertTrue(fixture.bodies[1].contains("94%"))
                assertTrue(fixture.bodies[2].contains("分段均值"))
                assertEquals("uptime", ai.pending?.content)
                assertEquals(3, fixture.bodies.size)
                snap("approval")
                compose.onNodeWithText("已核对主机和完整命令").performScrollTo().performClick()
                compose.onNodeWithText("执行一次").performClick()
                waitFor("review output") { ai.pending?.kind == ConsentKind.Share }
                assertTrue(ai.pending!!.content.contains("fixture uptime"))
                snap("result")
                compose.onNodeWithText("发送审阅内容").performClick()
                waitFor("answer") { !ai.streaming }
                assertTrue(fixture.errors.toString(), fixture.errors.isEmpty())
                assertTrue(fixture.bodies[3].contains("fixture uptime"))
                assertEquals(ai.message, answer, ai.chat.turns.single().answer)
                assertTrue(
                    fixture.bodies.all {
                        "127.0.0.1" !in it &&
                            host.pins[0] !in it &&
                            host.keyBox !in it &&
                            host.name !in it
                    }
                )
                snap("assistant-answer")
                compose.onNodeWithContentDescription("复制代码").assertExists()
                val saved = ai.chat
                main {
                    ai.newChat()
                    ai.restore(ai.book.history.first { it.id == saved.id })
                    ai.draft = "再检查一次。"
                    ai.send()
                }
                waitFor("second command") { ai.pending?.kind == ConsentKind.Execute }
                assertTrue(
                    fixture.bodies[4].contains("磁盘占用超限") && fixture.bodies[4].contains("df -h")
                )
                assertFalse(fixture.bodies[4].contains("fixture uptime"))
                compose.onNodeWithText("拒绝").performClick()
                waitFor("refusal") { !ai.streaming }
                assertTrue(fixture.bodies[5].contains("未批准"))
                main {
                    ai.draft = "查看根目录"
                    ai.send()
                }
                waitFor("directory") { ai.pending?.kind == ConsentKind.Read }
                compose.onNodeWithText("允许读取").performClick()
                waitFor("list output") { ai.pending?.kind == ConsentKind.Share }
                assertTrue(ai.pending!!.content.contains("service.log"))
                compose.onNodeWithText("不分享").performClick()
                waitFor("withheld") { !ai.streaming }
                assertFalse(fixture.bodies[7].contains("service.log"))
                main {
                    ai.draft = "核对指定文件"
                    ai.send()
                }
                waitFor("file read") { ai.pending?.kind == ConsentKind.Read }
                assertEquals("/logs/task-204.txt", ai.pending!!.content)
                compose.onNodeWithText("允许读取").performClick()
                waitFor("file content") { ai.pending?.kind == ConsentKind.Share }
                assertEquals("ok", ai.pending!!.content.trim())
                compose.onNodeWithText("可编辑的输出").performTextReplacement("核对通过")
                compose.onNodeWithText("发送审阅内容").performClick()
                waitFor("reviewed") { !ai.streaming }
                assertTrue(fixture.bodies[9].contains("核对通过"))
                main {
                    ai.draft = "最后检查一次"
                    ai.send()
                }
                waitFor("cancel") { ai.pending?.kind == ConsentKind.Execute }
                val prior = ai.pending!!
                main {
                    vm.pause()
                    ai.respond(prior, "approved")
                    vm.resume()
                }
                waitFor("stopped") { !ai.streaming }
                assertNull(ai.pending)
                assertEquals(11, fixture.bodies.size)
                assertEquals(
                    priorApprovals + 1,
                    ai.book.audit.count { it.action == "SSH 命令" && it.outcome == "已批准一次" },
                )
                val encrypted = File(instrument.targetContext.noBackupFilesDir, "assistant.vault")
                assertFalse(encrypted.readBytes().decodeToString().contains(question))
                val stored = AssistantBook.read(Vault(vm.app, "assistant").load())
                assertEquals(4, stored.history.first().turns.size)
                assertFalse(stored.json().toString().contains("fixture uptime"))
                main { vm.lock() }
                assertFalse(ai.connected)
                assertTrue(ai.book.history.isEmpty())
            }
    }
}
