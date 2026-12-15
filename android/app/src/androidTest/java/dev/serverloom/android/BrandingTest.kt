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
        val launcher = app.getDrawable(app.applicationInfo.icon) as AdaptiveIconDrawable
        assertNotNull(launcher.background)
        assertNotNull(launcher.foreground)
        if (Build.VERSION.SDK_INT >= 33) assertNotNull(launcher.monochrome)

        val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        fun pixels(): List<Int> =
            IntArray(128 * 128).apply { image.getPixels(this, 0, 128, 0, 0, 128, 128) }.toList()
        launcher.setBounds(0, 0, 128, 128)
        launcher.draw(Canvas(image))
        val colors = pixels()
        assertTrue(colors.contains(Color.rgb(50, 226, 198)))
        assertTrue(colors.contains(Color.rgb(96, 179, 255)))
        assertTrue(colors.contains(Color.rgb(11, 19, 33)))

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
