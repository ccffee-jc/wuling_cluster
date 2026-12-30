package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

/** Render the same layouts users receive, with no authoring session or template library. */
class TemplateMatrixDeviceTest {
    private val route = ClusterNavSnapshot(
        mode = NavMode.NAVIGATING,
        guide = NavGuideData(
            curRoadName = "测试路", nextRoadName = "滨河路", turnIcon = 2, segRemainDis = 530,
            routeRemainDis = 6200, routeRemainTime = 730, etaText = "10:02", limitedSpeed = 80,
            sapaName = "测试服务区", sapaDist = 1500, expiresAtElapsedMs = 10_000,
        ),
        lanes = NavLaneData(enabled = true, items = List(3) { NavLaneItem(advised = it == 1) }),
    )

    private val media = object : L31MusicDataSource {
        private val track = L31MusicRenderState(
            snapshot = L31MusicSnapshot(
                title = "模拟曲目", artist = "测试歌手", hasTrack = true,
                playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
                durationMs = 90_000, positionCapturedElapsedMs = 1_200, positionMs = 8_000,
            ),
            lyrics = listOf(L31LyricLine(0, "上一句"), L31LyricLine(6000, "当前句"), L31LyricLine(9000, "下一句")),
            stateVersion = 1,
        )
        override fun snapshotMusic() = track
        override fun musicStateVersion() = track.stateVersion
    }

    private fun forEveryDisplay(run: (StandardVehicleState) -> Unit) {
        for (model in listOf("F510S", "F510C", "F410S")) for (dark in listOf(true, false)) {
            run(StandardVehicleState(
                modelId = model, themeDark = dark, vehicleFresh = true, speedKmh = 188,
                powertrain = "PHEV", powertrainCode = 1, gear = "D", clockText = "09:50",
                tripKm = 123.5, odoKm = 13575, hevOdoKm = 9200, powerPct = 42, powerKw = 34,
                driverAssist = DriverAssistState(
                    word60 = (2L shl 19) or (2L shl 16) or (108L shl 8) or (1L shl 5),
                    word64 = (1L shl 20) or (1L shl 16) or (2L shl 8) or (1L shl 2),
                ),
            ))
        }
    }

    private class Surface(val theme: ThemePackage) {
        val pixels = Bitmap.createBitmap(theme.manifest.width, theme.manifest.height, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(pixels)
        private val renderer = ThemeCanvasRenderer()

        fun draw(
            car: StandardVehicleState,
            layout: ThemePackage = theme,
            nav: ClusterNavSnapshot = ClusterNavSnapshot.EMPTY,
            music: L31MusicDataSource? = null,
        ) {
            pixels.eraseColor(Color.TRANSPARENT)
            renderer.setL31MusicDataSource(music)
            renderer.preview(canvas, layout, car, elapsedMs = 1200L, navSnapshot = nav, fixedDateText = "08/24")
        }

        fun region(x: Int, y: Int, w: Int, h: Int) =
            IntArray(w * h).also { pixels.getPixels(it, 0, w, x, y, w, h) }

        fun release() {
            renderer.clearCache()
            pixels.recycle()
        }
    }

    private fun render(kind: ClusterComponent, block: Surface.() -> Unit) {
        val template = OfficialTemplates.create(kind)
        val flat = ThemePackage(template.portableManifest(), ThemePackage.parseWidgets(template.toLayoutJson(), 2))
        val prior = BindingFrame.current
        val priorMedia = ThemeMediaState.current
        val surface = Surface(flat)
        try {
            surface.block()
        } finally {
            surface.release()
            BindingFrame.current = prior
            ThemeMediaState.current = priorMedia
        }
    }

    @Test fun allOfficialLayoutsPaintActiveDataAndHandleAbsentInputs() {
        val parkedHidden = setOf(ALERTS, CRUISE, DRIVER_ASSIST, LYRICS, MUSIC_PROGRESS, NAV_ROAD,
            NAV_TRIP, NAV_LIMIT, NAV_SERVICE, NAV_LANES)
        for (kind in OfficialTemplates.kinds) render(kind) {
            val buffer = IntArray(pixels.width * pixels.height)
            fun painted(): Boolean {
                pixels.getPixels(buffer, 0, pixels.width, 0, 0, pixels.width, pixels.height)
                var ink = 0
                for (color in buffer) if (Color.alpha(color) > 80 && ++ink >= 16) return true
                return false
            }

            forEveryDisplay { state ->
                val label = "$kind ${state.modelId} dark=${state.themeDark}"
                draw(state.copy(activeLamps = listOf("hv_ready", "turn_left")), nav = route, music = media)
                assertEquals("$label driving", kind != ALERTS, painted())

                draw(state.copy(
                    activeLamps = listOf("vehicle_fault", "tire_pressure", "turn_right"),
                    tireAlert = intArrayOf(4, 0, 0, 0), faultPopupId = 12, adasPopupId = 30, soc = 9,
                    carBodyWord = NavCarSignals.TAIL or NavCarSignals.BRAKE,
                ), nav = route, music = media)
                assertTrue("$label warning", painted())

                // No route, music or assist word. Conditional nodes must disappear with their inputs.
                draw(state.copy(
                    powertrain = "EV", powertrainCode = 0, gear = "P", speedKmh = 0, powerKw = 0,
                    powerPct = 0, driverAssist = null, activeLamps = listOf("charging_line", "charging_status"),
                ))
                assertEquals("$label parked", kind !in parkedHidden, painted())
            }
        }
    }

    @Test fun threeDigitSpeedPaintsAllThreeColumnsInBothModes() = render(NAV_LEFT_WING) {
        val speed = theme.scene.ordered.single { it.type == WidgetType.TEXT && it.binding == "speed_kmh" }
        val noNumber = theme.copy(widgets = theme.widgets.filterNot { it.id == speed.id })
        forEveryDisplay { state ->
            assertTrue(speed.topSafety && theme.scene.shown(speed, state))
            assertEquals("188", resolveBindingText(speed, state))
            draw(state, noNumber)
            val baseline = region(speed.x, speed.y, speed.width, speed.height)
            draw(state)
            val actual = region(speed.x, speed.y, speed.width, speed.height)
            // Subtract the arc and ticks, then require actual rendered ink in each digit region.
            val columns = IntArray(3)
            for (i in actual.indices) if (actual[i] != baseline[i] && Color.alpha(actual[i]) > 128) {
                columns[(i % speed.width) * 3 / speed.width]++
            }
            assertTrue("${state.modelId} dark=${state.themeDark} speed=${columns.toList()}", columns.all { it > 100 })
        }
    }

    @Test fun turnSignalsAndSecondRowWarningFollowTheirOwnBits() {
        val keys = listOf("turn_left", "turn_right", "tire_pressure")
        val positions = F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS.associateBy { it.key }
        for (kind in listOf(SAFETY_BAR, NAV_TOP_BAR)) render(kind) {
            fun read(key: String) = positions.getValue(key).let { region(it.x, it.y, it.width, it.height) }
            forEveryDisplay { state ->
                // Keep row two expanded, so its background never counts as tire icon pixels.
                val expanded = state.copy(activeLamps = listOf("door_open"))
                draw(expanded)
                val off = keys.associateWith(::read)
                for (active in keys) {
                    draw(expanded.copy(activeLamps = expanded.activeLamps + active))
                    for (check in keys) {
                        val changed = !read(check).contentEquals(off.getValue(check))
                        assertEquals("$kind ${state.modelId} dark=${state.themeDark} $active / $check", active == check, changed)
                    }
                }
                draw(expanded)
                keys.forEach { assertTrue("$kind $it remained visible", read(it).contentEquals(off.getValue(it))) }
            }
        }
    }
}
