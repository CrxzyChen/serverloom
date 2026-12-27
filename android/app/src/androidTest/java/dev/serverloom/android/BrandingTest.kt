package dev.serverloom.android

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrandingTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun launcherNameFollowsLocale() {
        fun name(locale: Locale): String {
            val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
            return app.createConfigurationContext(config).getString(app.applicationInfo.labelRes)
        }
        assertEquals("巡燕", name(Locale.SIMPLIFIED_CHINESE))
        assertEquals("巡燕", name(Locale.TRADITIONAL_CHINESE))
        assertEquals("巡燕", name(Locale.forLanguageTag("zh-HK")))
        assertEquals("NodeTern", name(Locale.US))
    }

    @Test
    fun launcherAndNotificationRenderNatively() {
        val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        fun pixels(): List<Int> =
            IntArray(128 * 128).apply { image.getPixels(this, 0, 128, 0, 0, 128, 128) }.toList()
        for (night in listOf(false, true)) {
            val config = Configuration(app.resources.configuration).apply {
                val mode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val context = app.createConfigurationContext(config)
            val launcher = context.getDrawable(app.applicationInfo.icon) as AdaptiveIconDrawable
            assertNotNull(launcher.background)
            assertNotNull(launcher.foreground)
            if (Build.VERSION.SDK_INT >= 33) assertNotNull(launcher.monochrome)
            image.eraseColor(Color.TRANSPARENT)
            launcher.setBounds(0, 0, 128, 128)
            launcher.draw(Canvas(image))

            // The wing and tail now use gradients. Check their positions and hues
            // inside the safe zone without depending on a device's exact interpolation.
            val wing = image.getPixel(50, 43)
            val tail = image.getPixel(59, 78)
            val glass = image.getPixel(64, 24)
            assertTrue(Color.green(wing) > Color.red(wing) + 55 && Color.green(wing) > 165)
            assertTrue(Color.blue(tail) > Color.green(tail) + 25 && Color.blue(tail) > 180)
            assertEquals(255, Color.alpha(glass))
            assertTrue(if (night) Color.red(glass) < 80 else Color.red(glass) > 175)
        }

        image.eraseColor(Color.TRANSPARENT)
        val notification = checkNotNull(app.getDrawable(R.drawable.ic_event))
        notification.setBounds(0, 0, 128, 128)
        notification.draw(Canvas(image))
        val solid = pixels().filter { Color.alpha(it) == 255 }
        assertTrue(solid.size in 2000..7000)
        assertTrue(solid.all { it == Color.WHITE })
        image.recycle()
    }
}
