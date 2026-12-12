package com.collie.client

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.util.TypedValue
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrandResourcesTest {
    @Test fun adaptiveIconRendersWithWarmV4PaletteAndMonochromeLayer() {
        val context = RuntimeEnvironment.getApplication()
        val icon = context.getDrawable(R.mipmap.ic_launcher)!!
        assertTrue(icon is AdaptiveIconDrawable)
        val xml = context.resources.getXml(R.mipmap.ic_launcher)
        val tags = mutableSetOf<String>()
        while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) tags += xml.name
        }
        xml.close()
        assertTrue(tags.containsAll(listOf("adaptive-icon", "background", "foreground", "monochrome")))
        val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, 192, 192)
        icon.draw(Canvas(bitmap))
        var opaquePixels = 0
        for (y in 0 until 192) for (x in 0 until 192) {
            val c = bitmap.getPixel(x, y)
            if (Color.alpha(c) > 240) {
                opaquePixels++
                assertTrue("Black/blue/green pixel at $x,$y", Color.red(c) >= 79 && Color.red(c) >= Color.green(c) && Color.green(c) >= Color.blue(c))
            }
        }
        assertTrue(opaquePixels > 18000)
        val file = File("build/outputs/v110/adaptive-icon.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun startupBackground(): Int {
        val theme = RuntimeEnvironment.getApplication().resources.newTheme()
        theme.applyStyle(R.style.Theme_Collie, true)
        val value = TypedValue()
        assertTrue(theme.resolveAttribute(android.R.attr.windowBackground, value, true))
        return value.data
    }
    @Test fun lightStartupBackgroundMatchesComposeTheme() { assertEquals(Color.rgb(247,246,242), startupBackground()) }
    @Test @Config(qualifiers = "night")
    fun darkStartupBackgroundDoesNotFlashWhite() { assertEquals(Color.rgb(14,17,23), startupBackground()) }
}
