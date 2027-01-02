package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ThemeCanvasRenderer.OverlayPass
import kotlin.math.abs

/** Inject already decoded pixels. No codec, files, vehicle or network are needed. */
class VideoOverlayCanvasTest {
    private val movie = ThemeWidget(
        "movie", "Movie", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0,
        wallpaper = Wallpaper(listOf(WallpaperRule(style = WallpaperStyle(
            kind = "video", asset = "videos/test.mp4", fps = 60, dim = 18,
        )))),
    )
    private val panel = ThemeWidget("panel", "Panel", WidgetType.BACKGROUND, 60, 35, 390, 350,
        zIndex = 1, opacity = 70, cornerRadius = 22f)
    private val speed = ThemeWidget("speed", "Speed", WidgetType.TEXT, 120, 150, 205, 90,
        zIndex = 2, binding = "speed_kmh", fontSize = 76f)
    private val turn = ThemeWidget("turn", "Turn", WidgetType.LAMP, 170, 60, 55, 45,
        zIndex = 3, lampKey = "turn_left", topSafety = true)
    private val warning = ThemeWidget("warning", "Warn", WidgetType.LAMP, 620, 355, 70, 45,
        zIndex = 4, lampKey = "seat_belt", topSafety = true, blinkMs = 125)
    private val theme = ThemePackage(ThemeManifest("movie", "Movie"), listOf(movie, panel, speed, turn, warning))

    private class Output(theme: ThemePackage) {
        val layer = LiveScene(theme)
        // Use the actual safety bar and its tint, scale and protection logic. A white
        // antialiased glyph supplies deterministic alpha without the head unit's APK.
        val renderer = ThemeCanvasRenderer().apply {
            showAllIconsPreview = false
            setIconProvider(object : ClusterIconProvider {
                override val factoryPalette = true
                private val glyph = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply {
                    Canvas(this).drawCircle(20f, 20f, 17.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
                }
                override fun loadIcon(fileName: String) = glyph
            })
        }
        val pixels = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(pixels)
        val priority = PriorityRegions()
        val damage = DirtyRects(1280, 480)

        fun protectedAt(x: Int, y: Int): Boolean {
            val bits = priority.mask?.get(y / 16 * 80 + x / 16)?.toInt() ?: return false
            return bits and (1 shl (y % 16 / 2)) != 0
        }

        fun step(s: StandardVehicleState, now: Long, image: Bitmap?, newVideo: Boolean,
                 cache: Boolean, reset: Boolean = false, forceFull: Boolean = reset,
                 external: Boolean = false): OverlayPass {
            layer.update(s, now, reset, advanceRoad = s.gear == "D" && s.speedKmh > 0)
            if (newVideo) {
                if (image == null) layer.videoFrames.clear()
                else layer.videoFrames["movie"] = WallpaperFrame(image, now)
                layer.wallpaperChanged("movie")
            }
            renderer.prepareLive(layer, s, damage, forceFull, cacheVideoOverlay = cache)
            priority.begin(damage)
            try {
                renderer.composeLive(canvas, layer, s, damage, safetyOverlay = true, reuseVideoDecor = true) {
                    if (external) it.drawColor(Color.BLUE)
                }
                // Mark a separate, later overlay to check the parent's tracker is restored.
                if (s.gear == "R") PriorityRegions.mark(canvas, 80f, 40f, 95f, 55f)
            } finally {
                priority.end()
            }
            return renderer.lastOverlayPass
        }
    }

    // Reproduce the 29 authored nodes of cyber_pulse_60fps_bench in memory. Keep the
    // real component templates: TIRE_STATUS, ENERGY and SAFETY_BAR expand at runtime.
    private fun dashboard(): ThemePackage {
        val widgets = mutableListOf(movie.copy(zIndex = -100))
        fun card(id: String, x: Int, y: Int, w: Int, h: Int, radius: Float, center: Boolean = false) {
            widgets.add(ThemeWidget(id, id, WidgetType.BACKGROUND, x, y, w, h,
                colorDark = if (center) "#AD050E1E" else "#94061224",
                colorLight = if (center) "#AD0A1A30" else "#940A1A30", cornerRadius = radius,
                stroke = 2f, effects = WidgetEffects(shape = ShapeStyle(count = 16, length = 16f))))
        }
        fun component(kind: ClusterComponent, x: Int, y: Int, width: Int, height: Int) {
            widgets.add(kind.create(kind.name.lowercase(), 1280, 480).copy(
                x = x, y = y, width = width, height = height))
        }
        fun metric(key: String, format: String, x: Int, y: Int, width: Int, color: String) {
            widgets.add(ThemeWidget("metric${widgets.size}", key, WidgetType.TEXT, x, y, width,
                if (y == 422) 34 else 32, binding = key, format = format, colorDark = color,
                fontSize = if (y == 348) 20f else 18f, bold = y == 348,
                condition = if (key == "app.confirmedHz") "eq:app.confirmation.paced:1" else "has:$key"))
        }
        card("panel_left", 24, 104, 344, 362, 24f)
        widgets.add(ThemeWidget("ticks_left", "Ticks", WidgetType.BACKGROUND, 48, 114, 296, 296,
            colorDark = "#BF00E5FF", colorLight = "#BF00B8D4", stroke = 3f, cornerRadius = 0f,
            effects = WidgetEffects(shape = ShapeStyle(EffectShape.TICKS, filled = false, count = 41, length = 16f))))
        card("panel_center", 384, 342, 512, 124, 18f, center = true)
        card("panel_right_top", 912, 104, 344, 144, 20f)
        card("panel_right_bot", 912, 256, 344, 210, 20f)
        component(ClusterComponent.SAFETY_BAR, 0, 0, 1280, 104)
        widgets.add(ThemeWidget("speed_arc", "Speed", WidgetType.ARC_GAUGE, 48, 114, 296, 296,
            binding = "speed_kmh", stroke = 11f, modeTint = true))
        widgets.add(ThemeWidget("soc_arc", "SOC", WidgetType.ARC_GAUGE, 74, 140, 244, 244,
            binding = "soc", stroke = 5f))
        widgets.add(ThemeWidget("speed", "Speed", WidgetType.GROUP, 86, 172, 220, 176))
        widgets.add(ThemeWidget("speed_value", "Value", WidgetType.TEXT, 0, 0, 220, 127,
            parentId = "speed", topSafety = true, binding = "speed_kmh", fontSize = 99f, bold = true))
        widgets.add(ThemeWidget("speed_unit", "Unit", WidgetType.TEXT, 0, 127, 220, 47,
            parentId = "speed", topSafety = true, format = "km/h", bold = true))
        component(ClusterComponent.POWER_RAIL, 42, 406, 308, 52)
        component(ClusterComponent.CRUISE, 318, 108, 72, 146)
        component(ClusterComponent.POWER_STATE, 496, 106, 288, 74)
        component(ClusterComponent.ASSIST_ROAD, 404, 186, 472, 118)
        component(ClusterComponent.ENERGY_FLOW, 398, 308, 484, 30)
        metric("app.frameLimit", "上限 %s fps", 396, 348, 160, "#00E5FF")
        metric("app.drawFps", "绘制 %s fps", 560, 348, 160, "#7CFFCB")
        metric("app.confirmedHz", "确认 %s fps", 724, 348, 164, "#FFD54F")
        metric("app.delivery.ackP95Ms", "ACK P95 %sms", 396, 384, 190, "#FF80AB")
        metric("app.lastFrameKb", "帧 %s KB", 590, 384, 150, "#B3E5FC")
        metric("app.sentQuality", "Q%s", 744, 384, 140, "#CE93D8")
        widgets.add(ThemeWidget("odo_trip", "ODO", WidgetType.TEXT, 396, 422, 320, 34,
            binding = "odo_trip", fontSize = 20f, colorDark = "#E0F7FA"))
        metric("app.cpuPercent", "CPU %s%%", 724, 422, 160, "#80CBC4")
        component(ClusterComponent.ENERGY, 922, 108, 322, 132)
        component(ClusterComponent.SEGMENTS, 924, 234, 318, 16)
        component(ClusterComponent.TIRE_STATUS, 916, 260, 334, 202)
        component(ClusterComponent.ALERTS, 380, 104, 520, 112)
        assertEquals(29, widgets.size)
        return theme.copy(widgets = widgets)
    }

    // Direct composition rounds each source-over operation. The cached path rounds
    // when forming the translucent HUD and once more when applying it to the video.
    // Measure the complete frame before NV21 conversion and JPEG quantization.
    private class RgbComparison {
        private val a = IntArray(1280 * 480)
        private val b = IntArray(a.size)
        var peak = 0
        var worstMean = 0.0

        fun check(label: String, expected: Bitmap, actual: Bitmap, exact: Boolean = false) {
            if (expected.sameAs(actual)) return
            expected.getPixels(a, 0, 1280, 0, 0, 1280, 480)
            actual.getPixels(b, 0, 1280, 0, 0, 1280, 480)
            var total = 0L
            var max = 0
            var worst = 0
            var changed = 0
            for (i in a.indices) {
                if (a[i] == b[i]) continue
                changed++
                if (a[i] ushr 24 != b[i] ushr 24) fail("$label alpha at (${i % 1280}, ${i / 1280})")
                for (shift in 0..16 step 8) {
                    val delta = abs((a[i] ushr shift and 255) - (b[i] ushr shift and 255))
                    total += delta
                    if (delta > max) {
                        max = delta
                        worst = i
                    }
                }
            }
            val mean = total.toDouble() / (a.size * 3)
            val details = "$label changed=$changed, max=$max, mean=$mean, at (${worst % 1280}, ${worst / 1280}) " +
                "${a[worst].toUInt().toString(16)} vs ${b[worst].toUInt().toString(16)}"
            if (exact) fail(details)
            assertTrue(details, max <= 3 && mean <= 0.20)
            peak = maxOf(peak, max)
            worstMean = maxOf(worstMean, mean)
        }
    }

    private fun assertProtection(label: String, expected: Output, actual: Output) {
        assertEquals(label, expected.priority.count, actual.priority.count)
        assertArrayEquals(label, expected.priority.mask, actual.priority.mask)
    }

    @Test fun complexDashboardMatchesFullDrawingAndFreshOverlayDuringPlayback() {
        val complex = dashboard()
        val cached = Output(complex)
        val rebuilt = Output(complex)
        val direct = Output(complex)
        val source = bitmap()
        val colors = RgbComparison()
        val parked = StandardVehicleState(
            modelId = "F510S", vehicleFresh = true, curPage = 2, soc = 66, evRangeKm = 79, fuelRangeKm = 837,
            tireKpa = intArrayOf(228, 222, 230, 225), tireTempC = intArrayOf(16, 11, 16, 10),
            faultPopupId = 74, activeLamps = listOf("epb_work", "seat_belt"), powertrainCode = 1,
            energyFlowRaw = 0, odoKm = 38643L, tripKm = 456.7, clockText = "11:08",
        )
        val flashing = parked.copy(adasCollisionState = 2, activeLamps = parked.activeLamps + "adas_collision")
        val driving = parked.copy(gear = "D", faultPopupId = 0, activeLamps = listOf("hv_ready"))
        val oldProvider = ThemeRuntimeSource.provider
        var patches = 0
        var reuses = 0
        var drawFps = 29
        try {
            ThemeRuntimeSource.provider = {
                mapOf("app.frameLimit" to 30, "app.drawFps" to drawFps, "app.confirmation.paced" to 0,
                    "app.confirmedHz" to 14, "app.delivery.ackP95Ms" to 66, "app.lastFrameKb" to 169,
                    "app.sentQuality" to 86, "app.cpuPercent" to 117)
            }
            repeat(32) { i ->
                val state = when (i) {
                    0, 1 -> parked
                    2, 3, 4 -> flashing // the second-row lamp is off at 136 ms
                    5 -> driving.copy(activeLamps = listOf("turn_left"))
                    in 6..9 -> driving
                    10, 11 -> driving.copy(tireKpa = intArrayOf(140, 222, 230, 225),
                        tireAlert = intArrayOf(1, 0, 0, 0), activeLamps = listOf("tire_pressure"))
                    else -> driving.copy(speedKmh = (i - 11) * 6, powerPct = (i - 18) * 5,
                        powerKw = i - 18, energyFlowRaw = if (i < 20) 3 else 1,
                        soc = if (i < 24) 66 else 16, themeDark = i < 26)
                }
                if (i == 24) drawFps = 21
                // More than one second between runtime samples, independent of wall-clock phase.
                val time = i * 34L + if (i >= 24) 1001L else 0L
                val video = i !in listOf(2, 4, 5, 10)
                if (video) {
                    source.eraseColor(Color.rgb(i * 7, 255 - i * 8, (i * 89) % 256))
                    Canvas(source).drawRect(i * 33f, 0f, i * 33f + 119f, 480f,
                        Paint().apply { color = if (i % 2 == 0) Color.BLACK else Color.WHITE })
                }
                val pass = cached.step(state, time, source, video, cache = true)
                val label = "dashboard frame $i ($pass)"
                when (pass) {
                    OverlayPass.REUSE -> reuses++
                    OverlayPass.PATCH -> patches++
                    OverlayPass.REBUILD -> Unit
                    OverlayPass.OFF -> fail("$label unexpected fallback")
                }
                // Force repaint, not scene reset. All three instances keep identical gauge,
                // animation and blink phases, even for telemetry-only frames.
                assertEquals(label, OverlayPass.REBUILD, rebuilt.step(state, time, source, video,
                    cache = true, forceFull = true))
                assertEquals(label, OverlayPass.OFF, direct.step(state, time, source, video,
                    cache = false, forceFull = true))
                colors.check("$label incremental", rebuilt.pixels, cached.pixels, exact = true)
                colors.check("$label direct", direct.pixels, cached.pixels)
                assertProtection("$label rebuilt mask", rebuilt, cached)
                assertProtection("$label direct mask", direct, cached)
                if (i == 0) {
                    val live = cached.layer
                    val eligible = live.normal.filter { staticVideoShape(it) }
                    println("dashboard normal=${live.normal.size}, safety=${live.safety.size}, " +
                        "staticShapeCandidates=${eligible.size}, ticks=${eligible.count { it.effects?.shape?.kind == EffectShape.TICKS }}")
                    assertTrue("official top bar should be visible", live.officialTopVisible)
                    assertTrue("EPB protection", cached.protectedAt(978, 26))
                    assertTrue("seat belt protection", cached.protectedAt(892, 26))
                }
                if (i == 1) assertEquals(label, OverlayPass.REUSE, pass)
                if (i == 2 || i == 4) assertEquals("$label collision warning", i == 2, cached.protectedAt(454, 76))
                if (i == 5 || i == 6) assertEquals("$label turn signal", i == 5, cached.protectedAt(425, 26))
            }
            assertTrue("video-only frames should reuse the HUD", reuses > 0)
            assertTrue("lamp changes should update the affected region", patches > 0)
            println("dashboard RGB max=${colors.peak}, worst frame MAE=${colors.worstMean}, patches=$patches, reuses=$reuses")
        } finally {
            ThemeRuntimeSource.provider = oldProvider
        }
    }

    private fun bitmap() = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888).apply {
        density = Bitmap.DENSITY_NONE
        setHasAlpha(false)
    }

    @Test fun movingEnergyFlowKeepsTheActualVideoFramePhaseBetweenTimerTicks() {
        val flow = ClusterComponent.ENERGY_FLOW.create("flow", 1280, 480).copy(x = 398, y = 308, width = 484)
        val dashboard = theme.copy(widgets = listOf(movie, flow))
        val cached = Output(dashboard)
        val rebuilt = Output(dashboard)
        val source = bitmap().apply { eraseColor(Color.BLACK) }
        val car = StandardVehicleState(vehicleFresh = true, powertrainCode = 1, energyFlowRaw = 3)
        // The timer can wake an otherwise idle dashboard every 66 ms. A playing movie
        // supplies frames in between, and each arrow depends on the exact frame time.
        for (time in listOf(0L, 17L, 34L, 51L, 67L, 84L)) {
            cached.step(car, time, source, true, cache = true)
            rebuilt.step(car, time, source, true, cache = true, forceFull = true)
            assertTrue("stale energy flow at $time", cached.pixels.sameAs(rebuilt.pixels))
        }
    }

    @Test fun pairedHighVoltageLightsUpdateProtectionEvenWhenTheCaptionIsUnchanged() {
        val source = bitmap().apply { eraseColor(Color.BLACK) }
        for ((binding, otherLamp) in listOf("hv" to "hv_ready", "hv_ready" to "hv")) {
            val custom = theme.copy(widgets = listOf(movie, speed.copy(binding = binding)))
            val cached = Output(custom)
            val direct = Output(custom)
            val car = StandardVehicleState(vehicleFresh = true)
            val lit = car.copy(activeLamps = listOf(otherLamp))
            for ((i, s) in listOf(car, lit, lit, car).withIndex()) {
                val ts = i * 33L
                cached.step(s, ts, source, newVideo = i != 1, cache = true)
                direct.step(s, ts, source, newVideo = true, cache = false, forceFull = true)
                assertEquals("$binding with $otherLamp, frame $i", s == lit, cached.priority.count > 0)
                assertProtection("$binding mask on frame $i", direct, cached)
            }
        }
    }

    @Test fun aLampEdgeDoesNotForceAnUnrelatedAnimationBetweenMovieFrames() {
        val flow = ClusterComponent.ENERGY_FLOW.create("flow", 1280, 480).copy(x = 398, y = 308, width = 484)
        val output = Output(theme.copy(widgets = listOf(movie, flow, turn)))
        val source = bitmap().apply { eraseColor(Color.BLACK) }
        val car = StandardVehicleState(vehicleFresh = true, powertrainCode = 1, energyFlowRaw = 3)
        output.step(car, 0, source, newVideo = true, cache = true)
        val turning = car.copy(activeLamps = listOf("turn_left"))
        assertEquals(OverlayPass.PATCH, output.step(turning, 17, source, newVideo = false, cache = true))
        assertTrue(output.protectedAt(195, 82))
        assertFalse(output.damage.intersects(398, 308, 882, 338))
        assertEquals(OverlayPass.PATCH, output.step(turning, 34, source, newVideo = true, cache = true))
    }

    @Test fun cachedPixelsAndProtectionFollowSpeedLampsBlinksAndPageChanges() {
        val cached = Output(theme)
        val rebuilt = Output(theme)
        val source = bitmap()
        val car = StandardVehicleState(speedKmh = 88, activeLamps = listOf("turn_left", "seat_belt"))
        fun check(now: Long, state: StandardVehicleState, expected: OverlayPass, video: Boolean = true) {
            if (video) source.eraseColor(Color.rgb(now.toInt() % 255, 137, 65))
            val pass = cached.step(state, now, source, video, cache = true)
            assertEquals("pass at $now", expected, pass)
            assertEquals("output damage at $now", video, cached.damage.full)
            rebuilt.step(state, now, source, video, cache = true, forceFull = true)
            assertTrue("stale HUD at $now", cached.pixels.sameAs(rebuilt.pixels))
            assertEquals(rebuilt.priority.count, cached.priority.count)
            assertArrayEquals(rebuilt.priority.mask, cached.priority.mask)
        }
        check(0, car, OverlayPass.REBUILD)
        val both = cached.priority.count
        assertTrue(both > 0)
        check(33, car, OverlayPass.REUSE)
        check(66, car.copy(speedKmh = 9), OverlayPass.PATCH)
        check(99, car, OverlayPass.PATCH, video = false)
        check(132, car, OverlayPass.PATCH) // warning blinked off
        assertTrue(cached.priority.count in 1 until both)
        check(165, car.copy(activeLamps = emptyList()), OverlayPass.PATCH, video = false)
        assertNull(cached.priority.mask)
        check(198, car.copy(activeLamps = emptyList()), OverlayPass.REUSE)
        check(300, car, OverlayPass.PATCH)
        assertEquals(both, cached.priority.count)
        check(333, car.copy(curPage = 1, gear = "R"), OverlayPass.REBUILD)
        assertTrue(cached.priority.count > both)
        check(360, car.copy(themeDark = !car.themeDark), OverlayPass.REBUILD)
        cached.renderer.trimMemory()
        check(375, car.copy(themeDark = !car.themeDark), OverlayPass.REBUILD)
    }

    @Test fun directCompositionAndTransparentHudAgreeWithinBlendingRounding() {
        val car = StandardVehicleState(speedKmh = 123, activeLamps = listOf("turn_left", "seat_belt"))
        val source = bitmap().apply { eraseColor(Color.rgb(38, 98, 222)) }
        val cached = Output(theme)
        val direct = Output(theme)
        assertEquals(OverlayPass.REBUILD, cached.step(car, 0, source, true, cache = true))
        assertEquals(OverlayPass.OFF, direct.step(car, 0, source, true, cache = false))
        assertArrayEquals(direct.priority.mask, cached.priority.mask)
        RgbComparison().check("rounded card", direct.pixels, cached.pixels)
    }

    @Test fun externalLayersAndPosterTransitionsRestoreOrdinaryComposition() {
        val out = Output(theme)
        val car = StandardVehicleState(activeLamps = listOf("turn_left"))
        val source = bitmap().apply { eraseColor(Color.GREEN) }
        assertEquals(OverlayPass.REBUILD, out.step(car, 0, source, true, cache = true))
        assertEquals(OverlayPass.OFF, out.step(car, 30, source, false, cache = false, external = true))
        assertEquals(Color.BLUE, out.pixels.getPixel(1270, 450))
        assertTrue("signal remains above external layer", out.protectedAt(195, 82))
        assertTrue(out.damage.full)
        assertEquals(OverlayPass.REBUILD, out.step(car, 60, source, false, cache = true))
        assertEquals(Color.GREEN, out.pixels.getPixel(1270, 450))
        assertEquals(OverlayPass.OFF, out.step(car, 90, null, true, cache = true))
        assertNotEquals(Color.GREEN, out.pixels.getPixel(1270, 450))
        assertEquals(OverlayPass.REBUILD, out.step(car, 120, source, true, cache = true))
        source.setHasAlpha(true)
        assertEquals(OverlayPass.OFF, out.step(car, 150, source, true, cache = true))
        val half = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(false)
            eraseColor(Color.RED)
        }
        assertEquals(OverlayPass.OFF, out.step(car, 180, half, true, cache = true))
        assertEquals(Color.RED, out.pixels.getPixel(1270, 450))
        source.setHasAlpha(false)
        assertEquals(OverlayPass.REBUILD, out.step(car, 210, source, true, cache = true))
        assertEquals(Color.GREEN, out.pixels.getPixel(1270, 450))
    }
}
