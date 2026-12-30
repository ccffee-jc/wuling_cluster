package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

/** Compare raw software Canvas pixels before any RGB -> YUV rounding or JPEG quantization. */
class IncrementalCanvasTest {
    private val preset = BuiltInPresets.f510sOemClean()

    private class PairOfCanvases(private val theme: ThemePackage) {
        private val actual = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        private val expected = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        private val dst = Canvas(actual)
        private val src = Canvas(expected)
        private val scratch = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        private val scratchCanvas = Canvas(scratch)
        private val accumulated = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        private val applyPatch = Canvas(accumulated)
        private val background = ThemeCanvasRenderer()
        private val backgroundLayer = LiveScene(theme)
        private val patch = DirtyRects(1280, 480)
        private val layer = LiveScene(theme)
        private val renderer = ThemeCanvasRenderer()
        private val reference = LiveScene(theme)
        private val full = ThemeCanvasRenderer()
        private val damage = DirtyRects(1280, 480)
        var partial = 0

        fun step(s: StandardVehicleState, now: Long) {
            if (layer.update(s, now)) {
                renderer.prepareLive(layer, s, damage, false)
                if (!damage.full && damage.count > 0) partial++
                if (damage.full || damage.count > 0)
                    renderer.composeLive(dst, layer, s, damage, true) {}
            }
            if (backgroundLayer.update(s, now)) {
                if (partial % 13 == 0) background.trimMemory()
                background.prepareLive(backgroundLayer, s, patch, false)
                if (patch.full || patch.count > 0) {
                    // Only the dirty coordinates can be read. Poison the rest of the bitmap.
                    scratch.eraseColor(Color.MAGENTA)
                    background.composeLive(
                        scratchCanvas,
                        backgroundLayer,
                        s,
                        patch,
                        true,
                        scratchOnly = true,
                    ) {}
                    if (patch.full) applyPatch.drawBitmap(scratch, 0f, 0f, null)
                    else {
                        val a = patch.coordinates
                        for (i in 0 until patch.count * 4 step 4) {
                            applyPatch.save()
                            applyPatch.clipRect(a[i], a[i + 1], a[i + 2], a[i + 3])
                            applyPatch.drawBitmap(scratch, 0f, 0f, null)
                            applyPatch.restore()
                        }
                    }
                }
            }
            // Rebuild the entire projection and all text runs at exactly the same animation phase.
            reference.update(s, now, true)
            reference.speed = layer.speed
            reference.power = layer.power
            full.prepareLive(reference, s, DirtyRects(1280, 480), true)
            full.renderLive(src, reference, s, false)
            full.renderLive(src, reference, s, true)
            assertTrue("Single canvas differs at $now", expected.sameAs(accumulated))
            if (!expected.sameAs(actual)) {
                val a = IntArray(1280 * 480)
                val b = IntArray(a.size)
                actual.getPixels(a, 0, 1280, 0, 0, 1280, 480)
                expected.getPixels(b, 0, 1280, 0, 0, 1280, 480)
                val pixels = a.indices.filter { a[it] != b[it] }
                val i = pixels.first()
                fail(
                    "t=$now: ${pixels.size} pixels differ, first at (${i%1280},${i/1280}) " +
                        "${a[i].toUInt().toString(16)} vs ${b[i].toUInt().toString(16)} " +
                        damage.coordinates.take(damage.count * 4)
                )
            }
        }
    }

    @Test
    fun movingArcsChangingColorBarsAndText() {
        val pair = PairOfCanvases(preset)
        repeat(110) { i ->
            val s =
                StandardVehicleState(
                    speedKmh = (i * 13) % 180,
                    powerPct = (i * 7) % 201 - 100,
                    powerKw = i - 50,
                    soc = (i * 3) % 101,
                    gear = if (i < 8) "P" else "D",
                    themeDark = i < 65,
                )
            pair.step(s, i * 34L)
        }
        assertTrue(pair.partial > 100)
    }

    @Test
    fun cardPagesWarningsGearsAndLamps() {
        val pair = PairOfCanvases(preset)
        var time = 5L
        for (page in listOf(0, 1, 2, 4, 5)) {
            val initial = StandardVehicleState(curPage = page)
            pair.step(initial, time++)
            val warning = initial.copy(faultPopupId = 731)
            pair.step(warning, time++)
            pair.step(
                warning.copy(
                    gear = "R",
                    evRangeKm = 101,
                    fuelRangeKm = 12,
                    tripKm = 26.7,
                    tireKpa = intArrayOf(180, 200, 185, 240),
                    tireTempC = intArrayOf(35, 36, 37, 38),
                    adasPopupId = 41,
                    swVersion = "v1.2",
                    odoKm = 151204,
                    lampWord1 = 15,
                    activeLamps = listOf("turn_left", "door_open", "low_beam", "hv_ready"),
                ),
                time++,
            )
            pair.step(initial, time++)
            // A large simultaneous telemetry update may legitimately exceed the eight-rect
            // budget. Isolated turn edges must still remain local on every dashboard page.
            val beforeTurn = pair.partial
            for (indicator in listOf("turn_right", "turn_left")) {
                val signal = initial.copy(activeLamps = listOf(indicator))
                val beforeEdge = pair.partial
                pair.step(signal, time++)
                assertEquals("page $page, $indicator on", beforeEdge + 1, pair.partial)
                time += 421
                pair.step(signal, time++)
                assertEquals("no local second blink", beforeEdge + 1, pair.partial)
                pair.step(initial, time++)
                assertEquals("page $page, $indicator off", beforeEdge + 2, pair.partial)
            }
            assertEquals(beforeTurn + 4, pair.partial)
        }
        assertTrue(pair.partial >= 25)
    }

    @Test
    fun conditionalLayersEraseOldImagesAndOverhangingText() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val image = File.createTempFile("sample", ".png", dir)
        try {
            val bitmap = Bitmap.createBitmap(22, 40, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.CYAN)
            image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val group =
                ThemeWidget(
                    "group",
                    "group",
                    WidgetType.GROUP,
                    20,
                    20,
                    600,
                    380,
                    condition = "gear:D",
                )
            val picture =
                ThemeWidget(
                    "img",
                    "img",
                    WidgetType.IMAGE,
                    72,
                    55,
                    100,
                    120,
                    parentId = "group",
                    assetDark = image.name,
                    opacity = 63,
                )
            val text =
                ThemeWidget(
                    "txt",
                    "txt",
                    WidgetType.TEXT,
                    68,
                    32,
                    22,
                    20,
                    binding = "speed_kmh",
                    fontSize = 40f,
                    parentId = "group",
                    overflow = "legacy",
                    opacity = 72,
                )
            val badge =
                ThemeWidget(
                    "badge",
                    "badge",
                    WidgetType.LAMP,
                    70,
                    22,
                    13,
                    12,
                    lampKey = "low_beam",
                    topSafety = true,
                )
            val gauge =
                ThemeWidget(
                    "arc",
                    "arc",
                    WidgetType.ARC_GAUGE,
                    84,
                    40,
                    140,
                    120,
                    binding = "power_pct",
                    opacity = 75,
                    reverse = true,
                    arcSweep = -300f,
                )
            val pair =
                PairOfCanvases(
                    preset.copy(
                        rootDirPath = dir.path,
                        widgets = listOf(group, picture, text, gauge, badge),
                    )
                )
            repeat(48) { i ->
                val s =
                    StandardVehicleState(
                        gear = if (i % 6 < 3) "P" else "D",
                        speedKmh = if (i % 4 == 0) 110 else 9,
                        powerPct = (i * 31) % 180 - 90,
                        activeLamps = if (i % 3 == 0) listOf("low_beam") else emptyList(),
                    )
                pair.step(s, i * 33L)
            }
            assertTrue(pair.partial > 40)
        } finally {
            image.delete()
        }
    }

    @Test
    fun largeArtworkSurvivesDayNightRebuildsAndMemoryPressure() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val image = File.createTempFile("large", ".png", dir)
        try {
            val src = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888)
            src.eraseColor(Color.BLUE)
            image.outputStream().use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
            src.recycle()
            val bg =
                ThemeWidget(
                    "base",
                    "base",
                    WidgetType.BACKGROUND,
                    0,
                    0,
                    1280,
                    480,
                    assetDark = image.name,
                    assetLight = image.name,
                    zIndex = 0,
                )
            val logo =
                ThemeWidget(
                    "logo",
                    "logo",
                    WidgetType.IMAGE,
                    430,
                    20,
                    116,
                    110,
                    assetDark = image.name,
                    condition = "gear:D",
                    topSafety = true,
                )
            val pair =
                PairOfCanvases(
                    preset.copy(
                        rootDirPath = dir.path,
                        widgets =
                            listOf(bg, logo) +
                                preset.widgets.filter { it.type == WidgetType.ARC_GAUGE },
                    )
                )
            repeat(24) {
                pair.step(
                    StandardVehicleState(
                        themeDark = it % 6 < 3,
                        gear = if (it % 2 == 0) "P" else "D",
                        speedKmh = 9 * it,
                    ),
                    it * 33L,
                )
            }
            assertTrue(pair.partial >= 14)
        } finally {
            image.delete()
        }
    }
}
