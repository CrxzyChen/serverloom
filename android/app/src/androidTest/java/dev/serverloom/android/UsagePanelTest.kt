package dev.serverloom.android

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drive the real panel with synthetic samples. Never issue a quota request from this test. */
@RunWith(AndroidJUnit4::class)
class UsagePanelTest {
    @get:Rule val compose = createComposeRule()

    @Before fun isolated() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
    }

    @Test fun readsOnlyOnDemandAndHidesInapplicableActions() {
        val calls = AtomicInteger()
        val reads = AtomicInteger()
        val chatGpt = mutableStateOf(false)
        val completed = mutableStateOf(false)
        compose.setContent {
            Column {
                AssistantUsage(chatGpt.value, completed.value, {
                    if (calls.incrementAndGet() == 1) PlanQuota(QuotaWindow(0, 300, null))
                    else PlanQuota()
                }, { reads.incrementAndGet(); 2048L })
            }
        }
        compose.onNodeWithText("查询 ChatGPT 套餐余量").assertDoesNotExist()
        compose.onNodeWithText("查看上一轮运行占用").assertDoesNotExist()
        compose.runOnIdle { completed.value = true }
        compose.onNodeWithText("查看上一轮运行占用").assertIsDisplayed()
        assertEquals(0, reads.get())
        compose.onNodeWithText("查看上一轮运行占用").performClick()
        compose.onNodeWithText("2 KiB", substring = true).assertIsDisplayed()
        compose.runOnIdle { chatGpt.value = true }
        compose.onNodeWithText("查询 ChatGPT 套餐余量").assertIsDisplayed()
        assertEquals(0, calls.get())
        compose.onNodeWithText("查询 ChatGPT 套餐余量").performClick()
        compose.onNodeWithText("剩余 0%", substring = true).assertIsDisplayed()
        compose.onNodeWithText("刷新套餐余量").performClick()
        compose.onNodeWithText("暂未提供余量", substring = true).assertIsDisplayed()
        compose.onNodeWithText("剩余 0%", substring = true).assertDoesNotExist()
        assertEquals(2, calls.get())
        assertEquals(1, reads.get())
    }

    @Test fun backgroundAndResumeRemoveReadingsAndNeverPoll() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val calls = AtomicInteger()
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                Column {
                    AssistantUsage(true, false, {
                        calls.incrementAndGet()
                        PlanQuota(QuotaWindow(39, 300, null))
                    }, { null })
                }
            }
        }
        compose.onNodeWithText("查询 ChatGPT 套餐余量").performClick()
        compose.onNodeWithText("剩余 39%", substring = true).assertIsDisplayed()
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.onNodeWithText("39%", substring = true).assertDoesNotExist()
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("查询 ChatGPT 套餐余量").assertIsEnabled()
        compose.onNodeWithText("39%", substring = true).assertDoesNotExist()
        assertEquals(1, calls.get())
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
    }

    @Test fun discardedVisitNeverRevealsLateResultsOrStartsAnotherRead() {
        val calls = AtomicInteger()
        val deferred = CompletableDeferred<PlanQuota>()
        val session = mutableStateOf(0)
        compose.setContent {
            key(session.value) {
                Column {
                    AssistantUsage(true, false, { calls.incrementAndGet(); deferred.await() }, { null })
                }
            }
        }
        compose.onNodeWithText("查询 ChatGPT 套餐余量").performClick()
        compose.onNodeWithText("正在查询…").assertIsNotEnabled()
        compose.runOnIdle { session.value++ }
        compose.onNodeWithText("查询 ChatGPT 套餐余量").assertIsEnabled()
        deferred.complete(PlanQuota(QuotaWindow(87, 300, null)))
        compose.waitForIdle()
        compose.onNodeWithText("87%", substring = true).assertDoesNotExist()
        assertEquals(1, calls.get())
    }
}
