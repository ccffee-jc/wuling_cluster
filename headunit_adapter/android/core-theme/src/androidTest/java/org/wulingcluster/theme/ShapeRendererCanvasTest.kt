package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShapeRendererCanvasTest {
    @Test
    fun shapeClippingAndStateAreIndependentAcrossRepeatedDraws() {
        val pixels = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(pixels)
            val renderer = ShapeRenderer()
            val bounds = RectF(10f, 10f, 70f, 70f)
            val widget = ThemeWidget(
                "s", "图形", WidgetType.BACKGROUND, 10, 10, 60, 60,
                colorDark = "#FF0000", colorLight = "#00FF00", stroke = 4f, cornerRadius = 0f,
            )
            for (kind in EffectShape.entries) {
                val node = widget.copy(
                    effects = WidgetEffects(shape = ShapeStyle(kind)), binding = if (kind == EffectShape.SEGMENTS) "soc" else "",
                )
                pixels.eraseColor(Color.TRANSPARENT)
                renderer.draw(canvas, node, bounds, true, Color.YELLOW, 50f)
                val points = IntArray(80 * 80)
                pixels.getPixels(points, 0, 80, 0, 0, 80, 80)
                assertTrue(kind.name, points.any { Color.red(it) > 0 })
                points.forEachIndexed { index, color ->
                    if (index % 80 !in 10..69 || index / 80 !in 10..69) assertEquals(kind.name, 0, color)
                }
            }
            val circle = widget.copy(effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE)))
            pixels.eraseColor(Color.TRANSPARENT)
            renderer.draw(canvas, circle, bounds, false, Color.YELLOW, null)
            assertEquals(Color.GREEN, pixels.getPixel(40, 40))
            assertEquals(0, pixels.getPixel(11, 11))
            renderer.draw(canvas, circle.copy(modeTint = true), bounds, true, Color.YELLOW, null)
            assertEquals(Color.YELLOW, pixels.getPixel(40, 40))
            pixels.eraseColor(Color.TRANSPARENT)
            val rect = widget.copy(
                borderWidth = 8f, borderOpacity = 50, borderColorDark = "#0000FF",
                effects = WidgetEffects(shape = ShapeStyle(EffectShape.RECT)),
            )
            renderer.draw(canvas, rect, bounds, true, Color.YELLOW, null)
            // The perimeter is a translucent border over the fill, including its outer half.
            val edge = pixels.getPixel(11, 40)
            assertEquals(255, Color.alpha(edge))
            assertTrue(Color.red(edge) in 126..129 && Color.blue(edge) in 126..129)
            assertEquals(Color.RED, pixels.getPixel(40, 40))
        } finally {
            pixels.recycle()
        }
    }
}
