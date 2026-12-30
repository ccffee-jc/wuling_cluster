package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_LEFT_WING

/** Compare the actual OEM foreground with the exported tree, independent of editor metadata. */
class OfficialDialCanvasTest {
    private val original = ThemePackage(
        ThemeManifest("reference", "左翼", width = 380, height = 376),
        listOf(NAV_LEFT_WING.create("wing", 380, 376)),
    )
    private val converted = OfficialTemplates.convert(original, "wing", "F510S").let {
        ThemePackage(it.portableManifest(), ThemePackage.parseWidgets(it.toLayoutJson(), 2))
    }

    @Test fun speedScaleSaturatesButDigitsRemainLiveAbove180() {
        val image = Bitmap.createBitmap(380, 376, Bitmap.Config.ARGB_8888)
        val renderer = ThemeCanvasRenderer()
        try {
            val state = StandardVehicleState(modelId = "F510S", themeDark = true, vehicleFresh = true)
            fun digits(pkg: ThemePackage, kmh: Int): IntArray {
                image.eraseColor(Color.BLACK)
                renderer.preview(Canvas(image), pkg, state.copy(speedKmh = kmh), elapsedMs = 1000)
                return IntArray(214 * 98).also { image.getPixels(it, 0, 214, 85, 101, 214, 98) }
            }
            val top = digits(original, 180)
            val over = digits(original, 188)
            assertFalse("180 and 188 must have different digits", top.contentEquals(over))
            assertEquals(L31AuroraWingLogic.speedAngle(180), L31AuroraWingLogic.speedAngle(188), .001f)
            for (layout in listOf(original, converted)) {
                val a = digits(layout, 180)
                val b = digits(layout, 188)
                assertTrue("missing digit change", a.indices.count { abs(Color.red(a[it]) - Color.red(b[it])) > 40 } > 200)
            }
        } finally {
            image.recycle()
            renderer.clearCache()
        }
    }

    @Test fun editsAffectOnlyTheSelectedLeafAfterExport() {
        val speed = converted.widgets.single { it.visual == OfficialDial.SPEED }
        val before = converted.copy(widgets = listOf(speed.copy(parentId = "")))
        val after = before.copy(widgets = listOf(before.widgets.single().copy(
            y = speed.y - 48, fontSize = 64f, colorDark = "#FF3020", bold = false,
        )))
        val flat = after.copy(widgets = ThemePackage.parseWidgets(after.toLayoutJson(), 2))
        val image = Bitmap.createBitmap(380, 376, Bitmap.Config.ARGB_8888)
        val renderer = ThemeCanvasRenderer()
        val values = IntArray(image.width * image.height)
        val state = StandardVehicleState(speedKmh = 86, themeDark = true)
        fun paint(pkg: ThemePackage): List<Int> {
            image.eraseColor(Color.BLACK)
            renderer.preview(Canvas(image), pkg, state, elapsedMs = 150)
            image.getPixels(values, 0, 380, 0, 0, 380, 376)
            return values.indices.filter { Color.red(values[it]) > 100 || Color.green(values[it]) > 100 }
        }
        try {
            val original = paint(before)
            val changed = paint(flat)
            assertTrue(original.size > 1000 && changed.size in 100 until original.size)
            assertTrue(changed.map { it / 380 }.average() < original.map { it / 380 }.average() - 30)
            assertTrue(changed.all { Color.red(values[it]) > Color.green(values[it]) * 2 })

            val needle = converted.widgets.single { it.visual == OfficialDial.NEEDLE }
            val custom = converted.copy(widgets = listOf(needle.copy(
                parentId = "", modeTint = false, accentColor = "#00FF00", binding = "soc", max = 100f,
            )))
            val dots = paint(custom)
            assertTrue("edited needle must not redraw a generic dial", dots.size in 15..400)
            assertTrue(dots.any { Color.green(values[it]) > 180 && Color.red(values[it]) < 20 })
        } finally {
            renderer.clearCache()
            image.recycle()
        }
    }

    @Test fun rawAndExpandedDialAcrossDayModeCruiseAndPower() {
        val base = Bitmap.createBitmap(380, 376, Bitmap.Config.ARGB_8888)
        val target = Bitmap.createBitmap(380, 376, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(base.width * base.height)
        val result = IntArray(pixels.size)
        val renderer = ThemeCanvasRenderer()
        try {
            for (dark in listOf(true, false)) for (tone in L31ColorTone.entries) {
                renderer.setL31VisualPrefs(L31VisualPrefs(colorTone = tone))
                for (speed in listOf(0, 86, 128, 180)) {
                    val sample = StandardVehicleState(
                        modelId = "F510S", themeDark = dark, speedKmh = speed,
                        powerKw = if (speed == 86) -18 else 32,
                        powerPct = when (speed) { 0 -> 0; 86 -> -40; 128 -> 24; else -> 90 },
                        driveMode = when (speed) { 86 -> "E"; 180 -> "S"; else -> "N" },
                        driverAssist = if (speed == 128) DriverAssistState(
                            (2L shl 19) or (98L shl 8) or (1L shl 5), 0L,
                        ) else null,
                    )
                    fun render(out: Bitmap, pkg: ThemePackage, dest: IntArray) {
                        out.eraseColor(if (dark) Color.BLACK else Color.WHITE)
                        renderer.preview(Canvas(out), pkg, sample, elapsedMs = 150)
                        out.getPixels(dest, 0, 380, 0, 0, 380, 376)
                    }
                    render(base, original.originalInstrument(), pixels)
                    render(target, converted, result)
                    // The native dial is composited from an ARGB layer. The independent
                    // nodes blend onto the dashboard directly, with small rounding differences.
                    val label = "dark=$dark tone=$tone speed=$speed"
                    var significant = 0
                    for (i in result.indices) {
                        if (pixels[i] == result[i]) continue
                        if (abs(Color.red(pixels[i]) - Color.red(result[i])) > 12 ||
                            abs(Color.blue(pixels[i]) - Color.blue(result[i])) > 12 ||
                            abs(Color.green(pixels[i]) - Color.green(result[i])) > 12) significant++
                    }
                    assertTrue("$label changed=$significant", significant < 100)
                    if (speed == 0) {
                        for (mark in converted.widgets.filter { it.visual.startsWith("native.dial.mark") }) {
                            render(target, converted.copy(widgets = converted.widgets - mark), result)
                            var ink = 0
                            for (y in mark.y until mark.y + mark.height) for (x in mark.x until mark.x + mark.width) {
                                val i = y * 380 + x
                                if (abs(Color.red(pixels[i]) - Color.red(result[i])) > 32) ink++
                            }
                            assertTrue("$label ${mark.label} glyph pixels=$ink", ink > 6)
                        }
                    }
                }
            }
        } finally {
            renderer.clearCache()
            base.recycle()
            target.recycle()
        }
    }
}
