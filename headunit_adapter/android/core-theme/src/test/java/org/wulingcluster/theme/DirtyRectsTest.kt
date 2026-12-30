package org.wulingcluster.theme

import java.util.BitSet
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

class DirtyRectsTest {
    @Test
    fun boundsAlignMergeAndClip() {
        val rects = DirtyRects(1280, 480)
        rects.reset(false)
        rects.add(35, 15, 65, 41)
        rects.add(0, -5, 10, 18)
        assertEquals(2, rects.count)
        rects.add(12, 15, 34, 23)
        assertEquals(1, rects.count)
        assertArrayEquals(intArrayOf(0, 0, 80, 42), rects.coordinates.copyOf(4))
        rects.add(1279, 479, 1500, 500)
        assertArrayEquals(intArrayOf(1264, 478, 1280, 480), rects.coordinates.copyOfRange(4, 8))
        rects.add(0, 0, 1200, 400)
        assertTrue(rects.full)
        assertEquals(0, rects.count)
        rects.reset(false)
        repeat(9) { rects.add(it * 40, 0, it * 40 + 10, 8) }
        assertTrue(rects.full)
    }

    private fun node(id: String, binding: String) =
        ThemeWidget(id, id, WidgetType.TEXT, 0, 0, 160, 42, binding = binding)

    private fun changed(view: LiveScene) = buildList { view.dirtyWidgets { w, _, _ -> add(w.id) } }

    @Test
    fun signalIndexTracksNestedThresholdsAndCompositeValues() {
        val parent =
            node("group", "").copy(type = WidgetType.GROUP, condition = "gt:vehicle.speed:10")
        val scene =
            LiveScene(
                BuiltInPresets.f510sOemClean()
                    .copy(
                        widgets =
                            listOf(
                                parent,
                                node("child", "gear").copy(parentId = "group"),
                                node("soc", "soc_range"),
                                node("odo", "odo_trip"),
                                node("kw", "power_kw"),
                            )
                    )
            )
        var s = StandardVehicleState()
        assertTrue(scene.update(s, 0))
        assertFalse(scene.normal.any { it.id == "child" })
        s = s.copy(speedKmh = 11)
        assertTrue(scene.update(s, 100))
        assertFalse(scene.repaintAll)
        assertEquals(listOf("child"), changed(scene))
        scene.dirtyWidgets { _, visible, toggled -> assertTrue(visible && toggled) }
        assertTrue(scene.normal.any { it.id == "child" })
        s = s.copy(powerKw = 12, evRangeKm = 50, tripKm = 20.5)
        assertTrue(scene.update(s, 200))
        assertFalse(scene.repaintAll)
        assertEquals(setOf("kw", "soc", "odo"), changed(scene).toSet())
        assertFalse(scene.update(s.copy(uptimeMs = 400), 400))
        assertTrue(changed(scene).isEmpty())
        s = s.copy(speedKmh = 5)
        assertTrue(scene.update(s, 500))
        assertFalse(scene.repaintAll)
        assertEquals(listOf("child"), changed(scene))
        scene.dirtyWidgets { _, visible, toggled -> assertTrue(!visible && toggled) }
        assertFalse(scene.normal.any { it.id == "child" })
    }

    @Test
    fun everySupportedBindingIsIndexed() {
        val s = StandardVehicleState()
        val t =
            s.copy(
                gear = "D",
                speedKmh = 40,
                powerKw = 20,
                powerPct = 30,
                soc = 4,
                evRangeKm = 14,
                fuelRangeKm = 25,
                fuelBars = 1,
                odoKm = 900,
                tripKm = 20.5,
                driveMode = "S",
                powertrain = "EV",
                hevOdoKm = 1234,
                modelId = "F510C",
                swVersion = "1.0.0",
                driverAssist = DriverAssistState(
                    word60 = (1L shl 5) or (80L shl 8) or (2L shl 16) or (8L shl 24),
                    word64 = 0L,
                    chargingPage = 1,
                ),
                carBodyWord = 0x1001,
                powertrainCode = 1,
                activeLamps = listOf("hv_ready", "hv", "high_beam"),
                brakeRedActive = true,
                autoHighBeamMode = 2,
                lampWord2 = 0x120000,
                adasPopupId = 30,
                faultPopupId = 1,
                soundWord = 1L,
                clockText = "11:12",
                lampWord1 = 0x4001, // 0x4000 is a diagnosed warning. READY alone is not a fault.
                uptimeMs = 900,
                tireKpa = IntArray(4) { 180 },
                tireTempC = IntArray(4) { 15 },
            )
        // Exercise the complete dictionary, including sources that update independently
        // from a vehicle frame. A parked-to-driving sample cannot change every sensor.
        fun checkIndex(keys: Collection<String>, make: (String) -> ThemeWidget): LiveScene {
            val view = LiveScene(ThemePackage(ThemeManifest("test", "index"), keys.map(make)))
            val index = view.compiled.index
            val selected = BitSet()
            index.select(selected, s, t, false)
            assertEquals(keys.size, view.compiled.nodes.size)
            for ((i, compiled) in view.compiled.nodes.withIndex()) {
                val key = compiled.widget.id
                when {
                    key == "page_label" -> Unit // The page switch itself forces a new projection.
                    key.startsWith("nav.") -> assertTrue(key, index.navigation[i])
                    key.startsWith("media.online.") || key.startsWith("app.") || key.startsWith("system.") ->
                        assertTrue(key, index.runtime[i])
                    key.startsWith("media.") -> assertTrue(key, index.media[i] && index.extraMedia[i])
                    key.startsWith("media_") -> assertTrue(key, index.media[i])
                    else -> assertTrue(key, selected[i])
                }
            }
            return view
        }
        val view = checkIndex(Signals.names.keys) { key -> node(key, key) }
        view.update(s, 0)
        assertTrue(view.update(t, 120))
        val dirty = changed(view).toSet()
        assertTrue("fault_codes" in dirty && "fault_active" in dirty)
        for (w in view.theme.widgets) {
            if (resolveBindingText(w, s) != resolveBindingText(w, t)) assertTrue(w.id, w.id in dirty)
        }
        assertTrue(view.update(t.copy(curPage = 1), 240))
        assertTrue("page_label" in changed(view))

        // A state-only dependency and a motion-only dependency must wake the same
        // subscribers even when the drawing node itself has no text binding.
        checkIndex(Signals.names.keys) { key ->
            node(key, "").copy(effects = WidgetEffects(states = listOf(
                StateStyle(conditions = listOf("has:" + Signals.wire(key)), format = "present"),
            )))
        }
        checkIndex(Signals.numericKeys) { key ->
            node(key, "").copy(effects = WidgetEffects(motions = listOf(
                WidgetMotion(EffectKind.TRANSLATE_X, source = key),
            )))
        }
    }
}
