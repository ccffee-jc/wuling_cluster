package org.wulingcluster.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.MAP_FULLBLEED

/**
 * 设计稿主题包回归：全屏地图 v2.0.0（/主题设计_全屏地图HUD/nav_fullbleed_hud.wctheme.zip）。
 * 真实 ThemeArchive.importZip 验证：车速卡内转向灯/大灯图标、已删 km/h 与「驾驶模式」字样、
 * 右下故障码胶囊（vehicle.fault_codes 十六进制 + vehicle.fault_active 条件切换常态/高亮）、
 * 真实 F510S 规格下 Scene.problems 为空。
 */
class MapThemePackageTest {
    @get:Rule val temp = TemporaryFolder()

    private fun zipFile(): File {
        val candidates =
            listOf(
                File("../../../主题设计_全屏地图HUD/nav_fullbleed_hud.wctheme.zip"),
                File("../../主题设计_全屏地图HUD/nav_fullbleed_hud.wctheme.zip"),
                File("../主题设计_全屏地图HUD/nav_fullbleed_hud.wctheme.zip"),
                File("主题设计_全屏地图HUD/nav_fullbleed_hud.wctheme.zip"),
            )
        return candidates.firstOrNull { it.isFile } ?: candidates.first()
    }

    @Test
    fun importsAndMatchesV200Layout() {
        val zip = zipFile()
        assumeTrue("缺少设计稿主题包 ${zip.absolutePath}", zip.isFile)

        val archive = ThemeArchive(temp.newFolder())
        val pkg = zip.inputStream().use { archive.importZip(it) }
        // nav_fullbleed_hud 已随 APK 内置：同名外部导入会自动重命名，避免遮蔽内置主题
        assertTrue(pkg.manifest.id.startsWith("custom_"))
        assertEquals("2.2.0", pkg.manifest.version)
        assertEquals(36, pkg.widgets.size)
        val byId = pkg.widgets.associateBy { it.id }
        // v2.0.0 起改为全幅自绘地图：占用 NAV 组件组的 MAP_FULLBLEED，不再依赖外部地图视频槽
        assertTrue(pkg.usesNavigationWidgets)
        assertEquals(setOf(MAP_FULLBLEED), pkg.components)
        assertTrue(pkg.widgets.none { it.type == WidgetType.VIDEO_SLOT })
        val map = byId.getValue("map_fullbleed")
        assertEquals(WidgetType.INSTRUMENT, map.type)
        assertEquals(MAP_FULLBLEED, map.component)
        assertEquals(0, map.x); assertEquals(0, map.y)
        assertEquals(1280, map.width); assertEquals(480, map.height)
        // B+ 架构：自绘视觉用字符串 key 声明并走注册表，参数放节点 params（缺省即原 Apple 画面）
        assertEquals("nav.fullbleed", map.visual)
        assertEquals("nav.fullbleed", ClusterComponent.MAP_FULLBLEED.defaultVisualKey)
        assertEquals(map.visual, ThemeVisualRegistry.keyOf(map))
        val params = map.paramsValue
        assertEquals(92f, params.float("carWidth", 0f))
        assertEquals(98f, params.float("carHeight", 0f))
        assertEquals(428f, params.float("carGround", 0f))
        assertTrue(params.bool("showLimit", false))
        assertTrue(params.bool("showTrafficLight", false))
        assertTrue(params.bool("showCamera", false))
        assertTrue(params.bool("showFooter", false))
        assertTrue(params.bool("showCruiseHud", false))
        assertFalse(byId.containsKey("center_page"))
        assertFalse(byId.containsKey("slot_map"))

        val expectedSignals =
            listOf(
                "vehicle.speed", "vehicle.odo_km", "vehicle.trip_km", "battery.soc", "battery.range",
                "fuel.range", "fuel.bars", "vehicle.gear", "vehicle.drive_mode", "vehicle.clock",
                "vehicle.fault_codes", "vehicle.fault_active",
            )
        assertEquals(expectedSignals.toSet(), pkg.manifest.requiredSignals.toSet())

        // 车速卡：已删 km/h 与「驾驶模式」说明；转向灯/大灯图标在卡内顶部两角
        assertFalse(byId.containsKey("speed_unit"))
        assertFalse(byId.containsKey("mode_caption"))
        assertFalse(byId.containsKey("lamp_strip"))
        assertFalse(byId.containsKey("card_page"))
        val tl = byId.getValue("turn_left")
        val tr = byId.getValue("turn_right")
        val beam = byId.getValue("headlamp")
        assertEquals(WidgetType.LAMP, tl.type)
        assertEquals("turn_left", tl.lampKey)
        assertEquals(WidgetType.LAMP, beam.type)
        assertEquals("low_beam", beam.lampKey)
        assertTrue(tl.y < 90 && tr.y < 90 && beam.y < 90)
        // 转向灯分置车速卡左右两侧；大灯移到右上续航/能量卡内
        assertTrue(tl.x < 96)
        assertTrue(tr.x > 150)
        assertTrue(beam.x >= 1068 && beam.y < 80)

        // Apple 风格：旧强调竖条与故障码文字节点已移除
        assertFalse(byId.containsKey("accent_speed"))
        assertFalse(byId.containsKey("accent_energy"))
        assertFalse(byId.containsKey("fault_val"))
        assertFalse(byId.containsKey("fault_warn"))
        assertEquals(26f, byId.getValue("card_speed").cornerRadius)
        assertEquals(26f, byId.getValue("card_energy").cornerRadius)
        assertEquals(84f, byId.getValue("speed_val").fontSize)
        assertEquals(26f, byId.getValue("card_energy").cornerRadius)

        // 右上能量卡：纯电单区 = 小标「纯电续航」+ 32pt 绿色大号续航 + 电量条 + 「电量 78%」脚注
        val evLabel = byId.getValue("ev_label")
        val evRange = byId.getValue("ev_range")
        val evBar = byId.getValue("ev_soc_bar")
        val evSocLabel = byId.getValue("ev_soc_label")
        val evSocValue = byId.getValue("ev_soc_value")
        assertEquals("纯电续航", evLabel.format)
        assertEquals(12f, evLabel.fontSize)
        assertEquals("ev_range", evRange.binding) // 导入按 Signals.legacy 归一为旧名
        assertEquals("%s km", evRange.format)
        assertEquals(32f, evRange.fontSize)
        assertTrue(evRange.bold)
        assertEquals(WidgetType.PROGRESS_BAR, evBar.type)
        assertEquals("soc", evBar.binding)
        assertEquals(160, evBar.width)
        assertEquals(8, evBar.height)
        assertEquals("soc", evSocValue.binding)
        assertEquals("%s%%", evSocValue.format)
        assertEquals("电量", evSocLabel.format)
        assertTrue(evLabel.y < evRange.y && evRange.y + evRange.height <= evBar.y && evBar.y + evBar.height < evSocValue.y)

        // PHEV 双区：上纯电（22pt 绿 + 百分比 + 条）、下燃油（22pt 橙 + 原厂油量条），全部在能量卡内
        val phevEv = byId.getValue("phev_ev_range")
        val phevSoc = byId.getValue("phev_soc_value")
        val phevFuel = byId.getValue("phev_fuel_range")
        val phevFuelBar = byId.getValue("phev_fuel_bar")
        // 燃油侧只保留大号续航 + 油量条，不显示 n/8 格数文字
        assertFalse(byId.containsKey("phev_fuel_value"))
        assertEquals(22f, phevEv.fontSize)
        assertEquals(22f, phevFuel.fontSize)
        assertEquals("%s%%", phevSoc.format)
        // 导入早期 0..8 油量条时，按原车 0..100 量程和非线性刻度显示。
        assertEquals(100f, phevFuelBar.max)
        assertEquals(0f, phevFuelBar.fraction(7f))
        assertEquals(1f, phevFuelBar.fraction(91f))
        assertEquals("fuel_bars", phevFuelBar.binding)
        val phevSocBar = byId.getValue("phev_soc_bar")
        assertTrue(phevEv.y + phevEv.height <= phevSocBar.y)
        assertTrue(phevSocBar.y + phevSocBar.height < phevFuel.y)
        assertTrue(phevFuel.y + phevFuel.height < phevFuelBar.y)
        for (n in listOf(evLabel, evRange, evBar, evSocLabel, evSocValue, phevEv, phevSoc, phevSocBar, phevFuel, phevFuelBar)) {
            assertTrue(n.x >= 1068 && n.x + n.width <= 1260)
            assertTrue(n.y >= 40 && n.y + n.height <= 204)
        }

        // 右下仅图标故障胶囊：与左下里程胶囊底边对称，常态/警示两枚 IMAGE 由 fault_active 条件切换
        val card = byId.getValue("card_fault")
        assertEquals(1196, card.x)
        assertEquals(426, card.y)
        assertEquals(64, card.width)
        assertEquals(38, card.height)
        assertEquals(19f, card.cornerRadius)
        val idle = byId.getValue("fault_icon_idle")
        val warn = byId.getValue("fault_icon_warn")
        assertEquals(WidgetType.IMAGE, idle.type)
        assertEquals(WidgetType.IMAGE, warn.type)
        assertEquals("assets/fault_idle_light.png", idle.assetLight)
        assertEquals("assets/fault_idle_dark.png", idle.assetDark)
        assertEquals("assets/fault_warn_light.png", warn.assetLight)
        assertEquals("assets/fault_warn_dark.png", warn.assetDark)
        assertEquals("contain", idle.imageFit)
        assertEquals("lt:vehicle.fault_active:1", idle.condition)
        assertEquals("gt:vehicle.fault_active:0", warn.condition)
        assertEquals(26, idle.width)
        assertEquals(26, idle.height)
        assertTrue(idle.x > card.x && idle.x + idle.width < card.x + card.width)
        assertTrue(idle.y > card.y && idle.y + idle.height < card.y + card.height)

        // 真实 F510S 规格下：全部 requiredSignals / 条件 / 指示灯均可解析，无结构告警
        val lamps =
            listOf(
                "side_marker", "low_beam", "high_beam", "rear_fog", "front_fog", "turn_left", "turn_right",
                "door_open", "hood_open", "trunk_open", "charging_line", "charging_status", "soc_low",
                "batt_12v_fault", "batt_heat", "power_recycle", "epb_work", "epb_fault", "avh_work",
                "avh_fault", "power_limit", "insulated_fault", "evp_fault", "eps_fault", "tire_pressure",
                "abs_fault", "brake_system", "thermal_runaway", "motor_overheat", "vehicle_fault", "airbag",
                "seat_belt", "seat_belt2", "antitheft", "lam_off", "esc_work", "esc_off", "hv_ready",
                "engine_fault", "eng_oil_prs", "water_overheat", "gpf_warn", "trans_mlf", "hdc",
                "adas_collision",
            ).associateWith { it }
        val profile = TargetProfile("F510S", 1280, 480, listOf(0, 1, 2, 4, 5), lamps)
        val scene = pkg.scene
        assertEquals(emptyList<String>(), scene.problems(profile))

        // 运行时真实状态：无故障灰态图标可见，有故障位时警示红图标可见
        val clear = StandardVehicleState()
        assertTrue(scene.shown(idle, clear.copy(themeDark = true)))
        assertTrue(scene.shown(idle, clear.copy(themeDark = false)))
        assertFalse(scene.shown(warn, clear.copy(themeDark = true)))
        assertFalse(scene.shown(warn, clear.copy(themeDark = false)))
        val fault = clear.copy(lampWord1 = 0x20000044L, lampWord2 = 0x4L, themeDark = true)
        assertFalse(scene.shown(idle, fault))
        assertTrue(scene.shown(warn, fault))
        // W2 bit20 为油量图标，bit2 为整车故障。
        val fuelIcon = clear.copy(lampWord2 = 0x100000L, themeDark = false)
        assertTrue(scene.shown(idle, fuelIcon))
        assertFalse(scene.shown(warn, fuelIcon))
        val faultW2 = clear.copy(lampWord1 = 0L, lampWord2 = 0x4L, themeDark = false)
        assertFalse(scene.shown(idle, faultW2))
        assertTrue(scene.shown(warn, faultW2))
    }
}
