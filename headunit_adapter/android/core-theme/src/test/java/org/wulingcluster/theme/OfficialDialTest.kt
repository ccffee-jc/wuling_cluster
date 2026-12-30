package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.NAV_LEFT_WING

class OfficialDialTest {
    private val template = OfficialTemplates.create(NAV_LEFT_WING)
    private val live = StandardVehicleState(modelId = "F510S", speedKmh = 128, powerKw = 32, powerPct = 24)

    @Test fun convertedLeavesRetainCoordinatesAndSignalsAcrossSerialization() {
        val source = NAV_LEFT_WING.create("wing", 1280, 480)
        val original = ThemePackage(ThemeManifest("dial", "速度表"), listOf(source))
        val edited = OfficialTemplates.convert(original, source.id, "F510S")
        val flat = ThemePackage(edited.portableManifest(), ThemePackage.parseWidgets(edited.toLayoutJson(), 2))
        assertEquals(4, flat.manifest.minRuntime)
        assertTrue(flat.widgets.none { it.component == NAV_LEFT_WING })
        assertEquals(5, flat.widgets.count { it.effects?.shape?.kind == EffectShape.ARC })
        val labels = flat.widgets.filter { it.visual.startsWith("native.dial.mark") }
        assertEquals(listOf("0", "40", "80", "120", "160", "180"), labels.map { it.format })
        assertTrue(labels.all { it.type == WidgetType.TEXT && !it.locked })
        for (mark in labels) {
            val expected = OfficialDial.markByVisual.getValue(mark.visual)
            val n = flat.scene.world.getValue(mark.id)
            assertEquals(expected.x, n.x + n.width * .5f, .51f)
            assertEquals(expected.y, n.y + n.height * .5f, .51f)
        }
        val speed = flat.scene.ordered.single { it.visual == OfficialDial.SPEED }
        assertEquals("speed_kmh", speed.binding)
        assertTrue(speed.topSafety && flat.scene.shown(speed, live))
        assertEquals("128", resolveBindingText(speed, live))
        assertEquals(4, flat.widgets.count { it.isDialPower || it.visual == OfficialDial.RAIL })
        assertEquals("32", resolveBindingText(flat.widgets.single { it.visual == OfficialDial.KW }, live))
        assertEquals(1, flat.widgets.count { it.visual == OfficialDial.NEEDLE })
        assertEquals(1, flat.widgets.count { it.visual == OfficialDial.TRAIL_KEY })
    }

    @Test fun percentageHandlesBothDirectionsZeroConflictAndMissingState() {
        val pct = template.widgets.single { it.visual == OfficialDial.PERCENT }
        assertEquals("输出 24%", resolveBindingText(pct, live))
        assertEquals("回收 40%", resolveBindingText(pct, live.copy(powerKw = -20, powerPct = -40)))
        assertEquals("", resolveBindingText(pct, live.copy(powerKw = -20)))
        assertFalse(template.scene.shown(pct, live.copy(powerPct = 0)))
        assertFalse(template.scene.shown(pct, live.copy(vehicleFresh = false)))
        val view = LiveScene(template)
        view.update(live, 0L, true)
        fun changed(next: StandardVehicleState, now: Long): Set<String> {
            assertTrue(view.update(next, now))
            return buildSet { view.dirtyWidgets { w, _, _ -> add(w.visual) } }
        }
        val labels = listOf(OfficialDial.KW, OfficialDial.KW_UNIT, OfficialDial.PERCENT)
        assertTrue(changed(live.copy(powerPct = 80), 200L).containsAll(labels))
        assertTrue(changed(live.copy(powerPct = 80, powerKw = -18), 300L).containsAll(labels))
        val speed = changed(live.copy(speedKmh = 72), 400L)
        assertTrue(speed.containsAll(listOf(OfficialDial.TRAIL_KEY, OfficialDial.NEEDLE, OfficialDial.SPEED)))
    }
}
