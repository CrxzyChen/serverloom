package dev.serverloom.android

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Started after the Beta.11 preview workflow and an in-place app update. Never seeds data. */
@RunWith(AndroidJUnit4::class)
class AssistantUpgradeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun previousVersionKeepsBothDiscussionsWithoutReactivatingTheHost() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomConversationUpgrade") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        val device = InstrumentationRegistry.getInstrumentation()
        fun main(action: () -> Unit) = device.runOnMainSync(action)
        fun waitFor(condition: () -> Boolean) = compose.waitUntil(20_000L) {
            var done = false
            main { done = condition() }
            done
        }
        lateinit var vm: LoomModel
        main { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        val hosts = vm.inventory.hosts
        check(hosts.size == 8 && hosts.all { it.host == "127.0.0.1" && it.port == 34227 })
        val host = hosts.single { it.user == "demo" }
        val ai = vm.assistant
        ResponsesFixture { n, _ -> ResponsesFixture.message(n, "已读取历史文字") }.use { fixture ->
            main { ai.open(fixture.connection) }
            waitFor { !ai.busy && ai.connected && ai.account != null }
            assertFalse(ai.streaming)
            assertNull(ai.pending)
            assertEquals(DiagnosticTargets(), ai.chat.targets)
            assertTrue(ai.chat.turns.isEmpty())
            val old = ai.book
            assertEquals(2, old.history.size)
            val plain = old.history.single { it.targets.access == Access.Isolated }
            assertEquals(2, plain.turns.size)
            assertEquals(Exchange("磁盘空间不足，请帮我查一下。old-note", "仅对话没有检查主机。"), plain.turns.first())
            assertEquals(Exchange("IP 地址以 `127.` 开头的那台服务器", "仅对话"), plain.turns.last())
            val scoped = old.history.single { it.targets.access == Access.Monitor }
            assertEquals(listOf(host.binding()), scoped.targets.targets)
            assertEquals(host.binding(), old.audit.first().target)
            val turn = scoped.turns.single()
            assertTrue("94%" in turn.prompt && "6 小时" in turn.prompt)
            assertEquals("已核对 S1 的磁盘趋势。", turn.answer)
            main { vm.navigate(Page.Assistant) }
            compose.onNodeWithContentDescription("对话与审批记录").performClick()
            compose.onNodeWithText(scoped.title).performClick()
            compose.onNodeWithText("打开").performClick()
            waitFor { ai.chat.turns == scoped.turns }
            assertNotEquals(scoped.id, ai.chat.id)
            assertEquals(DiagnosticTargets(), ai.chat.targets)
            assertTrue(fixture.bodies.isEmpty())
            main { ai.draft = "仅解释上一条趋势。" }
            // The old model preference is absent from this account. Never switch it silently.
            assertTrue(ai.chat.options.model !in ai.catalog)
            assertFalse(ai.canSend)
            compose.onNodeWithContentDescription("模型与目标").performClick()
            compose.onNodeWithText("请选择模型").performClick()
            compose.onNodeWithText(fixture.models.single()).performClick()
            compose.onNodeWithText("应用设置").performClick()
            assertTrue(ai.canSend)
            assertTrue(fixture.bodies.isEmpty())
            compose.onNodeWithContentDescription("发送给 Codex").performClick()
            waitFor { !ai.streaming && ai.chat.turns.size == 2 }
            val sent = fixture.bodies.single()
            assertTrue(turn.answer in sent && "94%" in sent)
            listOf(STATUS_TOOL, COMMAND_TOOL, "old-note", scoped.id, host.host, host.name, host.id,
                host.revision).forEach { assertFalse(it in sent) }
            val persisted = AssistantBook.read(Vault(vm.app, "assistant").load())
            assertTrue(persisted.history.containsAll(old.history))
            assertEquals(old.audit, persisted.audit)
            assertTrue(fixture.errors.isEmpty())
            main { vm.lock() }
        }
    }
}
