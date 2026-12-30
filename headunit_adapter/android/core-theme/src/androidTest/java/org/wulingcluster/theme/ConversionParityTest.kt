package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*
import java.io.File
import java.io.Writer
import java.util.Locale
import kotlin.math.abs

/**
 * Require identical pixels for the ordinary component and its exported children.
 * Also support -e conversionReference legacy to measure migration from the original
 * Canvas implementations independently, including their old stale-data behaviour.
 */
class ConversionParityTest {
    private val now = 60_000L
    private val date = instrumentDate()
    private val navigation = ClusterNavSnapshot(
        mode = NavMode.NAVIGATING,
        guide = NavGuideData(
            curRoadName = "环湖东路", nextRoadName = "滨河路", turnIcon = 2, newTurnIcon = 2,
            segRemainDis = 320, routeRemainDis = 12600, routeRemainTime = 1080,
            etaText = "09:39", limitedSpeed = 80, sapaName = "绿洲服务区", sapaDist = 3200,
            updatedAtElapsedMs = now, expiresAtElapsedMs = now + 30_000,
        ),
        lanes = NavLaneData(enabled = true, items = List(3) { NavLaneItem(advised = it == 1) },
            updatedAtElapsedMs = now, expiresAtElapsedMs = now + 30_000),
        trafficLight = NavTrafficLightData(
            dir = 3, status = 2, greenLastSec = 28,
            items = listOf(NavTrafficLightItem(dir = 3, status = 2, greenLastSec = 28)),
            anchorElapsedMs = now, expiresAtElapsedMs = now + 30_000,
        ),
        camera = NavCameraAlertData(active = true, cameraType = 0, limitSpeed = 80, distanceMeters = 160,
            updatedAtElapsedMs = now, expiresAtElapsedMs = now + 30_000),
    )

    private val cover = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888).apply {
        eraseColor(0xff1b5674.toInt())
        Canvas(this).drawCircle(30f, 34f, 24f, android.graphics.Paint().apply { color = 0xff79efd8.toInt() })
    }
    private val music = object : L31MusicDataSource {
        private val track = L31MusicRenderState(
            snapshot = L31MusicSnapshot(
                title = "模拟曲目", artist = "测试歌手", hasTrack = true, bridgeAvailable = true,
                playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
                durationMs = 90_000, positionCapturedElapsedMs = now, positionMs = 8_000,
            ),
            lyrics = listOf(L31LyricLine(0, "上一句"), L31LyricLine(6000, "当前句"), L31LyricLine(9000, "下一句")),
            stateVersion = 1, coverBitmap = cover, coverRevision = 1,
        )
        override fun snapshotMusic() = track
        override fun musicStateVersion() = track.stateVersion
    }

    private fun vehicle(model: String, dark: Boolean): StandardVehicleState {
        val ev = model == "F410S"
        return StandardVehicleState(
            modelId = model, themeDark = dark, vehicleFresh = true,
            speedKmh = 128, powertrain = if (ev) "EV" else "PHEV", powertrainCode = if (ev) 0 else 1,
            gear = "D", clockText = "09:21", tripKm = 38.6, odoKm = 13575, hevOdoKm = 9200,
            soc = 73, evRangeKm = 105, fuelBars = 68, fuelRangeKm = if (ev) 0 else 458,
            powerPct = 24, powerKw = 32, carBodyWord = NavCarSignals.LOW_BEAM,
            driverAssist = DriverAssistState(
                word60 = (2L shl 19) or (2L shl 16) or (108L shl 8) or (1L shl 5),
                word64 = (1L shl 20) or (1L shl 16) or (2L shl 8) or (1L shl 2),
            ),
        )
    }

    private fun warning(car: StandardVehicleState): StandardVehicleState {
        val assist = requireNotNull(car.driverAssist)
        return car.copy(
            activeLamps = listOf("vehicle_fault", "turn_right", "tire_pressure", "door_open"),
            tireAlert = intArrayOf(4, 0, 0, 0), tireKpa = intArrayOf(182, 238, 241, 242),
            faultPopupId = 12, adasPopupId = 2, soc = 9, powerPct = -36, powerKw = -23,
            driverAssist = assist.copy(word60 = assist.word60 or (2L shl 22) or (1L shl 3),
                word64 = assist.word64 or (1L shl 28)),
            carBodyWord = NavCarSignals.BRAKE or NavCarSignals.TAIL or NavCarSignals.LEFT_FRONT,
        )
    }

    private fun disconnected(car: StandardVehicleState) = car.copy(
        vehicleFresh = false, gearValid = false, gear = "?", speedKmh = -1, soc = -1, fuelBars = -1,
        evRangeKm = -1, fuelRangeKm = -1, powerPct = 0, powerKw = 0, powertrainCode = null,
        driverAssist = null, tirePageUnavailable = true, carBodyWord = 0, clockText = "",
    )

    // Render at 1:1 in the V2 canvas. Crop only the format's minimum 32px padding (e.g. SEGMENTS).
    private inner class Surface(val theme: ThemePackage, val kind: ClusterComponent) {
        val bitmap = Bitmap.createBitmap(theme.manifest.width, theme.manifest.height, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val renderer = ThemeCanvasRenderer().apply {
            setL31VisualPrefs(L31VisualPrefs(colorTone = L31ColorTone.BLUE, subPanelMode = L31SubPanelMode.MUSIC))
        }
        val pixels = IntArray(kind.width * kind.height)

        fun draw(state: StandardVehicleState) {
            bitmap.eraseColor(Color.TRANSPARENT)
            val fresh = state.vehicleFresh != false
            renderer.setL31MusicDataSource(if (fresh) music else null)
            renderer.preview(canvas, theme, state, elapsedMs = now, fixedDateText = date,
                navSnapshot = if (fresh) navigation else ClusterNavSnapshot.EMPTY)
            bitmap.getPixels(pixels, 0, kind.width, 0, 0, kind.width, kind.height)
        }

        fun close() {
            renderer.clearCache()
            bitmap.recycle()
        }
    }

    // An almost transparent glow can have radically different unpremultiplied RGB values
    // at adjacent pixels. Weight colour by alpha for the visual magnitude, but count every
    // ARGB mismatch for exactness. Alpha itself remains a full independent channel.
    private fun distance(a: Int, b: Int): Int {
        if (a == b) return 0
        val aa = Color.alpha(a)
        val ab = Color.alpha(b)
        val rg = maxOf(abs(Color.red(a) * aa - Color.red(b) * ab), abs(Color.green(a) * aa - Color.green(b) * ab))
        return maxOf(abs(aa - ab), (maxOf(rg, abs(Color.blue(a) * aa - Color.blue(b) * ab)) + 127) / 255)
    }

    /** Exact counts include alpha. Separate edge counts catch lost strokes on opaque panels. */
    private fun compare(
        left: Surface, right: Surface, file: File, dark: Boolean, key: String, report: Writer,
    ): String {
        val w = left.kind.width
        val h = left.kind.height
        val a = left.pixels
        val b = right.pixels
        val heat = IntArray(a.size)
        var changed = 0
        var strong = 0
        var peak = 0
        var total = 0L
        var originalInk = 0
        var convertedInk = 0
        var lost = 0
        var added = 0
        var originalEdges = 0
        var convertedEdges = 0
        fun edge(pixels: IntArray, i: Int): Boolean =
            i >= w && distance(pixels[i], pixels[i - w]) >= 48 ||
                i % w != 0 && distance(pixels[i], pixels[i - 1]) >= 48
        for (i in a.indices) {
            val before = Color.alpha(a[i]) >= 16
            val after = Color.alpha(b[i]) >= 16
            if (before) originalInk++
            if (after) convertedInk++
            if (edge(a, i)) originalEdges++
            if (edge(b, i)) convertedEdges++
            val delta = distance(a[i], b[i])
            if (a[i] != b[i]) changed++
            if (delta >= 16) strong++
            total += delta
            peak = maxOf(peak, delta)
            heat[i] = when {
                a[i] == b[i] -> Color.BLACK
                before && !after -> { lost++; Color.RED }
                !before && after -> { added++; Color.CYAN }
                else -> Color.rgb(maxOf(48, delta), maxOf(32, delta * 2 / 3), 0)
            }
        }
        val status = when {
            changed == 0 && originalInk == 0 -> "BOTH_EMPTY"
            changed == 0 -> "EXACT"
            originalInk > 0 && convertedInk == 0 -> "NATIVE_ONLY"
            originalInk == 0 && convertedInk > 0 -> "CONVERTED_ONLY"
            convertedInk * 2 < originalInk || convertedEdges * 2 < originalEdges -> "LOSS_RISK"
            else -> "REVIEW"
        }
        val sheet = Bitmap.createBitmap(w * 3, h, Bitmap.Config.ARGB_8888)
        try {
            sheet.eraseColor(if (dark) 0xff101820.toInt() else 0xffedf3f7.toInt())
            val canvas = Canvas(sheet)
            val box = Rect(0, 0, w, h)
            canvas.drawBitmap(left.bitmap, box, box, null)
            canvas.drawBitmap(right.bitmap, box, Rect(w, 0, 2 * w, h), null)
            sheet.setPixels(heat, 0, w, 2 * w, 0, w, h)
            file.outputStream().buffered().use { check(sheet.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            sheet.recycle()
        }
        fun average(n: Long) = String.format(Locale.ROOT, "%.5f", n.toDouble() / a.size)
        report.appendLine(listOf(key, w, h, right.theme.widgets.size, originalInk, convertedInk,
            changed, average(100L * changed), average(100L * strong), average(total), peak, lost, added, originalEdges,
            convertedEdges, status, "frames/" + file.name).joinToString("\t"))
        return status
    }

    /**
     * Hold all unrelated inputs still. Compare on/off responses inside the same safety region
     * so a changed background, moving hand or another lamp cannot hide a missing signal.
     */
    private fun probes(
        left: Surface, right: Surface, car: StandardVehicleState, key: String, report: Writer, failures: MutableList<String>,
    ) {
        val kind = left.kind
        val w = kind.width
        val full = Rect(0, 0, w, kind.height)
        fun measure(surface: Surface, from: StandardVehicleState, to: StandardVehicleState, area: Rect): Int {
            surface.draw(from)
            val old = surface.pixels.copyOf()
            surface.draw(to)
            var result = 0
            for (y in area.top until area.bottom) for (x in area.left until area.right) {
                val i = y * w + x
                if (old[i] != surface.pixels[i]) result++
            }
            return result
        }
        fun probe(name: String, state: StandardVehicleState, area: Rect = full, base: StandardVehicleState = car) {
            val a = measure(left, base, state, area)
            val b = measure(right, base, state, area)
            val verdict = when {
                a == 0 -> "REFERENCE_UNRESPONSIVE"
                b == 0 -> "LOST"
                b * 2 < a -> "LOSS_RISK"
                else -> "RESPONDS"
            }
            report.appendLine("$key\t$name\t${area.flattenToString()}\t$a\t$b\t$verdict")
            if (a == 0 || b == 0) failures += "$key/$name $verdict"
        }
        val assist = requireNotNull(car.driverAssist)
        val takeover = car.copy(driverAssist = assist.copy(word60 = assist.word60 or (2L shl 22)))
        val cruise = car.copy(driverAssist = assist.copy(word60 = assist.word60 xor (32L shl 8)))
        when (kind) {
            SAFETY_BAR, NAV_TOP_BAR -> {
                val expanded = car.copy(activeLamps = listOf("door_open"))
                for (name in listOf("turn_left", "turn_right", "tire_pressure", "abs_fault")) {
                    val slot = F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS.single { it.key == name }
                    probe(name, expanded.copy(activeLamps = expanded.activeLamps + name),
                        Rect(slot.x, slot.y, slot.x + slot.width, slot.y + slot.height), expanded)
                }
            }
            NAV_LEFT_WING -> {
                probe("speed", car.copy(speedKmh = 88), Rect(90, 80, 300, 200))
                // The old generic rail starts at y=304 and reacts to power even without a label.
                // Only count pixels above that rail, with kW unchanged.
                probe("power_pct", car.copy(powerPct = 51), Rect(110, 288, 274, 304))
                probe("takeover", takeover, Rect(306, 16, 378, 77))
                probe("cruise_speed", cruise, Rect(311, 145, 373, 207))
            }
            CRUISE -> probe("cruise_speed", cruise)
            DRIVER_ASSIST -> probe("takeover", takeover)
            ALERTS -> {
                probe("vehicle", car.copy(faultPopupId = 12))
                probe("assist", car.copy(adasPopupId = 2))
            }
            NAV_BAY -> probe("tire_pressure", car.copy(activeLamps = listOf("tire_pressure")))
            TIRE_STATUS -> probe("left_front_alert", car.copy(tireAlert = intArrayOf(4, 0, 0, 0)))
            ASSIST_ROAD, NAV_LANES, NAVIGATION ->
                probe("rear_collision", car.copy(driverAssist = assist.copy(word60 = assist.word60 or 8L)))
            else -> Unit
        }
    }

    @Test fun compareNativeAndConverted() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val legacy = args.getString("conversionReference") == "legacy"
        val dir = File(requireNotNull(context.getExternalFilesDir(null)), if (legacy) "legacy" else "conversion")
        val frames = File(dir, "frames").apply { mkdirs() }
        val strict = !legacy || args.getString("conversionStrict") == "true"
        val previous = BindingFrame.current
        val priorMusic = ThemeMediaState.current
        val failures = mutableListOf<String>()
        val counts = linkedMapOf<String, Int>()
        val models = listOf("F510S", "F510C", "F410S")
        val modes = listOf("day", "night")
        val scenarios = listOf("normal", "warning", "absent")
        val cases = OfficialTemplates.kinds
        try {
            File(dir, "index.tsv").bufferedWriter().use { report ->
                File(dir, "signals.tsv").bufferedWriter().use { signals ->
                    report.appendLine("kind\tmodel\tmode\tscenario\tw\th\tnodes\tnativeInk\tconvertedInk\tchangedPixels\tchangedPct\tstrongPct\tmeanMaxDelta\tmaxDelta\tlostInk\taddedInk\tnativeEdges\tconvertedEdges\tstatus\tfile")
                    signals.appendLine("kind\tmodel\tmode\tsignal\tregion\tnativeChanged\tconvertedChanged\tstatus")
                    for (kind in cases) {
                        val item = kind.create("item", kind.width, kind.height)
                        val source = ThemePackage(ThemeManifest("parity", kind.label,
                            width = maxOf(kind.width, 32), height = maxOf(kind.height, 32)), listOf(item))
                        val left = Surface(if (legacy) source.originalInstrument() else source, kind)
                        try {
                            for (model in models) {
                                val converted = OfficialTemplates.convert(source, item.id, model)
                                val portable = ThemePackage(converted.portableManifest(),
                                    ThemePackage.parseWidgets(converted.toLayoutJson(), 2), converted.rootDirPath)
                                val right = Surface(portable, kind)
                                try {
                                    for (mode in modes) {
                                        val driving = vehicle(model, mode == "night")
                                        val car = if (kind == CHARGING) driving.copy(
                                            gear = "P", speedKmh = 0, powerKw = 0, powerPct = 0,
                                            driverAssist = DriverAssistState(0, 0, 3),
                                            activeLamps = listOf("charging_line", "charging_status"),
                                        ) else driving
                                        val key = "${kind.name}\t$model\t$mode"
                                        val samples = listOf(car, warning(driving), disconnected(car))
                                        for ((scene, sample) in scenarios.zip(samples)) {
                                            left.draw(sample)
                                            right.draw(sample)
                                            val id = "$key\t$scene"
                                            val file = File(frames, id.replace('\t', '_') + ".png")
                                            val status = compare(left, right, file, car.themeDark, id, report)
                                            counts[status] = (counts[status] ?: 0) + 1
                                            // Missing inputs may intentionally suppress an obsolete gauge reading.
                                            // Such differences remain explicit in the report and in strict mode.
                                            val required = scene == "warning" || scene == "normal" && kind != ALERTS
                                            val missing = required && status in listOf("NATIVE_ONLY", "BOTH_EMPTY", "CONVERTED_ONLY")
                                            val falseAlarm = kind == ALERTS && scene != "warning" && status != "BOTH_EMPTY"
                                            val mismatch = strict && status !in listOf("EXACT", "BOTH_EMPTY")
                                            if (missing || falseAlarm || mismatch) failures += "$id $status"
                                        }
                                        probes(left, right, car, key, signals, failures)
                                    }
                                } finally {
                                    right.close()
                                }
                            }
                        } finally {
                            left.close()
                        }
                        report.flush()
                        signals.flush()
                    }
                }
            }
        } finally {
            BindingFrame.current = previous
            ThemeMediaState.current = priorMusic
            cover.recycle()
        }
        val expected = cases.size * models.size * modes.size * scenarios.size
        check(cases.size >= 32 && counts.values.sum() == expected)
        File(dir, "summary.txt").writeText("""
            Frames = $expected. $counts
            PNG columns: ${if (legacy) "legacy Canvas" else "component"} | converted | absolute delta.
            changedPixels = exact ARGB mismatches. Ink = alpha >= 16. Edge = delta >= 48 to left or above.
            Delta = max absolute difference of alpha and premultiplied RGB. strongPct = percentage with delta >= 16.
            Red = removed ink, cyan = added ink, amber = other changes.
            LOSS_RISK = less than half as much ink, edge coverage or signal response. Review all non-exact cases.
            Absent = stale vehicle snapshot without ADAS, navigation or music. A gauge may hide a stale reading.
            Strict pixel gate = $strict. Mandatory failures = ${failures.size}.
        """.trimIndent() + "\n")
        assertTrue(failures.take(24).joinToString("\n"), failures.isEmpty())
    }
}
