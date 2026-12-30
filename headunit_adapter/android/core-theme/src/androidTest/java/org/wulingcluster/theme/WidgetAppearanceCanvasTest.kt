package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState

open class WidgetAppearanceCanvasTest {
    @get:Rule val temp = TemporaryFolder()
    private val image = ThemeWidget("mark", "图片", WidgetType.IMAGE, 10, 10, 80, 80,
        assetDark = "assets/logo.png", cornerRadius = 20f)
    private val mark = WidgetShadow("#FFFF0000", "#FF00FF00", dx = 10f, dy = 0f, blur = 2f)

    private fun art(paint: (Canvas) -> Unit) {
        val layer = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            paint(Canvas(layer))
            val file = File(temp.newFolder("assets"), "logo.png")
            file.outputStream().use { assertTrue(layer.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { layer.recycle() }
    }

    private fun pixels(block: (draw: (ThemeWidget, Boolean) -> Bitmap) -> Unit) {
        val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val renderer = ThemeCanvasRenderer()
        val manifest = ThemeManifest("appearance", "效果", width = 100, height = 100, minRuntime = 4)
        try {
            block { n, dark ->
                bmp.eraseColor(Color.BLACK)
                renderer.preview(Canvas(bmp), ThemePackage(manifest, listOf(n), temp.root.path),
                    StandardVehicleState(themeDark = dark), elapsedMs = 0L)
                bmp
            }
        } finally {
            renderer.clearCache()
            bmp.recycle()
        }
    }

    @Test fun oldCornersStaySquareAndEachAxisFlipsTheAuthoredImage() {
        art {
            it.drawColor(Color.BLUE)
            it.drawRect(0f, 0f, 40f, 40f, Paint().apply { color = Color.RED })
        }
        pixels { draw ->
            assertEquals(Color.RED, draw(image, true).getPixel(11, 11))
            val rounded = image.copy(effects = WidgetEffects(clipCorners = true))
            assertEquals(Color.BLACK, draw(rounded, true).getPixel(11, 11))
            val x = draw(image.copy(effects = WidgetEffects(mirrorX = true)), true)
            assertEquals(Color.RED, x.getPixel(70, 30))
            assertEquals(Color.BLUE, x.getPixel(30, 30))
            val both = draw(image.copy(effects = WidgetEffects(mirrorX = true, mirrorY = true)), true)
            assertEquals(Color.RED, both.getPixel(70, 70))
            assertEquals(Color.BLUE, both.getPixel(70, 30))
        }
    }

    @Test fun shadowFollowsOnlyPaintedPixelsAndCannotEscapeTheNode() {
        art { it.drawRect(12f, 24f, 44f, 56f, Paint().apply { color = Color.WHITE }) }
        val icon = image.copy(effects = WidgetEffects(shadow = mark))
        pixels { draw ->
            val frame = draw(icon, true)
            assertEquals(Color.WHITE, frame.getPixel(43, 50))
            assertTrue(Color.red(frame.getPixel(59, 50)) > 80)
            assertEquals(Color.BLACK, frame.getPixel(59, 20))
            assertEquals(Color.BLACK, frame.getPixel(75, 50))
            val day = draw(icon, false)
            assertTrue(Color.green(day.getPixel(59, 50)) > 80)
            val dial = draw(icon.copy(type = WidgetType.BACKGROUND, assetDark = "", colorLight = "#FFFFFF",
                effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE), shadow = mark)), false)
            assertEquals(Color.WHITE, dial.getPixel(50, 50))
            assertTrue(Color.green(dial.getPixel(81, 50)) > 80)
            assertEquals(Color.BLACK, dial.getPixel(81, 13))
            for (i in 0..99) {
                assertEquals(Color.BLACK, dial.getPixel(9, i))
                assertEquals(Color.BLACK, dial.getPixel(90, i))
                assertEquals(Color.BLACK, dial.getPixel(i, 9))
                assertEquals(Color.BLACK, dial.getPixel(i, 90))
            }
        }
    }

    @Test fun textShadowLeavesTheNextTextPaintClean() {
        val text = image.copy(type = WidgetType.TEXT, assetDark = "", colorDark = "#FFFFFF",
            format = "A", fontSize = 38f, bold = true)
        pixels { draw ->
            fun reds(bitmap: Bitmap) = (10..89).sumOf { y ->
                (10..89).count { x -> bitmap.getPixel(x, y).let { Color.red(it) > Color.green(it) + 40 } }
            }
            assertTrue(reds(draw(text.copy(effects = WidgetEffects(shadow = mark)), true)) > 20)
            assertEquals(0, reds(draw(text, true)))
        }
    }
}
