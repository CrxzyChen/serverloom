package dev.serverloom.android

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedLoginTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var vm: LoomModel
    private val ai
        get() = vm.assistant

    private val context
        get() = instrument.targetContext

    private val saved
        get() = SavedLogin(context, true)

    private val plain
        get() = File(saved.home, "auth.json")

    private val encrypted
        get() = File(context.noBackupFilesDir, "$LOGIN_VAULT-test.vault")

    private fun ui(block: () -> Unit) = instrument.runOnMainSync(block)

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(20_000) {
            var ok = false
            ui { ok = condition() }
            ok
        }
    }

    private fun open(config: String) {
        ui { ai.open(config) }
        waitFor { !ai.busy }
        assertTrue(ai.message, ai.connected)
        assertFalse(plain.exists())
    }

    private fun fixture(workspaceOnline: Boolean = true, test: (String) -> Unit) {
        Assume.assumeTrue(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        CoreFixture { _, _ -> CoreFixture.message(1, "本机测试") }
            .use { fixture ->
                fixture.workspaceOnline = workspaceOnline
                try {
                    test(fixture.config + "\nrequires_openai_auth = true")
                    assertTrue(fixture.errors.isEmpty())
                } finally {
                    ui { vm.lock() }
                }
            }
    }

    private fun logout() {
        ui { ai.logout() }
        waitFor { !ai.busy && !ai.connected }
        assertFalse(plain.exists())
        assertFalse(encrypted.exists())
    }

    @Test
    fun rememberAcrossLockAndForgetOnLogout() = fixture { config ->
        open(config)
        assertNull(ai.account)
        val key = "fixture-only-" + newId()
        ui {
            vm.navigate(Page.Assistant)
            ai.apiLogin(key)
        }
        waitFor { !ai.busy }
        assertEquals(ai.message, "OpenAI API Key", ai.account)
        assertFalse(plain.exists())
        assertTrue(encrypted.exists())
        assertFalse(encrypted.readBytes().decodeToString().contains(key))
        ui {
            vm.lock()
            assertNull(ai.account)
            assertFalse(ai.connected)
            vm.navigate(Page.Assistant)
        }
        waitFor { !ai.busy }
        assertTrue(ai.message, ai.connected)
        assertEquals("OpenAI API Key", ai.account)
        ui {
            ai.draft = "本地回复测试"
            ai.send()
        }
        waitFor { !ai.streaming }
        assertEquals(ai.message, "本机测试", ai.chat.turns.singleOrNull()?.answer)
        assertFalse(plain.exists())
        ui { ai.refresh() }
        waitFor { !ai.busy }
        assertEquals("OpenAI API Key", ai.account)
        assertFalse(plain.exists())
        logout()
        open(config)
        assertNull(ai.account)
    }

    @Test
    fun optOutDoesNotSurviveLock() = fixture { config ->
        open(config)
        ui { vm.navigate(Page.Assistant) }
        compose.onNodeWithText("在此设备记住登录").assertIsOn().performClick()
        waitFor { !ai.busy && ai.connected }
        assertFalse(ai.rememberLogin)
        compose.onNodeWithText("在此设备记住登录").assertIsOff()
        assertFalse(Assistant(vm, vm.viewModelScope).rememberLogin)
        ui { ai.apiLogin("fixture-only-" + newId()) }
        waitFor { !ai.busy }
        assertEquals("OpenAI API Key", ai.account)
        assertFalse(plain.exists())
        assertFalse(encrypted.exists())
        ui { vm.lock() }
        open(config)
        assertNull(ai.account)
        assertFalse(ai.rememberLogin)
        ui { ai.remember(true) }
        waitFor { !ai.busy && ai.connected }
        assertTrue(ai.rememberLogin)
    }

    @Test
    fun backgroundExpiryKeepsOnlySavedLogin() = fixture { config ->
        Assume.assumeTrue(
            InstrumentationRegistry.getArguments().getString("loomLoginWait") == "yes"
        )
        open(config)
        ui {
            vm.navigate(Page.Assistant)
            ai.apiLogin("fixture-only-" + newId())
        }
        waitFor { !ai.busy }
        assertEquals("OpenAI API Key", ai.account)
        ui {
            ai.draft = "unsent local test"
            vm.pause()
        }
        compose.waitUntil(75_000) {
            var stopped = false
            ui { stopped = !ai.connected && !ai.busy }
            stopped
        }
        assertTrue(saved.exists)
        assertFalse(plain.exists())
        assertNull(ai.account)
        assertTrue(ai.draft.isEmpty())
        ui {
            ai.open(config)
            assertFalse(ai.busy)
            vm.resume()
            vm.navigate(Page.Assistant)
        }
        waitFor { !ai.busy }
        assertTrue(ai.message, ai.connected)
        assertEquals(ai.message, "OpenAI API Key", ai.account)
        assertTrue(ai.draft.isEmpty())
        logout()
    }

    @Test
    fun unavailableLoginNeedsConfirmationToForget() =
        fixture(false) { config ->
            val session = saved
            runBlocking {
                session.access(SavedLogin.Operation.Start) {}
                plain.writeBytes(sample())
                session.access(SavedLogin.Operation.Confirm) {}
            }
            session.closed()
            ui {
                ai.open(config)
                vm.navigate(Page.Assistant)
            }
            waitFor { !ai.busy && ai.loginRecovery }
            compose.onNodeWithText("清除本机登录").performClick()
            compose.onNodeWithText("取消").performClick()
            assertTrue(saved.exists)
            compose.onNodeWithText("清除本机登录").performClick()
            compose.onNodeWithText("确认清除").performClick()
            waitFor { !ai.busy && !ai.loginRecovery }
            assertFalse(saved.exists || plain.exists())
            compose.onNodeWithText("重新连接").performClick()
            waitFor { !ai.busy && ai.connected }
            assertNull(ai.account)
        }

    // Synthetic account metadata in the pinned Core's managed-login document format.
    // No provider, browser, credential from a real account or network login is used.
    private fun sample(): ByteArray {
        val claims =
            obj(
                "email" to "sample@example.invalid",
                "exp" to nowSeconds() + 3600,
                "https://api.openai.com/auth" to
                    obj(
                        "chatgpt_plan_type" to "plus",
                        "chatgpt_account_id" to "test-workspace",
                    ),
            )
        val encoded =
            Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray())
        return obj(
                "auth_mode" to "chatgpt",
                "last_refresh" to Instant.now().toString(),
                "tokens" to
                    obj(
                        "id_token" to "e30.$encoded.fixture",
                        "access_token" to "test-access-only",
                        "refresh_token" to "test-refresh-only",
                        "account_id" to "test-workspace",
                    ),
            )
            .toString()
            .toByteArray()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        instrument.waitForIdleSync()
        android.os.SystemClock.sleep(280)
        val shot = checkNotNull(instrument.uiAutomation.takeScreenshot())
        val bitmap = Bitmap.createScaledBitmap(shot, 432, 432 * shot.height / shot.width, true)
        File(context.filesDir, "qa-${name}Small.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
        shot.recycle()
    }

    @Test
    fun restartManagedAccount() =
        fixture(phase != "offline") { config ->
            Assume.assumeTrue(phase in setOf("save", "offline", "restore", "signedOut"))
            when (phase) {
                "save" -> {
                    assertFalse(saved.exists)
                    open(config)
                    ui { vm.navigate(Page.Assistant) }
                    compose.onNodeWithText("在此设备记住登录").assertIsDisplayed()
                    screenshot("remember")
                    ui { vm.lock() }
                    val session = saved
                    runBlocking {
                        session.access(SavedLogin.Operation.Start) {}
                        plain.writeBytes(sample())
                        session.access(SavedLogin.Operation.Confirm) {}
                    }
                    session.closed()
                    assertTrue(encrypted.exists())
                    assertFalse(plain.exists())
                    val sealed = encrypted.readBytes().decodeToString()
                    assertFalse("test-refresh-only" in sealed || "example.invalid" in sealed)
                }
                "offline" -> {
                    val before = encrypted.readBytes()
                    ui { ai.open(config) }
                    waitFor { !ai.busy }
                    assertFalse(ai.connected)
                    assertNull(ai.account)
                    assertTrue(ai.loginRecovery)
                    assertArrayEquals(before, encrypted.readBytes())
                    assertFalse(plain.exists())
                }
                "restore" -> {
                    assertTrue(saved.exists)
                    open(config)
                    assertTrue(ai.message, ai.account?.startsWith("ChatGPT") == true)
                    assertTrue(ai.account!!.contains("example.invalid"))
                    ui { vm.navigate(Page.Assistant) }
                    compose.onNodeWithContentDescription("账号和额度").performClick()
                    compose.onNodeWithText("退出账号").assertIsDisplayed()
                    screenshot("restored")
                    compose.onNodeWithText("退出账号").performClick()
                    waitFor { !ai.busy && !ai.connected }
                    assertFalse(plain.exists())
                    assertFalse(saved.exists)
                }
                "signedOut" -> {
                    assertFalse(saved.exists)
                    open(config)
                    assertNull(ai.account)
                    assertFalse(plain.exists())
                }
            }
        }

    private val phase
        get() = InstrumentationRegistry.getArguments().getString("loomLoginPhase")

    @Test
    fun failedAndStaleOperationsCannotResurrectCredentials() = fixture {
        runBlocking {
            val first = saved
            first.access(SavedLogin.Operation.Start) {}
            plain.writeText("unconfirmed-test")
            first.holdCallback()
            assertFalse(plain.exists() || first.exists)
            val failed = runCatching {
                first.access(SavedLogin.Operation.Confirm) {
                    assertEquals("unconfirmed-test", plain.readText())
                    error("confirmation failed")
                }
            }
            assertTrue(failed.isFailure)
            assertFalse(first.exists || plain.exists())
            plain.writeText("confirmed-test")
            first.holdCallback()
            assertFalse(plain.exists() || first.exists)
            first.access(SavedLogin.Operation.Confirm) {}
            first.access(SavedLogin.Operation.Use) {
                assertEquals("confirmed-test", plain.readText())
                plain.writeText("rotated-test")
            }
            assertFalse(plain.exists())
            plain.writeText("interrupted-untrusted")
            val next = saved
            next.access(SavedLogin.Operation.Start) {
                assertEquals("rotated-test", plain.readText())
            }
            first.closed()
            assertTrue(runCatching { first.access(SavedLogin.Operation.Use) {} }.isFailure)
            val stopped = runCatching {
                next.access(SavedLogin.Operation.Logout) {
                    assertFalse(next.exists)
                    error("service offline")
                }
            }
            assertTrue(stopped.isFailure)
            assertFalse(next.exists || plain.exists())
            next.closed()
        }
    }
}
