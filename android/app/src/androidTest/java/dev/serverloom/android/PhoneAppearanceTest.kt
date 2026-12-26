package dev.serverloom.android

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneAppearanceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun keepLookAcrossRecreationAndScrollSettings() {
        assumeTrue(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val previous = PhoneLook(app)
        val alternate = if (previous.mode == PhoneMode.Dark) PhoneMode.Light else PhoneMode.Dark
        val model = compose.runOnIdle { ViewModelProvider(compose.activity)[LoomModel::class.java] }
        compose.waitUntil(15_000) { model.ready }
        check(!model.locked)
        try {
            compose.runOnIdle { model.navigate(Page.Settings) }
            compose.onNodeWithText(alternate.label).performClick().assertIsSelected()
            compose.onNodeWithText("实色面板").performScrollTo().performClick()
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            compose.onNodeWithText(alternate.label).assertIsSelected()
            val saved = PhoneLook(app)
            check(saved.mode == alternate && saved.solid != previous.solid)
            compose.onNodeWithText("版本与更新").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("界面外观").performScrollTo().assertIsDisplayed()
        } finally {
            PhoneLook(app).apply {
                choose(previous.mode)
                useSolid(previous.solid)
            }
        }
    }
}
