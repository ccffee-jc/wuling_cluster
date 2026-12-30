package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

class GaugeTemplatesTest {
    @Test
    fun ordinaryGaugesKeepAssetNodesAndCustomisationDoesNotChangeCachedLayouts() {
        for (kind in GaugeTemplates.kinds) {
            val regular = kind.create("source", kind.width, kind.height)
            val asset = ComponentAssets.children(kind)
            val before = asset.toList()
            assertEquals(before, GaugeTemplates.children(kind, regular.copy(label = "测试", x = 27, opacity = 76)))
            val edited = GaugeTemplates.children(kind, regular.copy(accentColor = "#9A67D3", modeTint = !regular.modeTint))
            assertTrue(edited.any { it.accentColor == "#9A67D3" })
            assertEquals(before.map { it.id }, edited.map { it.id })
            for ((a, b) in before.zip(edited)) {
                assertEquals(a, b.copy(modeTint = a.modeTint, colorDark = a.colorDark, colorLight = a.colorLight,
                    accentColor = a.accentColor))
            }
            assertEquals(before, ComponentAssets.children(kind))
        }
    }

    @Test
    fun switchingAMeterInputRetainsTheAssetShapeAndDropsUnrelatedAlerts() {
        val regular = SEGMENTS.create("source", SEGMENTS.width, SEGMENTS.height)
        val asset = ComponentAssets.children(SEGMENTS).single()
        val fuel = GaugeTemplates.children(SEGMENTS, regular.copy(binding = "fuel_bars")).single()
        val speed = GaugeTemplates.children(SEGMENTS, regular.copy(binding = "speed_kmh", max = 180f)).single()
        val low = StandardVehicleState(powertrain = "PHEV", fuelBars = 14, soc = 5)
        assertEquals(asset.effects?.shape, fuel.effects?.shape)
        assertEquals(asset.effects?.shape, speed.effects?.shape)
        assertNotNull(asset.effects?.matching(low))
        assertNotNull(fuel.effects?.matching(low))
        assertNull(fuel.effects?.matching(low.copy(fuelBars = 15)))
        assertNull(speed.effects?.matching(low))
        assertEquals("has:vehicle.speed", speed.condition)
        assertEquals(180f, speed.max, 0f)
    }

    @Test
    fun allGaugesArePortableBoundedNodesWithoutTemplateDependencies() {
        assertEquals(setOf(NEEDLE, TRAIL, SEGMENTS, POWER_RAIL), GaugeTemplates.kinds)
        for (kind in GaugeTemplates.kinds) {
            val items = GaugeTemplates.children(kind)
            assertEquals(items.size, items.map { it.id }.distinct().size)
            val speed = ThemeWidget("speed", "车速", WidgetType.TEXT, 0, 0, 90, 50, binding = "speed_kmh", topSafety = true)
            val pkg = ThemePackage(ThemeManifest("demo", "demo"), items + speed)
            val profile = TargetProfile("F510S", 1280, 480, listOf(0), emptyMap())
            assertEquals(emptyList<String>(), pkg.scene.problems(profile))
            assertEquals(4, pkg.portableManifest().minRuntime)
            for (item in items) {
                assertEquals("", item.parentId)
                assertEquals(0, item.zIndex)
                assertTrue(item.x >= 0 && item.x + item.width <= kind.width)
                assertTrue(item.y >= 0 && item.y + item.height <= kind.height)
                assertFalse(item.locked)
                assertEquals(item, SceneFormat.decode(SceneFormat.encode(item)))
            }
        }
    }

    @Test
    fun conversionRetainsExistingNodePlacementAndScaledDialSettings() {
        val original = TRAIL.create("legacy", 1280, 480).copy(
            label = "回收", x = 22, y = 14, width = 140, height = 140, zIndex = 51, opacity = 73,
            binding = "power_pct", min = -100f, max = 100f, condition = "gear:D",
            reverse = true, arcStart = 13f, arcSweep = -120f, stroke = 7f,
            accentColor = "#19A287", modeTint = false,
        )
        val pkg = ThemePackage(ThemeManifest("demo", "demo"), listOf(original))
        val converted = OfficialTemplates.convert(pkg, original.id, "F510S")
        assertEquals(setOf(original.id), converted.componentRoots)
        val group = converted.scene.nodes.getValue(original.id)
        assertEquals(original.condition, group.condition)
        assertEquals(original.label, group.label)
        val band = converted.scene.ordered.single { it.visual == GaugeTemplates.NATIVE_BAND }
        assertFalse(OfficialTemplates.canConvert(band))
        assertEquals(original.x, band.x)
        assertEquals(original.y, band.y)
        assertEquals(original.width, band.width)
        assertEquals(original.height, band.height)
        assertEquals(original.zIndex, band.zIndex)
        assertEquals(original.opacity, band.opacity)
        assertEquals(original.binding, band.binding)
        assertEquals(original.reverse, band.reverse)
        assertEquals(original.modeTint, band.modeTint)
        assertEquals(original.accentColor, band.accentColor)
        assertEquals(original.stroke, band.stroke, 0f)
        assertEquals(original.arcStart, band.arcStart, 0f)
        assertEquals(original.arcSweep, band.arcSweep, 0f)
        assertEquals(original.min, band.min, 0f)
        assertEquals(original.max, band.max, 0f)
    }

    @Test
    fun needleIsAnEditablePathWithAStablePivotAndAReversedSignedRange() {
        val original = NEEDLE.create("n", 280, 280).copy(
            binding = "power_pct", min = -100f, max = 100f, reverse = true, arcStart = 33f, arcSweep = -204f,
            modeTint = false, accentColor = "#19A287",
        )
        val items = GaugeTemplates.children(NEEDLE, original)
        val blade = items.first()
        assertNull(blade.component)
        val effects = requireNotNull(blade.effects)
        assertEquals(EffectShape.PATH, effects.shape?.kind)
        assertEquals(140f, blade.x + effects.pivotX * blade.width, .01f)
        assertEquals(140f, blade.y + effects.pivotY * blade.height, .01f)
        assertEquals(3, items.count { it.effects?.shape?.kind == EffectShape.ELLIPSE })
        assertEquals("#19A287", blade.colorDark)
        for ((value, angle) in listOf(-100 to -171f, 0 to -69f, 100 to 33f)) {
            val s = StandardVehicleState(powerPct = value)
            assertEquals(angle, requireNotNull(EffectPlayer().resolve(blade, s, 0)).degrees, .001f)
        }
        assertTrue(items.none { it.matches(StandardVehicleState(vehicleFresh = false)) })
    }

    @Test
    fun ellipticalNeedleAndNonlinearFuelKeepNativeProjection() {
        val source = NEEDLE.create("n", 280, 280).copy(binding = "fuel_bars", max = 100f, reverse = true)
        val items = GaugeTemplates.children(NEEDLE, source)
        val blade = items.first()
        assertEquals(GaugeTemplates.NATIVE_BLADE, blade.visual)
        assertEquals(1f - 62f / 91f, blade.fraction(62f), .0001f)
        assertTrue(items.none { it.matches(StandardVehicleState(powertrain = "EV")) })
        assertTrue(items.none { it.matches(StandardVehicleState(fuelBars = 255)) })
        assertEquals(GaugeTemplates.NATIVE_BLADE, GaugeTemplates.children(NEEDLE, source.copy(
            width = 220, binding = "speed_kmh",
        )).first().visual)
        assertEquals(EffectShape.PATH, GaugeTemplates.children(NEEDLE, source.copy(max = 99f))
            .first().effects?.shape?.kind)
    }

    @Test
    fun trailUsesSeparateTrackBandAndTipWithConsistentRangeAndStroke() {
        val source = TRAIL.create("n", 280, 280).copy(
            width = 140, height = 140, stroke = 7f, binding = "power_pct",
            min = -100f, max = 100f, arcStart = -40f, arcSweep = -180f, reverse = true,
        )
        val (track, band, tip) = GaugeTemplates.children(TRAIL, source)
        assertEquals(EffectShape.ARC, track.effects?.shape?.kind)
        assertEquals(GaugeTemplates.NATIVE_BAND, band.visual)
        assertEquals(GaugeTemplates.NATIVE_TIP, tip.visual)
        for (node in listOf(track, band, tip)) {
            assertEquals(14f, node.stroke, .0001f)
            assertEquals(-40f, node.arcStart, .0001f)
            assertEquals(-180f, node.arcSweep, .0001f)
        }
        for (node in listOf(band, tip)) {
            assertEquals("power_pct", node.binding)
            assertTrue(node.reverse)
            assertEquals(.75f, node.fraction(-50f), .0001f)
        }
    }

    @Test
    fun editableSegmentsPreserveSocWarningAndOemGauge() {
        val segments = GaugeTemplates.children(SEGMENTS).single()
        assertEquals(EffectShape.SEGMENTS, segments.effects?.shape?.kind)
        assertEquals(20, segments.effects?.shape?.count)
        val warning = requireNotNull(segments.effects?.matching(StandardVehicleState(soc = 20)))
        assertFalse(warning.colorDark.isBlank())
        assertNull(segments.effects?.matching(StandardVehicleState(soc = 21)))
        val fuel = GaugeTemplates.children(SEGMENTS, SEGMENTS.create("f", 300, 22)
            .copy(binding = "fuel_bars", reverse = true)).single()
        assertEquals(1f - 76f / 91f, fuel.fraction(76f), .0001f)
        assertFalse(fuel.matches(StandardVehicleState(powertrain = "EV")))
    }

    @Test
    fun railValueIsUnavailableWhenPowerDirectionConflicts() {
        val items = GaugeTemplates.children(POWER_RAIL)
        val rail = items.single { it.component == POWER_RAIL }
        assertEquals(GaugeTemplates.NATIVE_RAIL, rail.visual)
        assertFalse(rail.matches(StandardVehicleState(vehicleFresh = false)))
        val kw = items.single { it.binding == "power_kw" }
        fun reading(power: Int, pct: Int): String {
            val s = StandardVehicleState(powerKw = power, powerPct = pct)
            return resolveBindingText(requireNotNull(EffectPlayer().resolve(kw, s, 0)).widget, s)
        }
        assertEquals("—", reading(-2, 50))
        assertEquals("—", reading(3, -5))
        assertEquals("-2 kW", reading(-2, -5))
        assertEquals("3 kW", reading(3, 5))
        assertEquals("0 kW", reading(0, 0))
    }
}
