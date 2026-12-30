package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterLampLabels
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

class BasicTemplatesTest {
    private val vehicle = StandardVehicleState(modelId = "F510S", powertrain = "PHEV", vehicleFresh = true)

    private fun layout(kind: ClusterComponent) = ThemePackage(
        ThemeManifest("example", kind.label), BasicTemplates.children(kind),
    )

    /** Same inherited visibility and state priority used by the renderer. */
    private fun shown(kind: ClusterComponent, state: StandardVehicleState = vehicle): Map<String, ThemeWidget> {
        val scene = layout(kind).scene
        return scene.ordered.filter { it.type != WidgetType.GROUP && scene.shown(it, state) }
            .mapNotNull { w -> if (w.effects == null) w else EffectPlayer().resolve(w, state, 1_000L)?.widget }
            .associateBy { it.id }
    }

    @Test fun templatesContainEditableChildrenAndValidPortableBindings() {
        val target = TargetProfile("F510S", 1280, 480, listOf(0, 1, 2, 4, 5), ClusterLampLabels.names)
        for (kind in BasicTemplates.kinds) {
            val doc = layout(kind)
            assertTrue(kind.name, doc.widgets.isNotEmpty())
            assertTrue(kind.name, doc.assets().isEmpty())
            assertTrue(kind.name, doc.scene.ordered.all {
                it.x >= 0 && it.y >= 0 && it.x + it.width <= kind.width && it.y + it.height <= kind.height &&
                    !it.locked && it.zIndex == 0 && (it.component == null || SafetyPart.of(it) != null)
            })
            assertEquals(kind.name, doc.widgets, ThemePackage.parseWidgets(doc.toLayoutJson(), 2))
            val speed = ThemeWidget("speed", "速度", WidgetType.TEXT, 730, 120, 300, 150,
                binding = "speed_kmh", topSafety = true)
            val withSpeed = doc.copy(widgets = doc.widgets + speed)
            assertEquals(kind.name, emptyList<String>(), withSpeed.scene.problems(target))
        }
    }

    @Test fun energyUsesMappedGaugeReadingAndTreatsUnavailabilitySeparatelyFromZero() {
        for (fuel in listOf(0, 7, 8, 14, 15, 50, 51, 90, 91, 100, 255)) {
            val state = vehicle.copy(fuelBars = fuel)
            val nodes = shown(ENERGY, state)
            assertEquals(FuelGauge.reading(fuel), resolveBindingText(nodes.getValue("fuel_level"), state))
            assertEquals(FuelGauge.valid(fuel), "fuel_bar" in nodes)
            if (FuelGauge.valid(fuel)) {
                assertEquals(FuelGauge.fraction(fuel), nodes.getValue("fuel_bar").fraction(fuel.toFloat()), .001f)
            }
        }
        val ev = vehicle.copy(powertrain = "EV", soc = 8)
        val electric = shown(ENERGY, ev)
        assertFalse(electric.keys.any { it.startsWith("fuel_") })
        assertEquals(33, electric.getValue("soc").y - shown(ENERGY).getValue("soc").y)
        assertEquals("8%", resolveBindingText(electric.getValue("soc"), ev))
        val missing = vehicle.copy(vehicleFresh = false)
        val offline = shown(ENERGY, missing)
        assertFalse("soc_bar" in offline || "fuel_bar" in offline)
        assertEquals("—", resolveBindingText(offline.getValue("soc"), missing))
    }

    @Test fun driveChargeAndTripRowsKeepTheirSeparateSources() {
        val active = vehicle.copy(powertrainCode = 1, lampWord2 = 2L shl 17, activeLamps = listOf("hv_ready"))
        val power = shown(POWER_STATE, active)
        assertTrue("hev" in power && "ev" !in power)
        assertEquals("READY 可行驶", resolveBindingText(power.getValue("status"), active))
        val charged = active.copy(driverAssist = DriverAssistState(0, 0, chargingPage = 4))
        val unplugged = shown(CHARGING, charged)
        assertEquals("已充满", resolveBindingText(unplugged.getValue("status"), charged))
        val plugged = shown(CHARGING, charged.copy(activeLamps = listOf("charging_line")))
        assertTrue(unplugged["charging_line"] != plugged["charging_line"])
        assertEquals(unplugged["charging_status"], plugged["charging_status"])
        val ev = vehicle.copy(powertrain = "EV", evRangeKm = 278)
        assertTrue("hev_odo_km" in shown(TRIP))
        assertFalse("hev_odo_km" in shown(TRIP, ev))
        assertEquals("278", resolveBindingText(shown(RANGE, ev).getValue("distance"), ev))
    }

    @Test fun musicExposesTrackTimeAndThreeIndependentLyricRows() {
        val previousFrame = BindingFrame.current
        val previousMedia = ThemeMediaState.current
        try {
            val doc = layout(MUSIC)
            BindingFrame.preview(doc, null, 1000, null)
            val idle = shown(MUSIC)
            assertTrue("song_idle" in idle && "album_note" in idle)
            assertFalse("time_progress" in idle || "song_title" in idle)
            val music = L31MusicRenderState(
                snapshot = L31MusicSnapshot(hasTrack = true, title = "演示", artist = "甲",
                    playbackState = L31MusicSnapshot.PLAYBACK_PLAYING, positionMs = 12_000,
                    positionCapturedElapsedMs = 1_000, durationMs = 60_000),
                lyrics = listOf(L31LyricLine(0, "一"), L31LyricLine(10000, "二"), L31LyricLine(20000, "三")),
                stateVersion = 1,
            )
            BindingFrame.preview(doc, null, 1000, music)
            val active = shown(MUSIC)
            assertFalse("song_idle" in active)
            assertEquals("演示", resolveBindingText(active.getValue("song_title"), vehicle))
            assertEquals("0:12", resolveBindingText(active.getValue("time_position"), vehicle))
            assertEquals(20f, Signals.number(active.getValue("time_progress").binding, vehicle)!!, .001f)
            assertEquals(listOf("一", "二", "三"), listOf("previous", "current", "next").map {
                resolveBindingText(active.getValue("lyrics_$it"), vehicle)
            })
            assertEquals(EffectKind.SCROLL, active.getValue("lyrics_current").effects?.motions?.single()?.kind)
        } finally {
            BindingFrame.current = previousFrame
            ThemeMediaState.current = previousMedia
        }
    }

    @Test fun expiredGuideDropsLimitBadgeAndTripDetailsTogether() {
        val original = BindingFrame.current
        try {
            val nav = ClusterNavSnapshot(mode = NavMode.NAVIGATING, guide = NavGuideData(
                curRoadName = "测试道路", routeRemainDis = 8400, routeRemainTime = 900,
                sapaName = "测试服务区", sapaDist = 1000, limitedSpeed = 80, expiresAtElapsedMs = 5000,
            ))
            val kinds = listOf(NAV_ROAD, NAV_LIMIT, NAV_SERVICE, NAV_TRIP)
            BindingFrame.current = BindingFrame(nav, 1000)
            kinds.forEach { assertTrue(it.name, shown(it).isNotEmpty()) }
            BindingFrame.current = BindingFrame(nav, 5000)
            kinds.forEach { assertTrue(it.name, shown(it).isEmpty()) }
        } finally {
            BindingFrame.current = original
        }
    }
}
