package dev.serverloom.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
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
class CmrIdentityTest {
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

    // Deliberately offline. Only local SDK account storage and intent ownership are under test.
    private fun start() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        val network = instrument.targetContext.getSystemService(ConnectivityManager::class.java)
        check(network.activeNetwork == null) { "Use an offline, isolated emulator" }
        compose.runOnIdle { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready && vm.interactive }
        compose.runOnIdle { vm.navigate(Page.Assistant) }
        waitFor { !ai.busy }
        assertTrue(ai.message, ai.connected)
        assertTrue(ai.records.none { it.uncertain })
        assertNull(ai.pending)
    }

    @Test fun browserLinkIsSingleUseAndCancelledOnLock() {
        val filter = IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("https")
            addDataAuthority("auth.openai.com", null)
        }
        val monitor = instrument.addMonitor(
            filter, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true,
        )
        try {
            start()
            assertNull(ai.account)
            compose.onNodeWithText("使用 ChatGPT 登录").performClick()
            waitFor { ai.login != null && !ai.busy && monitor.hits == 1 }
            val prior = checkNotNull(ai.login)
            compose.runOnIdle {
                ai.browserLogin()
                vm.pause()
                vm.resume()
                vm.navigate(Page.Fleet)
            }
            compose.runOnIdle { vm.navigate(Page.Assistant) }
            compose.onNodeWithText("在这台手机上完成登录").assertIsDisplayed()
            assertSame(prior, ai.login)
            assertEquals(1, monitor.hits)
            compose.onNodeWithText("取消登录").performClick()
            waitFor { !ai.busy && ai.login == null }
            assertNull(ai.account)
            compose.runOnIdle { ai.open() }
            waitFor { !ai.busy && ai.connected }
            compose.onNodeWithText("使用 ChatGPT 登录").performClick()
            waitFor { ai.login != null && !ai.busy && monitor.hits == 2 }
            compose.runOnIdle {
                vm.lock()
                ai.launchLogin(prior) { fail("stale browser attempt") }
            }
            assertNull(ai.login)
            assertFalse(ai.connected)
            assertEquals(2, monitor.hits)
        } finally {
            instrument.removeMonitor(monitor)
            if (::vm.isInitialized) compose.runOnIdle { vm.lock() }
        }
    }

    private fun openAgain() {
        compose.runOnIdle {
            vm.lock()
            assertNull(ai.account)
            assertFalse(ai.connected)
            vm.navigate(Page.Assistant)
        }
        waitFor { !ai.busy }
        assertTrue(ai.message, ai.connected)
        assertNull(ai.pending)
    }

    private fun signIn() {
        compose.runOnIdle { ai.apiLogin("offline-fixture-" + newId()) }
        waitFor { !ai.busy }
        assertEquals(ai.message, "OpenAI API Key", ai.account)
    }

    @Test fun sessionOnlyLoginIsNotRestored() {
        start()
        assertNull(ai.account)
        assertFalse(ai.rememberLogin)
        signIn()
        openAgain()
        assertNull(ai.account)
        compose.runOnIdle { vm.lock() }
    }

    // Run in two independent instrumentation processes, with a force-stop between phases.
    @Test fun accountSurvivesProcessDeathOnlyIfOptedIn() {
        val phase = InstrumentationRegistry.getArguments().getString("loginPhase")
        Assume.assumeTrue(phase in setOf("save", "read"))
        start()
        if (phase == "save") {
            assertNull(ai.account)
            assertFalse(ai.rememberLogin)
            compose.onNodeWithText("在此设备记住登录").performClick()
            waitFor { ai.rememberLogin && !ai.busy && ai.connected }
            signIn()
            openAgain()
            assertEquals("OpenAI API Key", ai.account)
        } else {
            assertTrue(ai.rememberLogin)
            assertEquals("OpenAI API Key", ai.account)
            compose.runOnIdle { ai.logout() }
            waitFor { !ai.busy }
            assertNull(ai.account)
            openAgain()
            assertNull(ai.account)
            compose.runOnIdle { ai.remember(false) }
            waitFor { !ai.busy && ai.connected && !ai.rememberLogin }
            openAgain()
            assertNull(ai.account)
        }
        compose.runOnIdle { vm.lock() }
    }
}
