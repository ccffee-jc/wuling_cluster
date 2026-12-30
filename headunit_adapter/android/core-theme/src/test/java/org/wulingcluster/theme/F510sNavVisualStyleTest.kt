package org.wulingcluster.theme

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class F510sNavVisualStyleTest {
    private val palettes = listOf(
        L31AuroraWingPalette.NIGHT_GOLD, L31AuroraWingPalette.NIGHT_BLUE,
        L31AuroraWingPalette.DAY_GOLD, L31AuroraWingPalette.DAY_BLUE,
    )

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val x = (color ushr shift and 255) / 255.0
            return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
        }
        return channel(16) * 0.2126 + channel(8) * 0.7152 + channel(0) * 0.0722
    }

    private fun contrast(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    @Test
    fun guidanceRemainsDistinctFromRoadAcrossAllTwelveModePairs() {
        assertEquals(4, palettes.map { it.m5.turn }.toSet().size)
        assertEquals(4, palettes.map { it.m5.mid }.toSet().size)

        for (p in palettes) {
            val modeColors = listOf("E", "N", "S").map { p.m5.mode(it) }
            assertEquals("${p.id} E/N/S mode colors must be distinct", 3, modeColors.toSet().size)
            assertEquals(p.m5.E, p.m5.mode("e"))
            assertEquals(p.m5.S, p.m5.mode("s"))
            assertEquals(p.m5.N, p.m5.mode("unknown"))

            for (drive in listOf("E", "N", "S")) {
                val accent = p.modeAccent(drive)
                val ink = NavMaterial.route(p, accent)
                // M5 契约：驾驶模式仅作用于壳体强调色，导航主墨色锚定色板 m5.turn 不漂移
                assertEquals("${p.id}/$drive route ink", p.m5.turn, ink)
                assertTrue("${p.id}/$drive turn vs body", contrast(ink, p.m5.body) >= 4.5)
                assertTrue("${p.id}/$drive turn vs peak", contrast(ink, p.m5.peak) >= 4.0)
                assertTrue("${p.id}/$drive mode accent vs body", contrast(p.m5.mode(drive), p.m5.body) >= 4.5)
                for (stop in 0..2) {
                    val ratio = contrast(ink, NavMaterial.roadTone(p, stop))
                    assertTrue("${p.id}/$drive stop=$stop CR=$ratio", ratio >= 4.0)
                }
            }
        }
    }

    @Test
    fun dayGoldNeverUsesLightGoldAsRouteInk() {
        val dayGold = L31AuroraWingPalette.DAY_GOLD
        assertTrue(contrast(dayGold.modeN.speedAccent, dayGold.wingTrack) < 2.0)
        assertEquals(0xFF795414.toInt(), NavMaterial.route(dayGold, dayGold.modeN))
        assertTrue(contrast(NavMaterial.route(dayGold, dayGold.modeN), dayGold.m5.body) >= 5.0)

        val dayBlue = L31AuroraWingPalette.DAY_BLUE
        assertEquals(0xFF005A89.toInt(), NavMaterial.route(dayBlue, dayBlue.modeN))
        assertTrue(contrast(NavMaterial.route(dayBlue, dayBlue.modeN), dayBlue.m5.body) >= 5.0)
    }

    @Test
    fun roadGlowFadesBeforeEitherClipEdgeWithoutShrinkingStraightRoads() {
        val left = 392f
        val right = 888f
        val expectedRadius = NavRoadGeometry.adaptiveFarWidth(3) * 0.5f + 8f
        assertEquals(164f, expectedRadius, 0.001f)

        val road = NavRoadGeometry()
        val noseY = NavCarPose.NOSE_Y
        for (top in listOf(214f, 256f)) {
            for (bend in listOf(-1f, -0.6f, 0f, 0.6f, 1f)) {
                road.sample(left, top, right, 376f, noseY, bend)
                val x = road.centerAtY(road.top + 10f)
                assertEquals(NavCarPose.CX, x, 0f)
                val radius = roadGlowRadius(left, right, x)
                assertEquals(expectedRadius, radius, 0.001f)
                assertTrue(x - radius >= left && x + radius <= right)
            }
        }
        assertEquals(expectedRadius, roadGlowRadius(left, right, 640f), 0.001f)
        assertEquals(1f, roadGlowRadius(left, right, right - 1f), 0.001f)
        assertEquals(0f, roadGlowRadius(left, right, right), 0f)
        assertEquals(0f, roadGlowRadius(left, right, left), 0f)
        assertEquals(0f, roadGlowRadius(right, left, 640f), 0f)
        assertEquals(0f, roadGlowRadius(Float.NaN, right, 640f), 0f)

        assertEquals(16f, roadGlowHalfHeight(256f), 0.001f)
        assertEquals(6f, roadGlowHalfHeight(370f), 0.001f)
        assertEquals(0f, roadGlowHalfHeight(376f), 0f)
        assertEquals(0f, roadGlowHalfHeight(Float.NaN), 0f)
    }

    @Test
    fun roadTonesMatchCalibratedOpaqueStopsAcrossAllPalettes() {
        fun check(p: L31AuroraWingPalette, vararg rgb: Int) {
            assertEquals(3, rgb.size)
            for (stop in 0..2) {
                assertEquals("${p.id} stop=$stop", 0xFF000000.toInt() or rgb[stop], NavMaterial.roadTone(p, stop))
            }
            assertEquals("${p.id} stop>=2 falls back to near", NavMaterial.roadTone(p, 2), NavMaterial.roadTone(p, 3))
            assertEquals("${p.id} asphalt == mid", NavMaterial.roadTone(p, 1), NavMaterial.roadAsphalt(p))
            val farLum = luminance(NavMaterial.roadTone(p, 0))
            val midLum = luminance(NavMaterial.roadTone(p, 1))
            val nearLum = luminance(NavMaterial.roadTone(p, 2))
            if (p.isDay) {
                assertTrue("${p.id} day stops brighten near", farLum < midLum && midLum < nearLum)
            } else {
                assertTrue("${p.id} night stops deepen near", farLum > midLum && midLum > nearLum)
            }
        }
        check(L31AuroraWingPalette.NIGHT_GOLD, 0x24323E, 0x18232D, 0x101A23)
        check(L31AuroraWingPalette.DAY_GOLD, 0xC8D5DF, 0xD5DFE6, 0xE0E8EF)
        check(L31AuroraWingPalette.NIGHT_BLUE, 0x20394E, 0x152C3E, 0x102131)
        check(L31AuroraWingPalette.DAY_BLUE, 0xBED1E0, 0xC9DDEB, 0xD7E6F1)
    }

    @Test
    fun roadLaneMaterialsMeetCompositeContrastAcrossAllTwelveModePairs() {
        // 验证 compositeOver 纯 JVM 合成基线（全透/不透/半透）
        assertEquals(0xFF102030.toInt(), NavMaterial.compositeOver(0x00FF0000, 0xFF102030.toInt()))
        assertEquals(0xFF405060.toInt(), NavMaterial.compositeOver(0xFF405060.toInt(), 0xFF102030.toInt()))

        for (p in palettes) {
            val asphalt = NavMaterial.roadAsphalt(p)
            assertEquals("${p.id} M5 does not dim unadvised lanes", 0, NavMaterial.unadvisedLaneDim(p))

            val unadvisedArrow = NavMaterial.unadvisedLaneArrow(p)
            assertEquals("${p.id} unadvised arrow opaque", 0xFF, (unadvisedArrow ushr 24) and 0xFF)
            val unadvisedCr = contrast(unadvisedArrow, asphalt)
            assertTrue("${p.id} unadvised CR=$unadvisedCr", unadvisedCr >= 4.0)

            for (laneType in 1..6) {
                val edgeColor = NavMaterial.specialLaneEdge(p, laneType)
                val badgeColor = NavMaterial.specialLaneBadgeText(p, laneType)
                assertEquals(if (p.isDay) 0xFF956517.toInt() else 0xFFF2C775.toInt(), edgeColor)
                assertEquals(if (p.isDay) 0xFF704500.toInt() else 0xFFFFDB8F.toInt(), badgeColor)
                val edgeCr = contrast(edgeColor, asphalt)
                val badgeCr = contrast(badgeColor, asphalt)
                assertTrue("${p.id} specialType=$laneType edge CR=$edgeCr", edgeCr >= 3.5)
                assertTrue("${p.id} specialType=$laneType badge CR=$badgeCr", badgeCr >= 5.0)
            }

            for (drive in listOf("E", "N", "S")) {
                val accent = p.modeAccent(drive)
                val fill = NavMaterial.advisedLaneFill(p, accent)
                assertEquals("${p.id}/$drive advised fill == m5.wash", p.m5.wash, fill)
                assertEquals("${p.id}/$drive advised fill opaque", 0xFF, (fill ushr 24) and 0xFF)
                assertNotEquals("${p.id}/$drive wash must differ from asphalt", asphalt, fill)
                val laneSeparationCr = contrast(fill, asphalt)
                assertTrue("${p.id}/$drive wash vs asphalt CR=$laneSeparationCr", laneSeparationCr >= 1.18)

                val advisedEdge = NavMaterial.advisedLaneEdge(p, accent)
                assertEquals("${p.id}/$drive advised edge == m5.rail", p.m5.rail, advisedEdge)
                val advisedEdgeCr = contrast(advisedEdge, asphalt)
                assertTrue("${p.id}/$drive advisedEdge CR=$advisedEdgeCr", advisedEdgeCr >= 5.0)

                val advisedArrow = NavMaterial.advisedLaneArrow(p, accent)
                assertEquals("${p.id}/$drive advised arrow == m5.arrow", p.m5.arrow, advisedArrow)
                val advisedCr = contrast(advisedArrow, fill)
                assertTrue("${p.id}/$drive advised composite CR=$advisedCr", advisedCr >= 7.0)
                assertTrue(
                    "${p.id}/$drive advised ($advisedCr) should stand out over unadvised ($unadvisedCr)",
                    advisedCr > unadvisedCr + 1.0,
                )
            }
        }
    }

    @Test
    fun ambientIsOpaquePeakAndTypographyAndSemanticsMeetContrast() {
        for (p in palettes) {
            assertEquals("${p.id} ambient == m5.peak", p.m5.peak, NavMaterial.ambient(p))
            assertEquals("${p.id} ambient opaque", 0xFF, (NavMaterial.ambient(p) ushr 24) and 0xFF)

            assertTrue("${p.id} ink vs body", contrast(p.m5.ink, p.m5.body) >= 10.0)
            assertTrue("${p.id} ink vs peak", contrast(p.m5.ink, p.m5.peak) >= 10.0)
            assertTrue("${p.id} sub vs body", contrast(p.m5.sub, p.m5.body) >= 5.0)
            assertTrue("${p.id} sub vs peak", contrast(p.m5.sub, p.m5.peak) >= 5.0)

            assertEquals(3, setOf(p.m5.red, p.m5.green, p.m5.amber).size)
            assertTrue("${p.id} red vs peak", contrast(p.m5.red, p.m5.peak) >= 4.5)
            assertTrue("${p.id} green vs peak", contrast(p.m5.green, p.m5.peak) >= 4.5)
            assertTrue("${p.id} amber vs peak", contrast(p.m5.amber, p.m5.peak) >= 4.5)
        }
        assertTrue(NavMaterial.DISTANCE >= 2f * NavMaterial.STREET)
        assertTrue(NavMaterial.SIGNAL_SEC > NavMaterial.DISTANCE)
        assertEquals(46f, NavMaterial.DISTANCE, 0.001f)
        assertEquals(40f, NavMaterial.DISTANCE_COMPACT, 0.001f)
        assertEquals(1f, NavMaterial.DISTANCE_SCALE_X, 0f)
        assertEquals(22f, NavMaterial.STREET, 0.001f)
        assertEquals(20f, NavMaterial.STREET_COMPACT, 0.001f)
        assertEquals(18f, NavMaterial.UNIT, 0.001f)
        assertEquals(50f, NavMaterial.SIGNAL_SEC, 0.001f)
        assertEquals(16f, NavMaterial.EVENT_DIST, 0.001f)
        assertEquals(15f, NavMaterial.EVENT_LABEL, 0.001f)
        assertEquals(17f, NavMaterial.BOTTOM_DIST, 0.001f)
        assertEquals(15f, NavMaterial.BOTTOM_META, 0.001f)
        assertEquals(12f, NavMaterial.LANE_BADGE, 0.001f)
        assertEquals(14f, NavMaterial.BODY, 0.001f)
        assertEquals(12f, NavMaterial.NOTE, 0.001f)
    }

    @Test
    fun m5EventChipAndSafetySignMaterialsMeetContrastAcrossAllPalettes() {
        for (p in palettes) {
            val chipFill = NavMaterial.eventChipFill(p)
            val chipAlpha = ((chipFill ushr 24) and 0xFF) / 255f
            assertEquals("${p.id} chip alpha", if (p.isDay) 0.80f else 0.72f, chipAlpha, 0.5f / 255f)
            assertEquals("${p.id} safety badge reuses chip fill", chipFill, NavMaterial.safetyBadgeFill(p))

            val chipSurface = NavMaterial.compositeOver(chipFill, p.m5.body)
            val chipInkCr = contrast(p.m5.ink, chipSurface)
            val chipRedCr = contrast(p.m5.red, chipSurface)
            val chipAmberCr = contrast(p.m5.amber, chipSurface)
            assertTrue("${p.id} event chip ink CR=$chipInkCr", chipInkCr >= 10.0)
            assertTrue("${p.id} event chip red CR=$chipRedCr", chipRedCr >= 4.5)
            assertTrue("${p.id} event chip amber CR=$chipAmberCr", chipAmberCr >= 4.5)

            val safetyBg = NavMaterial.safetyYellow(p)
            val safetyInk = NavMaterial.safetyInk(p)
            assertEquals(0xFFFFD34E.toInt(), safetyBg)
            assertEquals(0xFF17191C.toInt(), safetyInk)
            val signCr = contrast(safetyInk, safetyBg)
            assertTrue("${p.id} safety sign ink/yellow CR=$signCr", signCr >= 10.0)

            val serviceCr = contrast(NavMaterial.serviceAccent(p), p.m5.base)
            assertTrue("${p.id} service accent CR=$serviceCr", serviceCr >= 4.5)
        }
    }

    @Test
    fun serviceKindNeverDefaultsToFuelForZeroOrUnknown() {
        assertEquals(NavServiceKind.FACILITY, resolveServiceKind(0))
        assertEquals(NavServiceKind.FACILITY, F510sNavVectorAssets.resolveServiceKind(0))
        assertNotEquals(NavServiceKind.FUEL, resolveServiceKind(0))

        for (unknown in listOf(-1, -100, 5, 10, 99, Int.MIN_VALUE, Int.MAX_VALUE)) {
            val kind = resolveServiceKind(unknown)
            assertEquals("sapaType=$unknown should map to FACILITY", NavServiceKind.FACILITY, kind)
            assertEquals(kind, F510sNavVectorAssets.resolveServiceKind(unknown))
            assertNotEquals("sapaType=$unknown must never default to FUEL", NavServiceKind.FUEL, kind)
        }

        assertEquals(NavServiceKind.TOLL_GATE, resolveServiceKind(1))
        assertEquals(NavServiceKind.FUEL, resolveServiceKind(2))
        assertEquals(NavServiceKind.CHARGE, resolveServiceKind(3))
        assertEquals(NavServiceKind.PARKING, resolveServiceKind(4))
    }

    @Test
    fun safetyKindDegradesUnknownToGenericAndCoversCoreTypes() {
        assertEquals(NavSafetyKind.BEND, resolveSafetyKind(11))
        assertEquals(NavSafetyKind.BEND, resolveSafetyKind(12))
        assertEquals(NavSafetyKind.SERIES_BEND, resolveSafetyKind(13))
        assertEquals(NavSafetyKind.SERIES_BEND, resolveSafetyKind(14))
        assertEquals(NavSafetyKind.STEEP_SLOPE, resolveSafetyKind(15))
        assertEquals(NavSafetyKind.STEEP_SLOPE, resolveSafetyKind(16))
        assertEquals(NavSafetyKind.ROCKFALL, resolveSafetyKind(19))
        assertEquals(NavSafetyKind.ROCKFALL, resolveSafetyKind(20))
        assertEquals(NavSafetyKind.SCHOOL, resolveSafetyKind(18))
        assertEquals(NavSafetyKind.SCHOOL, resolveSafetyKind(24))
        assertEquals(NavSafetyKind.SCHOOL, resolveSafetyKind(25))
        assertEquals(NavSafetyKind.BEND, F510sNavVectorAssets.resolveSafetyKind(11))

        for (unknown in listOf(-1, 0, 1, 5, 10, 99, 999, Int.MIN_VALUE)) {
            assertEquals(
                "facilityType=$unknown should degrade to GENERIC",
                NavSafetyKind.GENERIC,
                resolveSafetyKind(unknown),
            )
            assertEquals(NavSafetyKind.GENERIC, F510sNavVectorAssets.resolveSafetyKind(unknown))
        }
    }

    @Test
    fun vectorAssetEnumsMatchFrozenContract() {
        assertEquals(
            setOf(
                "SPEED", "RED_LIGHT", "CAPTURE", "EMERGENCY", "BUS_LANE", "INTERVAL", "GENERIC",
                "PEDESTRIAN", "PARKING", "PHONE", "SEAT_BELT", "LANE_LINE", "BICYCLE_LANE", "ETC",
            ),
            NavCameraKind.entries.map { it.name }.toSet(),
        )
        assertEquals(6, NavSafetyKind.values().size)
        assertEquals(5, NavServiceKind.values().size)
        assertEquals(14, NavExtraArtwork.values().size)
    }
}
