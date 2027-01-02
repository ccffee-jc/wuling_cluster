package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

class PageCardPowertrainTest {
    private val card = ThemeWidget("page", "page", WidgetType.PAGE_CARD, 140, 50, 1000, 380)
    private val hybrid = StandardVehicleState(
        powertrain = "PHEV", powertrainCode = 1, curPage = 1, evRangeKm = 87, fuelRangeKm = 451,
        odoKm = 23000L, hevOdoKm = 12345L,
    )
    // 切换时保留旧的混动读数，验证显示逻辑不依赖这些字段恰好为零。
    private val electric = hybrid.copy(powertrain = "EV", powertrainCode = 0)

    @Test
    fun electricShowsOnlyCenteredBatteryRangeAndTotalOdometer() {
        fun columns(s: StandardVehicleState) = buildList {
            s.pageRanges(card.width.toFloat()) { dx, label, km -> add(Triple(640f + dx, label, km)) }
        }
        assertEquals(listOf(Triple(420f, "纯电续航", 87), Triple(860f, "燃油续航", 451)), columns(hybrid))
        assertEquals("总里程  : 23000 km (HEV 12345 km)", hybrid.pageOdometerText())
        for (model in listOf("F510C", "F510S", "F410S", "EQ100")) {
            val ev = electric.copy(modelId = model)
            assertEquals(listOf(Triple(640f, "纯电续航", 87)), columns(ev))
            assertEquals("总里程  : 23000 km", ev.pageOdometerText())
        }
    }

    @Test
    fun switchingPowertrainsRepaintsAllRangeColumnsAndCaptionsAndBothInfoRows() {
        val damage = DirtyRects(1280, 480)
        for ((a, b) in listOf(hybrid to electric, electric to hybrid)) {
            damage.reset(false)
            damage.card(card, a, b)
            assertFalse(damage.full)
            assertTrue(damage.contains(300, 190, 980, 276))
            assertFalse(damage.intersects(140, 380, 1140, 430))

            damage.reset(false)
            damage.card(card, a.copy(curPage = 5), b.copy(curPage = 5))
            assertFalse(damage.full)
            assertTrue(damage.contains(172, 126, 600, 150))
            assertTrue(damage.contains(172, 166, 600, 190))
            assertFalse(damage.intersects(172, 205, 600, 235))
        }

        damage.reset(false)
        damage.card(card, electric, electric.copy(evRangeKm = 86))
        assertTrue(damage.contains(560, 190, 720, 250))
        assertFalse(damage.intersects(390, 190, 450, 250))
    }

    @Test
    fun hiddenHybridValuesDoNotInvalidateElectricCards() {
        for (page in listOf(1, 5)) {
            val scene = LiveScene(BuiltInPresets.f510sOemClean().copy(widgets = listOf(card)))
            val ev = electric.copy(curPage = page)
            val phev = hybrid.copy(curPage = page)
            assertTrue(scene.update(phev, 0))
            assertTrue(scene.update(ev, 100))
            assertFalse(scene.update(ev.copy(fuelRangeKm = 0, hevOdoKm = 0L), 200))
            assertTrue(scene.update(phev, 300))
            assertTrue(scene.update(phev.copy(fuelRangeKm = 0, hevOdoKm = 0L), 400))
        }
    }
}
