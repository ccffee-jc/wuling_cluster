package org.wulingcluster.theme

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

class AlertSignalsTest {
    private val previous = BindingFrame.current
    private val oldMedia = ThemeMediaState.current
    private val trip = L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP)
    private val car = StandardVehicleState(modelId = "F510S", vehicleFresh = true)
    private val tire = car.copy(tireAlert = intArrayOf(1, 0, 0, 0))
    private val both = tire.copy(activeLamps = listOf("vehicle_fault"))

    @After fun clear() {
        BindingFrame.current = previous
        ThemeMediaState.current = oldMedia
    }

    private fun node(key: String, condition: String = "") =
        ThemeWidget(key, key, WidgetType.TEXT, 0, 0, 180, 40, binding = key, condition = condition)

    private fun layout(vararg nodes: ThemeWidget) =
        ThemePackage(ThemeManifest("alerts", "告警"), nodes.toList())

    private val signals = listOf("alert.active", "alert.level", "alert.count", "alert.type", "alert.takeover",
        "alert.title", "alert.summary", "alert.message", "bay.currentPage", "alert.item.0", "alert.item.1")

    @Test fun samplesRespectFreshnessPriorityAndManualPanelSelection() {
        fun sample(s: StandardVehicleState, prefs: L31VisualPrefs = trip) =
            SignalReadings.sample(s, ClusterNavSnapshot.EMPTY, null, 1000, signals, prefs)
                .associate { it.id to it.value }
        val clean = sample(car)
        assertEquals("0", clean["alert.active"])
        assertEquals("0", clean["alert.count"])
        assertEquals("none", clean["alert.type"])
        assertNull(clean["alert.title"])
        assertNull(clean["alert.summary"])
        assertNull(clean["alert.item.0"])
        val single = sample(tire)
        assertEquals("1", single["alert.level"])
        assertEquals("tire", single["alert.type"])
        assertEquals("tires", single["bay.currentPage"])
        val critical = sample(both)
        assertEquals("2", critical["alert.count"])
        assertEquals("2", critical["alert.level"])
        assertEquals("critical", critical["alert.type"])
        assertEquals("车辆警报", critical["alert.title"])
        assertEquals("整车故障", critical["alert.summary"])
        assertEquals("胎压异常 左前", critical["alert.item.1"])
        assertEquals("整车故障、胎压异常 左前", critical["alert.message"])
        assertEquals("faults", critical["bay.currentPage"])
        assertEquals("1", critical["alert.takeover"])
        val manual = trip.copy(manualPanelAlerts = L31AuroraWingLogic.panelAlerts(both))
        val acknowledged = sample(both, manual)
        assertEquals("trip", acknowledged["bay.currentPage"])
        assertEquals("0", acknowledged["alert.takeover"])
        assertEquals("1", acknowledged["alert.active"])
        val lost = sample(both.copy(vehicleFresh = false), manual)
        assertEquals("trip", lost["bay.currentPage"])
        assertTrue(lost.filterKeys { it.startsWith("alert.") }.values.all { it == null })
    }

    @Test fun inactiveChildrenWakeEvenIfAlertStageHasNotChanged() {
        val doc = layout(
            node("alert.item.0", "media:bay.faults"),
            node("alert.item.1", "has:alert.item.1"),
            node("alert.summary", "media:bay.reminder"),
            node("alert.title", "media:bay.tires"),
            node("bay.currentPage"),
            node("alert.takeover"),
        )
        val live = LiveScene(doc)
        var now = 0L
        fun visible(state: StandardVehicleState, prefs: L31VisualPrefs = trip): Set<String> {
            assertTrue(live.update(state, ++now, prefs = prefs))
            return live.normal.mapTo(mutableSetOf()) { it.binding }
        }
        assertTrue("alert.title" in visible(tire))
        val severe = visible(both)
        assertFalse("alert.title" in severe)
        assertTrue("alert.item.0" in severe && "alert.item.1" in severe)
        val more = both.copy(activeLamps = both.activeLamps + "airbag")
        visible(more)
        val dirty = buildSet { live.dirtyWidgets { w, _, _ -> add(w.binding) } }
        assertTrue("unchanged first item has moved", "alert.item.0" in dirty)
        val manual = trip.copy(manualPanelAlerts = L31AuroraWingLogic.panelAlerts(more))
        val acknowledged = visible(more, manual)
        assertTrue("alert.summary" in acknowledged && "alert.item.0" !in acknowledged)
        assertTrue("alert.summary" in visible(more, manual.copy(subPanelMode = L31SubPanelMode.TPMS)))
        val newFault = more.copy(brakeRedActive = true)
        assertTrue("alert.item.0" in visible(newFault, manual))
        val stale = visible(newFault.copy(vehicleFresh = false))
        assertFalse("alert.item.1" in stale || "alert.summary" in stale)
    }

    @Test fun allTenPositionsAreBoundAndSurviveTheLayoutCodec() {
        val full = both.copy(
            brakeRedActive = true, activeLamps = listOf("thermal_runaway", "vehicle_fault", "insulated_fault",
                "eng_oil_prs", "water_overheat", "motor_overheat", "batt_12v_fault", "airbag"),
            tireAlert = intArrayOf(1, 1, 0, 0),
        )
        val nodes = (0..9).map { node("alert.item.$it", "has:alert.item.$it") }
        val doc = layout(*nodes.toTypedArray())
        assertEquals(nodes, ThemePackage.parseWidgets(doc.toLayoutJson(), 2))
        val readings = SignalReadings.sample(full, ClusterNavSnapshot.EMPTY, null, 0, nodes.map { it.binding })
        assertEquals(10, readings.size)
        assertEquals("制动系统报警", readings.first().value)
        assertEquals("胎压异常", readings.last().value)
        assertTrue(readings.all { it.value != null && !it.numeric })
        assertTrue(VisibilityRule("state:tire_warning").matches(full))
        assertFalse(VisibilityRule("state:tire_warning").matches(full.copy(vehicleFresh = false)))
    }

    @Test fun equalCountReplacementRefreshesRowsAndManualReminderWithoutAnExtraClockTick() {
        val live = LiveScene(layout(
            node("alert.item.0", "media:bay.faults"),
            node("alert.item.1", "media:bay.faults"),
            node("alert.summary", "media:bay.reminder"),
            node("alert.count"),
        ))
        val airbag = both.copy(activeLamps = listOf("airbag"))
        val right = airbag.copy(tireAlert = intArrayOf(0, 1, 0, 0))
        fun dirty() = buildSet { live.dirtyWidgets { w, _, _ -> add(w.binding) } }
        live.update(both, 1000, prefs = trip)
        assertTrue(live.update(airbag, 1001, prefs = trip))
        assertEquals("安全气囊故障", BindingFrame.current.text("alert.item.0"))
        assertTrue("alert.item.0" in dirty())
        assertFalse("alert.count" in dirty())
        assertTrue(live.update(right, 1002, prefs = trip))
        assertEquals("胎压异常 右前", BindingFrame.current.text("alert.item.1"))
        assertTrue("alert.item.1" in dirty())
        val manual = trip.copy(manualPanelAlerts = L31AuroraWingLogic.panelAlerts(both) or
            L31AuroraWingLogic.panelAlerts(right))
        assertTrue(live.update(right, 1003, prefs = manual))
        assertEquals("安全气囊故障", BindingFrame.current.text("alert.summary"))
        assertTrue(live.update(both, 1004, prefs = manual))
        assertEquals("整车故障", BindingFrame.current.text("alert.summary"))
        assertTrue("alert.summary" in dirty())
        assertFalse(live.update(both.copy(speedKmh = 30), 1005, prefs = manual))
    }

    @Test fun apiAndPresenceConditionsDeclareTheirRuntimeAndPageDependencies() {
        val counted = node("alert.count")
        val page = node("bay.currentPage")
        val visibility = node("speed_kmh", "eq:alert.takeover:1")
        val branch = node("speed_kmh").copy(effects = WidgetEffects(states = listOf(
            StateStyle(listOf("has:bay.currentPage"), format = "page %s"),
        )))
        for (item in listOf(counted, page, visibility, branch, node("speed_kmh", "state:tire_warning"),
            node("speed_kmh", "media:bay.tires"), node("speed_kmh", "has:alert.item.0"))) {
            val doc = layout(item)
            assertEquals(item.id, 4, doc.portableManifest().minRuntime)
            assertTrue(validThemeCondition(item.condition))
        }
        for (item in listOf(page, visibility, branch)) {
            val doc = layout(item)
            assertTrue(doc.usesNavBay && doc.usesMusicWidgets)
            val runtime = LiveScene(doc)
            assertTrue(runtime.compiled.index.bayRules[0])
        }
        assertFalse(layout(counted).usesNavBay)
    }
}
