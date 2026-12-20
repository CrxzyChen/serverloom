package dev.serverloom.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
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

@RunWith(AndroidJUnit4::class)
class BrowserLoginWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var vm: LoomModel
    private val ai get() = vm.assistant

    private fun waitFor(check: () -> Boolean) {
        compose.waitUntil(20_000) {
            var ok = false
            instrument.runOnMainSync { ok = check() }
            ok
        }
    }

    private fun withBrowser(test: (Instrumentation.ActivityMonitor) -> Unit) {
        Assume.assumeTrue(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        compose.runOnIdle { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        // Block the outbound intent before it can launch a browser or contact a live account.
        val filter = IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("https")
            addDataAuthority("auth.openai.com", null)
        }
        val monitor = instrument.addMonitor(
            filter, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true,
        )
        try {
            CoreFixture { _, _ -> error("No inference during login") }.use { fixture ->
                compose.runOnIdle { ai.open(fixture.config + "\nrequires_openai_auth = true") }
                waitFor { !ai.busy }
                assertTrue(ai.message, ai.connected)
                assertNull(ai.account)
                compose.runOnIdle { vm.navigate(Page.Assistant) }
                test(monitor)
                assertTrue(fixture.bodies.isEmpty())
            }
        } finally {
            instrument.removeMonitor(monitor)
            compose.runOnIdle { vm.lock() }
        }
    }

    @Test fun loginOpensOnceUntilExplicitRetryAndCanBeCanceled() = withBrowser { browser ->
        compose.onNodeWithText("使用 ChatGPT 登录").performClick()
        waitFor { ai.login != null && !ai.busy && browser.hits == 1 }
        compose.onNodeWithText("等待浏览器授权").assertIsDisplayed()
        compose.runOnIdle {
            ai.browserLogin()
            vm.pause()
            vm.resume()
            vm.navigate(Page.Fleet)
        }
        compose.waitForIdle()
        compose.runOnIdle { vm.navigate(Page.Assistant) }
        compose.onNodeWithText("重新打开登录页").assertIsDisplayed()
        assertEquals(1, browser.hits)
        compose.onNodeWithText("重新打开登录页").performClick()
        waitFor { browser.hits == 2 }
        compose.onNodeWithText("取消登录").performClick()
        waitFor { ai.login == null && !ai.busy }
        compose.onNodeWithText("使用 ChatGPT 登录").assertIsDisplayed()
        assertNull(ai.account)
        assertEquals(2, browser.hits)
    }

    @Test fun failedIntentCancelsPendingLoginAndLockClosesCore() = withBrowser { browser ->
        compose.onNodeWithContentDescription("账号和额度").performClick()
        compose.onAllNodesWithText("使用 ChatGPT 登录").onLast().performClick()
        waitFor { ai.login != null && !ai.busy && browser.hits == 1 }
        val first = checkNotNull(ai.login)
        compose.runOnIdle {
            ai.launchLogin(first, reopen = true) { throw ActivityNotFoundException() }
        }
        waitFor { ai.login == null && !ai.busy }
        assertTrue(ai.message.contains("浏览器"))
        assertNull(ai.account)
        compose.runOnIdle { ai.browserLogin() }
        waitFor { ai.login != null && !ai.busy && browser.hits == 2 }
        compose.runOnIdle {
            assertNotEquals(first.id, ai.login?.id)
            ai.launchLogin(first, reopen = true) { fail("Stale browser request") }
            vm.lock()
            assertNull(ai.login)
            assertNull(ai.account)
            assertFalse(ai.connected)
        }
    }

    @Test fun backgroundLockKeepsOnlyBrowserAttemptAndRestoresOnReturn() = withBrowser { browser ->
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomLoginWait") == "yes")
        compose.onNodeWithText("使用 ChatGPT 登录").performClick()
        waitFor { ai.login != null && !ai.busy && browser.hits == 1 }
        val first = checkNotNull(ai.login)
        compose.runOnIdle {
            assertNotNull(ai.catalog)
            ai.draft = "temporary draft"
            vm.pause()
        }
        compose.waitUntil(75_000) {
            var cleared = false
            instrument.runOnMainSync { cleared = ai.catalog == null && ai.draft.isEmpty() }
            cleared
        }
        compose.runOnIdle {
            assertSame(first, ai.login)
            assertTrue(ai.connected)
            assertNull(ai.account)
            assertEquals(Page.Assistant, vm.page)
            vm.resume()
        }
        waitFor { ai.catalog != null && !ai.busy }
        assertSame(first, ai.login)
        assertEquals(1, browser.hits)
        compose.onNodeWithText("取消登录").performClick()
        waitFor { ai.login == null && !ai.busy }
        compose.runOnIdle { ai.apiLogin("test-only-" + newId()) }
        waitFor { !ai.busy }
        compose.runOnIdle {
            assertEquals("OpenAI API Key", ai.account)
            ai.draft = "test only"
            assertTrue(ai.canSend)
            ai.logout()
        }
        waitFor { !ai.busy && !ai.connected }
    }

    @Test fun aCompletionAloneCannotCreateAnAccount() = withBrowser { browser ->
        compose.onNodeWithText("使用 ChatGPT 登录").performClick()
        waitFor { ai.login != null && !ai.busy && browser.hits == 1 }
        compose.runOnIdle {
            val pending = checkNotNull(ai.login)
            vm.pause()
            assertEquals(true, pending.complete(obj("loginId" to pending.id, "success" to true)))
            assertNull(ai.account)
            vm.resume()
        }
        waitFor { ai.login == null && !ai.busy }
        assertNull(ai.account)
        assertFalse(ai.connected)
        assertTrue(ai.message.contains("无法确认"))
        assertEquals(1, browser.hits)
    }
}
