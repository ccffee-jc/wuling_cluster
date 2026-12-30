package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavDiagnostics
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavManeuverRoad
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrailPoint
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.sdk.resolveThemeCapabilities
import org.wulingcluster.theme.L31AuroraWingRenderer.CenterDispatch

class AmapNavVectorThemeTest {
    @get:Rule val temp = TemporaryFolder()

    private fun f510sProfile() = TargetProfile(
        "F510S",
        1280,
        480,
        listOf(0, 1, 2, 4, 5),
        mapOf("turn_left" to "左", "turn_right" to "右"),
    )

    private fun buildMinimalThemeZip(id: String): ByteArray {
        val base = BuiltInPresets.f510sAmapNavVector()
        val pkg = base.copy(manifest = base.manifest.copy(id = id, builtIn = false))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("manifest.json", pkg.manifest.toJson().toString())
            put("layout.json", pkg.toLayoutJson().toString())
            put("resources.json", JSONObject().put("resources", JSONArray()).toString())
        }
        return out.toByteArray()
    }

    private fun playingMusic(): L31MusicRenderState = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            sourceEpoch = 1L,
            trackRevision = 1L,
            seq = 1L,
            title = "矢量导航巡航",
            artist = "测试歌手",
            playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
            positionMs = 10_000L,
            durationMs = 180_000L,
            positionCapturedElapsedMs = 0L,
            hasTrack = true,
            bridgeAvailable = true,
        ),
    )

    @Test
    fun builtInPresetsDefaultToVectorAndKeepAurora() {
        val all = BuiltInPresets.all()
        assertEquals(listOf(L31Constants.THEME_ID, L31Constants.AMAP_NAV_VECTOR_THEME_ID), all.map { it.manifest.id })
        assertEquals(L31Constants.AMAP_NAV_VECTOR_THEME_ID, BuiltInPresets.DEFAULT_THEME_ID)
        assertEquals("官方导航 · 矢量仪表", all.last().manifest.name)
        assertTrue(all.last().manifest.builtIn)

        val pkg = BuiltInPresets.f510sAmapNavVector()
        assertTrue(pkg.scene.problems(f510sProfile()).isEmpty())
        assertTrue(pkg.scene.ordered.none { it.type == WidgetType.VIDEO_SLOT })

        val speedNode = pkg.scene.ordered.single { it.binding == "speed_kmh" && it.type == WidgetType.TEXT }
        assertTrue(speedNode.topSafety)
        assertTrue(speedNode.y >= L31AuroraWingLogic.BODY_LOCKED_TOP_Y)
    }

    @Test
    fun themeArchiveBlocksShadowingAllBuiltInIds() {
        val blockedIds = listOf(
            L31Constants.THEME_ID,
            L31Constants.AMAP_NAV_VECTOR_THEME_ID,
            BuiltInPresets.MAP_FULLBLEED_THEME_ID,
            "preset_fake_shadow",
        )
        for (blocked in blockedIds) {
            val archive = ThemeArchive(temp.newFolder())
            val imported = archive.importZip(buildMinimalThemeZip(blocked).inputStream())
            assertNotEquals("内置主题 ID $blocked 必须被重命名防止遮蔽", blocked, imported.manifest.id)
            assertTrue(imported.manifest.id.startsWith("custom_"))
        }

        val customArchive = ThemeArchive(temp.newFolder())
        val custom = customArchive.importZip(buildMinimalThemeZip("my_custom_nav_theme").inputStream())
        assertEquals("my_custom_nav_theme", custom.manifest.id)
    }

    @Test
    fun themeCapabilitiesSelectNavAndVisualPrefs() {
        val l31 = BuiltInPresets.f510sL31AuroraWing()
        val navVec = BuiltInPresets.f510sAmapNavVector()
        val oem = BuiltInPresets.f510sOemClean()

        val cL31 = resolveThemeCapabilities(l31.manifest.id)
        assertTrue(cL31.usesL31SafetyTopBar)
        assertFalse(cL31.usesNavProtocol)
        assertTrue(cL31.supportsL31VisualPrefs)

        val cNav = resolveThemeCapabilities(navVec.manifest.id)
        assertTrue(cNav.usesL31SafetyTopBar)
        assertTrue(cNav.usesNavProtocol)
        assertTrue(cNav.supportsL31VisualPrefs)

        for (id in listOf(oem.manifest.id, null)) {
            val c = resolveThemeCapabilities(id)
            assertFalse(c.usesL31SafetyTopBar)
            assertFalse(c.usesNavProtocol)
            assertFalse(c.supportsL31VisualPrefs)
        }

        assertTrue(ThemeCanvasRenderer.isNavVectorTheme(navVec))
        assertFalse(ThemeCanvasRenderer.isNavVectorTheme(l31))
        assertFalse(ThemeCanvasRenderer.isNavVectorTheme(null))

        assertTrue(ThemeCanvasRenderer.isL31TopBarTheme(l31))
        assertTrue(ThemeCanvasRenderer.isL31TopBarTheme(navVec))
        assertFalse(ThemeCanvasRenderer.isL31TopBarTheme(oem))
        assertFalse(ThemeCanvasRenderer.isL31TopBarTheme(null))

    }

    @Test
    fun navVectorStageBoundsM5LayoutAndThreeModes() {
        // 硬裁剪舞台 [380, 104, 900, 418) + 底部 12px 呼吸带 [380, 406, 900, 418) 零侵入
        assertEquals(380f, F510sAmapNavVectorLogic.STAGE_LEFT, 0f)
        assertEquals(104f, F510sAmapNavVectorLogic.STAGE_TOP, 0f)
        assertEquals(900f, F510sAmapNavVectorLogic.STAGE_RIGHT, 0f)
        assertEquals(418f, F510sAmapNavVectorLogic.STAGE_BOTTOM, 0f)
        assertEquals(392f, F510sAmapNavVectorLogic.CONTENT_LEFT, 0f)
        assertEquals(888f, F510sAmapNavVectorLogic.CONTENT_RIGHT, 0f)
        assertEquals(406f, F510sAmapNavVectorLogic.SAFE_BOTTOM, 0f)
        assertEquals(12f, F510sAmapNavVectorLogic.BOTTOM_BREATHING_HEIGHT, 0f)
        assertEquals(392f, F510sAmapNavVectorLogic.ROAD_LEFT, 0f)
        assertEquals(888f, F510sAmapNavVectorLogic.ROAD_RIGHT, 0f)

        // M5 固定四段布局（导航头/感知带/路面/底栏）：无论有无车道数据，舞台结构恒定不跳动
        val noLanesLayout = F510sAmapNavVectorLogic.resolveNavLayout(null)
        val withLanesLayout = F510sAmapNavVectorLogic.resolveNavLayout(
            NavLaneData(enabled = true, items = listOf(NavLaneItem(0, 0, advised = true))),
        )
        assertEquals(noLanesLayout, withLanesLayout)
        assertFalse(noLanesLayout.hasLaneBanner)
        assertEquals(0, noLanesLayout.maxStreetLines)
        assertEquals(108f, noLanesLayout.tbtTop, 0f)
        assertEquals(204f, noLanesLayout.tbtBottom, 0f)
        assertEquals(210f, noLanesLayout.perceptionTop, 0f)
        assertEquals(254f, noLanesLayout.perceptionBottom, 0f)
        assertEquals(256f, noLanesLayout.roadTop, 0f)
        assertEquals(376f, noLanesLayout.roadBottom, 0f)
        assertEquals(384f, noLanesLayout.footerTop, 0f)
        assertEquals(406f, noLanesLayout.footerBottom, 0f)
        assertTrue(noLanesLayout.tbtTop > F510sAmapNavVectorLogic.STAGE_TOP)
        assertTrue(noLanesLayout.footerBottom <= F510sAmapNavVectorLogic.SAFE_BOTTOM)

        // 45 盏安全顶栏槽位全部严格位于导航舞台上方
        assertEquals(45, F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS.size)
        assertTrue(F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS.all { it.y + it.height <= L31Constants.NAV_STAGE_TOP })

        // 三态快照识别与 null 兜底
        assertEquals(NavMode.STANDBY, F510sAmapNavVectorLogic.effectiveMode(null))
        assertEquals(NavMode.STANDBY, F510sAmapNavVectorLogic.effectiveMode(ClusterNavSnapshot(mode = NavMode.STANDBY)))
        assertEquals(NavMode.CRUISE, F510sAmapNavVectorLogic.effectiveMode(ClusterNavSnapshot(mode = NavMode.CRUISE)))
        assertEquals(NavMode.NAVIGATING, F510sAmapNavVectorLogic.effectiveMode(ClusterNavSnapshot(mode = NavMode.NAVIGATING)))

        // 中央区域始终使用当前所选主题的渲染器。
        for (stage in L31StageMode.values()) {
            assertEquals(
                CenterDispatch.NAV_VECTOR,
                L31AuroraWingRenderer.resolveCenterDispatch(
                    isNavVectorMode = true,
                    stageMode = stage,
                ),
            )
            assertNotEquals(
                CenterDispatch.NAV_VECTOR,
                L31AuroraWingRenderer.resolveCenterDispatch(
                    isNavVectorMode = false,
                    stageMode = stage,
                ),
            )
        }

        val normal = StandardVehicleState()
        val fault = normal.copy(activeLamps = listOf("vehicle_fault"))
        val media = playingMusic()
        val autoPrefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.AUTO)

        val navMusicStage = L31AuroraWingLogic.resolveStageMode(normal, autoPrefs, hasNavigation = true, music = media)
        assertEquals(L31StageMode.S3, navMusicStage)
        assertEquals(L31RightBayMode.MUSIC, L31AuroraWingLogic.resolveRightBayMode(navMusicStage, autoPrefs, media))

        val navNoMusicStage = L31AuroraWingLogic.resolveStageMode(normal, autoPrefs, hasNavigation = true, music = null)
        assertEquals(L31StageMode.S4, navNoMusicStage)
        assertEquals(L31RightBayMode.TPMS, L31AuroraWingLogic.resolveRightBayMode(navNoMusicStage, autoPrefs, null))

        val navAlertStage = L31AuroraWingLogic.resolveStageMode(fault, autoPrefs, hasNavigation = true, music = media)
        assertEquals(L31StageMode.S5_NAV, navAlertStage)
        assertEquals(L31RightBayMode.ALERT_S5, L31AuroraWingLogic.resolveRightBayMode(navAlertStage, autoPrefs, media))

        val inspectPrefs = autoPrefs.copy(inspectAll45Lamps = true)
        assertEquals(L31StageMode.S6, L31AuroraWingLogic.resolveStageMode(fault, inspectPrefs, hasNavigation = true, music = media))
        assertEquals(L31TopBarMode.INSPECT_45, L31AuroraWingLogic.resolveTopBarMode(fault, inspectPrefs))
    }

    @Test
    fun nextTurnGatingAndSingleSourceTurnGlyphWhitelistWorkCorrectly() {
        // 1. NavTurnGlyph 冻结 22 值（前 14 值顺序不变 + 尾部 8 值精确匹配）
        val allGlyphs = NavTurnGlyph.values()
        assertEquals(22, allGlyphs.size)
        assertEquals(NavTurnGlyph.DESTINATION, allGlyphs[13])
        assertEquals(
            listOf(
                NavTurnGlyph.TOLL_STATION,
                NavTurnGlyph.TUNNEL,
                NavTurnGlyph.MAIN_ROAD,
                NavTurnGlyph.SIDE_ROAD,
                NavTurnGlyph.EXIT_LEFT,
                NavTurnGlyph.MERGE,
                NavTurnGlyph.WAYPOINT,
                NavTurnGlyph.PARKING,
            ),
            allGlyphs.drop(14),
        )

        // 2. resolveKnownTurnGlyphById 为全仓唯一真源，与 F510sNavVisualGeometry.knownGlyph 100% 一致
        val probeIds = listOf(-1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 65, 66, 999)
        for (id in probeIds) {
            assertEquals(
                "id=$id 必须复用唯一转向解析真源",
                F510sAmapNavVectorLogic.resolveKnownTurnGlyphById(id),
                F510sNavVisualGeometry.knownGlyph(id),
            )
            assertEquals(
                F510sAmapNavVectorLogic.resolveKnownTurnGlyphById(id),
                resolveKnownTurnGlyphById(id),
            )
        }
        assertEquals(NavTurnGlyph.WAYPOINT, resolveKnownTurnGlyphById(10))
        assertEquals(NavTurnGlyph.TOLL_STATION, resolveKnownTurnGlyphById(14))
        assertEquals(NavTurnGlyph.TUNNEL, resolveKnownTurnGlyphById(16))
        assertEquals(NavTurnGlyph.ROUNDABOUT, resolveKnownTurnGlyphById(17))
        assertEquals(NavTurnGlyph.ROUNDABOUT, resolveKnownTurnGlyphById(18))
        assertNull(resolveKnownTurnGlyphById(999))
        assertEquals(NavTurnGlyph.STRAIGHT, resolveTurnGlyphById(999))

        // 3. “随后”门控：segRemainDis in 1..500 && nextSegRemainDis in 1..300 且下一动作可信
        assertEquals(
            NavTurnGlyph.LEFT,
            F510sAmapNavVectorLogic.resolveNextTurnGlyph(
                NavGuideData(segRemainDis = 500, nextSegRemainDis = 300, nextNextTurnIcon = 2),
            ),
        )
        assertEquals(
            NavTurnGlyph.RIGHT,
            F510sAmapNavVectorLogic.resolveNextTurnGlyph(
                NavGuideData(segRemainDis = 1, nextSegRemainDis = 1, nextNextTurnIcon = 3),
            ),
        )
        assertNull(
            F510sAmapNavVectorLogic.resolveNextTurnGlyph(
                NavGuideData(segRemainDis = 501, nextSegRemainDis = 200, nextNextTurnIcon = 2),
            ),
        )
        assertNull(
            F510sAmapNavVectorLogic.resolveNextTurnGlyph(
                NavGuideData(segRemainDis = 200, nextSegRemainDis = 301, nextNextTurnIcon = 2),
            ),
        )
        assertNull(
            F510sAmapNavVectorLogic.resolveNextTurnGlyph(
                NavGuideData(segRemainDis = 0, nextSegRemainDis = 120, nextNextTurnIcon = 2),
            ),
        )
        assertNull(
            F510sAmapNavVectorLogic.resolveNextTurnGlyph(
                NavGuideData(segRemainDis = 200, nextSegRemainDis = 0, nextNextTurnIcon = 2),
            ),
        )
        assertNull(
            F510sAmapNavVectorLogic.resolveNextTurnGlyph(
                NavGuideData(segRemainDis = 200, nextSegRemainDis = 150, nextNextTurnIcon = 999, nextNextRoadName = "未知路"),
            ),
        )
        assertNull(F510sAmapNavVectorLogic.resolveNextTurnGlyph(null))
    }

    @Test
    fun maneuverVectorClippingTrailTmcLightsAndFormattingBehaveSafely() {
        val longPts = IntArray(161) { idx -> if (idx % 2 == 0) idx * 2 else idx * 3 }
        val vector = NavManeuverVectorData(
            iconId = 2,
            aroundNum = 0,
            roads = listOf(
                NavManeuverRoad(roadType = 1, roadUsage = 1, vectorPoints = longPts),
                NavManeuverRoad(roadType = 0, roadUsage = 0, vectorPoints = intArrayOf(0, 50, 100, 50)),
            ),
            contentHash = 42,
            routeEpoch = 7L,
        )
        val normalized = F510sAmapNavVectorLogic.normalizeManeuverVector(vector)
        assertNotNull(normalized)
        assertEquals(2, normalized!!.roads.size)
        assertTrue(normalized.roads[0].isMain)
        assertFalse(normalized.roads[1].isMain)
        assertEquals(F510sAmapNavVectorLogic.MAX_MANEUVER_POINTS_PER_ROAD, normalized.roads[0].pointCount)
        assertTrue(normalized.roads[0].coords.all { it in 0f..1f })

        val degenerate = NavManeuverVectorData(
            roads = listOf(NavManeuverRoad(vectorPoints = intArrayOf(10, 10, 10, 10))),
        )
        assertNull(F510sAmapNavVectorLogic.normalizeManeuverVector(degenerate))

        val outX = FloatArray(F510sAmapNavVectorLogic.MAX_TRAIL_POINTS)
        val outY = FloatArray(F510sAmapNavVectorLogic.MAX_TRAIL_POINTS)
        val northLoc = NavLocationData(
            valid = true,
            lat = 31.0,
            lon = 121.0,
            bearingDeg = 0f,
            trail = listOf(
                NavTrailPoint(lat = 30.9995, lon = 121.0),
                NavTrailPoint(lat = 31.0005, lon = 121.0005),
                NavTrailPoint(lat = Double.NaN, lon = 121.0),
                NavTrailPoint(lat = 32.0, lon = 121.0),
            ),
        )
        val nNorth = F510sAmapNavVectorLogic.projectTrailHeadUp(northLoc, outX, outY)
        assertEquals(2, nNorth)
        assertTrue(outY[0] > 0f)
        assertTrue(outX[1] > 0f && outY[1] < 0f)

        val eastLoc = northLoc.copy(
            bearingDeg = 90f,
            trail = listOf(NavTrailPoint(lat = 31.0, lon = 121.0005)),
        )
        val nEast = F510sAmapNavVectorLogic.projectTrailHeadUp(eastLoc, outX, outY)
        assertEquals(1, nEast)
        assertTrue(outY[0] < 0f)

        val tmcPct = NavTmcData(
            enabled = true,
            totalDistance = 1000,
            remainDistance = 400,
            items = listOf(NavTmcItem(1, 0, 50f), NavTmcItem(2, 0, 30f), NavTmcItem(3, 0, 20f)),
        )
        val segsPct = F510sAmapNavVectorLogic.computeTmcSegments(tmcPct)
        assertEquals(3, segsPct.size)
        assertEquals(0f, segsPct.first().startFrac, 0.001f)
        assertEquals(1f, segsPct.last().endFrac, 0.001f)
        assertEquals(0.6f, F510sAmapNavVectorLogic.computeTmcProgressFrac(tmcPct)!!, 0.001f)

        val tmcDist = NavTmcData(
            enabled = true,
            totalDistance = 0,
            items = listOf(NavTmcItem(1, 200, 0f), NavTmcItem(4, 800, 0f)),
        )
        val segsDist = F510sAmapNavVectorLogic.computeTmcSegments(tmcDist)
        assertEquals(2, segsDist.size)
        assertEquals(0.2f, segsDist[0].endFrac, 0.001f)
        assertNull(F510sAmapNavVectorLogic.computeTmcProgressFrac(tmcDist))

        val activeLight = ClusterNavSnapshot(
            trafficLight = NavTrafficLightData(redCountDownSec = 15, anchorElapsedMs = 1_000L, expiresAtElapsedMs = 20_000L),
        )
        assertEquals(10, F510sAmapNavVectorLogic.resolveVisibleTrafficLightSec(activeLight, 6_000L))
        assertTrue(F510sAmapNavVectorLogic.isTrafficLightRed(activeLight))
        assertEquals(0, F510sAmapNavVectorLogic.resolveVisibleTrafficLightSec(activeLight, 16_500L))
        assertEquals(0, F510sAmapNavVectorLogic.resolveVisibleTrafficLightSec(activeLight, 21_000L))

        assertEquals("本地演示", F510sAmapNavVectorLogic.resolveModeChipText(ClusterNavSnapshot(isDemo = true)))
        assertEquals("模拟导航", F510sAmapNavVectorLogic.resolveModeChipText(ClusterNavSnapshot(isSimulation = true)))
        assertEquals("", F510sAmapNavVectorLogic.resolveModeChipText(ClusterNavSnapshot()))
        assertEquals("READY", F510sAmapNavVectorLogic.resolveConnectionBadgeText(NavDiagnostics(connectionState = NavConnectionState.READY).connectionState))
        assertEquals("BACKOFF", F510sAmapNavVectorLogic.resolveConnectionBadgeText(NavConnectionState.BACKOFF))
        assertEquals("350" to "m", F510sAmapNavVectorLogic.formatDistance(350))
        assertEquals("2.5" to "km", F510sAmapNavVectorLogic.formatDistance(2500))
        assertEquals("12" to "km", F510sAmapNavVectorLogic.formatDistance(12_300))
        assertEquals("12分", F510sAmapNavVectorLogic.formatRemainTime(700))
        assertEquals("1时5分", F510sAmapNavVectorLogic.formatRemainTime(3900))
        assertEquals(NavTurnGlyph.ROUNDABOUT, F510sAmapNavVectorLogic.resolveTurnGlyph(NavGuideData(roundAboutNum = 2)))
        assertEquals(NavTurnGlyph.EXIT_RIGHT, F510sAmapNavVectorLogic.resolveTurnGlyph(NavGuideData(exitNameInfo = "12B")))
        assertEquals(LaneArrowMask(straight = true, left = true), F510sAmapNavVectorLogic.resolveLaneArrowMask(2))
        assertEquals("公交抓拍", F510sAmapNavVectorLogic.resolveCameraLabel(4))
        assertEquals("应急车道", F510sAmapNavVectorLogic.resolveCameraLabel(5))
        assertEquals("区间测速", F510sAmapNavVectorLogic.resolveCameraLabel(7))
        assertEquals("区间测速起点", F510sAmapNavVectorLogic.resolveCameraLabel(8))
        assertEquals("区间测速终点", F510sAmapNavVectorLogic.resolveCameraLabel(9))
    }

    @Test
    fun laneArrowMaskCoversOfficialEnumAndRejectsEmptyOrUnknownWithoutStraightFallback() {
        val expected = mapOf(
            0 to LaneArrowMask(straight = true),
            1 to LaneArrowMask(left = true),
            2 to LaneArrowMask(straight = true, left = true),
            3 to LaneArrowMask(right = true),
            4 to LaneArrowMask(straight = true, right = true),
            5 to LaneArrowMask(uTurnLeft = true),
            6 to LaneArrowMask(left = true, right = true),
            7 to LaneArrowMask(straight = true, left = true, right = true),
            8 to LaneArrowMask(uTurnRight = true),
            9 to LaneArrowMask(straight = true, uTurnLeft = true),
            10 to LaneArrowMask(straight = true, uTurnRight = true),
            11 to LaneArrowMask(left = true, uTurnLeft = true),
            12 to LaneArrowMask(right = true, uTurnRight = true),
            13 to LaneArrowMask(straight = true),
            14 to LaneArrowMask(left = true, uTurnLeft = true),
            16 to LaneArrowMask(straight = true, left = true, uTurnLeft = true),
            17 to LaneArrowMask(right = true, uTurnLeft = true),
            18 to LaneArrowMask(left = true, right = true, uTurnLeft = true),
            19 to LaneArrowMask(straight = true, right = true, uTurnLeft = true),
            20 to LaneArrowMask(left = true, uTurnRight = true),
        )
        assertEquals(20, expected.size)
        for ((icon, mask) in expected) {
            assertTrue("icon=$icon 必须为已知方向图标", isKnownLaneIcon(icon))
            assertEquals("icon=$icon 箭头掩码不匹配", mask, F510sAmapNavVectorLogic.resolveLaneArrowMask(icon))
        }

        val empty = LaneArrowMask(false, false, false, false, false)
        for (unknown in listOf(-1, -100, 15, 21, 22, 23, 24, 25, 26, 65, 66, 255, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertFalse("unknown=$unknown 不可判定为已知方向图标", isKnownLaneIcon(unknown))
            assertEquals("unknown=$unknown 必须返回全 false 绝不伪造直行", empty, F510sAmapNavVectorLogic.resolveLaneArrowMask(unknown))
        }
    }

    @Test
    fun maneuverTurnAndLaneIconEnumsStayStrictlyIsolated() {
        assertEquals(NavTurnGlyph.LEFT, F510sAmapNavVectorLogic.resolveTurnGlyphById(2))
        assertEquals(LaneArrowMask(straight = true, left = true), F510sAmapNavVectorLogic.resolveLaneArrowMask(2))

        assertEquals(NavTurnGlyph.U_TURN_LEFT, F510sAmapNavVectorLogic.resolveTurnGlyphById(8))
        assertEquals(LaneArrowMask(uTurnRight = true), F510sAmapNavVectorLogic.resolveLaneArrowMask(8))

        assertEquals(NavTurnGlyph.DESTINATION, F510sAmapNavVectorLogic.resolveTurnGlyphById(15))
        assertEquals(LaneArrowMask(), F510sAmapNavVectorLogic.resolveLaneArrowMask(15))

        assertEquals(NavTurnGlyph.TUNNEL, F510sAmapNavVectorLogic.resolveTurnGlyphById(16))
        assertEquals(LaneArrowMask(straight = true, left = true, uTurnLeft = true), F510sAmapNavVectorLogic.resolveLaneArrowMask(16))

        assertEquals(NavTurnGlyph.KEEP_LEFT, F510sAmapNavVectorLogic.resolveTurnGlyphById(65))
        assertEquals(NavTurnGlyph.KEEP_RIGHT, F510sAmapNavVectorLogic.resolveTurnGlyphById(66))
        assertEquals(LaneArrowMask(), F510sAmapNavVectorLogic.resolveLaneArrowMask(65))
        assertEquals(LaneArrowMask(), F510sAmapNavVectorLogic.resolveLaneArrowMask(66))
    }

    @Test
    fun isNavRoadAnimationActiveEnforcesThemeModeGearAndSpeedRules() {
        val navTheme = BuiltInPresets.f510sAmapNavVector()
        val l31Theme = BuiltInPresets.f510sL31AuroraWing()
        val navSnap = ClusterNavSnapshot(mode = NavMode.NAVIGATING)
        val cruiseSnap = ClusterNavSnapshot(mode = NavMode.CRUISE)
        val standbySnap = ClusterNavSnapshot(mode = NavMode.STANDBY)
        val driveMoving = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 48)

        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, driveMoving, navSnap))
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, driveMoving, cruiseSnap))

        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, driveMoving, standbySnap))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(l31Theme, driveMoving, navSnap))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(null, driveMoving, navSnap))

        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, StandardVehicleState(gear = "P", gearValid = true, speedKmh = 48), navSnap))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, StandardVehicleState(gear = "R", gearValid = true, speedKmh = 12), navSnap))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, StandardVehicleState(gear = "N", gearValid = true, speedKmh = 30), navSnap))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, StandardVehicleState(gear = "D", gearValid = true, speedKmh = 0), navSnap))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, StandardVehicleState(gear = "?", gearValid = false, speedKmh = 48), navSnap))

        val simSnap = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            isSimulation = true,
            location = NavLocationData(valid = true, speedKmh = 36f),
        )
        val driveStopped = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 0)
        val parked = StandardVehicleState(gear = "P", gearValid = true, speedKmh = 0)
        val reverse = StandardVehicleState(gear = "R", gearValid = true, speedKmh = 0)
        val neutralGear = StandardVehicleState(gear = "N", gearValid = true, speedKmh = 0)
        val invalidGear = StandardVehicleState(gear = "?", gearValid = false, speedKmh = 0)

        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, driveStopped, simSnap, allowSimSpeed = false))
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, driveStopped, simSnap, allowSimSpeed = true))
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, invalidGear, simSnap, allowSimSpeed = true))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, simSnap, allowSimSpeed = true))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, reverse, simSnap, allowSimSpeed = true))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, neutralGear, simSnap, allowSimSpeed = true))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, driveStopped, simSnap.copy(mode = NavMode.STANDBY), allowSimSpeed = true))
    }

    @Test
    fun offlineFallbackAndLiveVehicleSpeedResolutionMatchContract() {
        val navTheme = BuiltInPresets.f510sAmapNavVector()
        val parked = StandardVehicleState(gear = "P", gearValid = true, speedKmh = 0)
        val driveStopped = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 0)
        val drive68 = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 68)
        val invalidGear = StandardVehicleState(gear = "?", gearValid = false, speedKmh = 0)

        val navWithGps = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            location = NavLocationData(valid = true, speedKmh = 47f),
        )
        val navNoGps = ClusterNavSnapshot(mode = NavMode.NAVIGATING)
        val navZeroGps = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            location = NavLocationData(valid = true, speedKmh = 0f),
        )
        val navNanGps = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            location = NavLocationData(valid = true, speedKmh = Float.NaN),
        )
        val cruiseWithGps = ClusterNavSnapshot(
            mode = NavMode.CRUISE,
            location = NavLocationData(valid = true, speedKmh = 47f),
        )
        val cruiseNoGps = ClusterNavSnapshot(mode = NavMode.CRUISE)
        val standbyWithGps = ClusterNavSnapshot(
            mode = NavMode.STANDBY,
            location = NavLocationData(valid = true, speedKmh = 47f),
        )

        // 1. allowOfflineFallback = true（未连实车仪表台架/离线预览）
        assertEquals(47f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navWithGps, parked, allowOfflineFallback = true), 0f)
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, navWithGps, allowOfflineFallback = true))

        assertEquals(
            NavRoadMotionController.OFFLINE_NAV_FALLBACK_SPEED_KMH,
            NavRoadMotionController.resolveAuthoritativeSpeedKmh(navNoGps, parked, allowOfflineFallback = true),
            0f,
        )
        assertEquals(36f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navZeroGps, parked, allowOfflineFallback = true), 0f)
        assertEquals(36f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navNanGps, parked, allowOfflineFallback = true), 0f)
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, navNoGps, allowOfflineFallback = true))

        assertEquals(47f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(cruiseWithGps, parked, allowOfflineFallback = true), 0f)
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, cruiseWithGps, allowOfflineFallback = true))

        assertEquals(0f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(cruiseNoGps, parked, allowOfflineFallback = true), 0f)
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, cruiseNoGps, allowOfflineFallback = true))

        assertEquals(0f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(standbyWithGps, parked, allowOfflineFallback = true), 0f)
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, standbyWithGps, allowOfflineFallback = true))

        // D 档真车速优先于 GPS 速度
        assertEquals(68f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navWithGps, drive68, allowOfflineFallback = true), 0f)
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, drive68, navWithGps, allowOfflineFallback = true))

        // 2. allowOfflineFallback = false（实车连仪表正式模式：严守静止零空转与 gearValid 门禁）
        assertEquals(0f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navWithGps, driveStopped, allowOfflineFallback = false), 0f)
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, driveStopped, navWithGps, allowOfflineFallback = false))

        assertEquals(0f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navWithGps, parked, allowOfflineFallback = false), 0f)
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, navWithGps, allowOfflineFallback = false))

        assertEquals(0f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navWithGps, invalidGear, allowOfflineFallback = false), 0f)
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, invalidGear, navWithGps, allowOfflineFallback = false))

        assertEquals(68f, NavRoadMotionController.resolveAuthoritativeSpeedKmh(navWithGps, drive68, allowOfflineFallback = false), 0f)
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, drive68, navWithGps, allowOfflineFallback = false))
    }

    @Test
    fun offlineNavMotionControllerAdvancesPhaseMonotonicallyAcrossTenFrames() {
        val navSnap = ClusterNavSnapshot(
            sourceEpoch = 1L,
            routeEpoch = 2L,
            mode = NavMode.NAVIGATING,
        )
        val parked = StandardVehicleState(gear = "P", gearValid = true, speedKmh = 0)
        val controller = NavRoadMotionController()

        controller.update(
            snap = navSnap,
            mode = NavMode.NAVIGATING,
            guidance = null,
            nowElapsedMs = 1_000L,
            vehicleState = parked,
            navRoadAdvance = true,
            navRoadFrozenPhase = null,
            navRoadResetToken = 0L,
            allowNavRoadSimSpeed = false,
            allowNavRoadOfflineFallback = true,
        )
        var prevPhase = controller.motion.phase
        assertEquals(0f, prevPhase, 0f)

        for (frame in 1..10) {
            val nowMs = 1_000L + frame * 50L
            val motion = controller.update(
                snap = navSnap,
                mode = NavMode.NAVIGATING,
                guidance = null,
                nowElapsedMs = nowMs,
                vehicleState = parked,
                navRoadAdvance = true,
                navRoadFrozenPhase = null,
                navRoadResetToken = 0L,
                allowNavRoadSimSpeed = false,
                allowNavRoadOfflineFallback = true,
            )
            assertEquals("第 $frame 帧离线导航必须处于 RUNNING", NavRoadMotionMode.RUNNING, motion.mode)
            assertEquals(NavRoadMotionController.OFFLINE_NAV_FALLBACK_SPEED_KMH, motion.smoothedSpeedKmh, 0f)
            assertTrue("第 $frame 帧 phase 必须严格单调前进 ($prevPhase -> ${motion.phase})", motion.phase > prevPhase)
            prevPhase = motion.phase
        }

        // 切回实车模式后，P 档静止必须立即停止推进并保持最后相位
        val stopped = controller.update(
            snap = navSnap,
            mode = NavMode.NAVIGATING,
            guidance = null,
            nowElapsedMs = 1_550L,
            vehicleState = parked,
            navRoadAdvance = true,
            navRoadFrozenPhase = null,
            navRoadResetToken = 0L,
            allowNavRoadSimSpeed = false,
            allowNavRoadOfflineFallback = false,
        )
        assertEquals(NavRoadMotionMode.STOPPED, stopped.mode)
        assertEquals(0f, stopped.smoothedSpeedKmh, 0f)
        assertEquals(prevPhase, stopped.phase, 0f)
    }

    @Test
    fun specialLaneInkFitsBetweenBothRailsOnEveryCoveredRow() {
        val road = NavRoadGeometry()
        val placement = SpecialBadgePlacement()
        fun check(slot: Int, width: Float, height: Float, compact: Boolean = false) {
            val count = road.laneCount
            val case = "lane=${slot + 1}/$count ink=${width}x$height compact=$compact"
            assertTrue(case, placement.fit(road, slot, count, width, height, compact))
            val available = road.laneWidthAtY(F510sNavRoadCanvas.SPECIAL_BADGE_TOP_Y, count) - 5f
            val expectedScaleX = minOf(1f, available / width)
            val expectedCenterX = road.projectXAtY((2f * slot + 1f) / count - 1f, F510sNavRoadCanvas.SPECIAL_BADGE_CENTER_Y)
            assertEquals(case, expectedCenterX, placement.centerX, 0.001f)
            assertEquals(case, 267f, placement.centerY, 0f)
            assertEquals(case, expectedScaleX, placement.scaleX, 0.0001f)
            assertEquals(case, 1f, placement.scaleY, 0f)

            val drawnWidth = width * placement.scaleX
            assertTrue(case, drawnWidth > 0f && drawnWidth <= available + 1e-4f)
            assertTrue(case, placement.centerY + height * 0.5f <= F510sNavRoadCanvas.ARROW_TOP_Y - 6f)

            // 校验缩窄后的字墨在 y=260 顶沿严格落在特种车道左右内轨之间
            val u0 = -1f + 2f * slot / count
            val u1 = -1f + 2f * (slot + 1) / count
            val topHalfLine = (1.3f + 0.5f * (260f - 256f) / 120f) / 2f
            val leftRail = road.projectXAtY(u0, 260f) + 2.2f + topHalfLine
            val rightRail = road.projectXAtY(u1, 260f) - 1.4f - topHalfLine
            assertTrue("$case width=$drawnWidth > railSpan=${rightRail - leftRail}", drawnWidth <= rightRail - leftRail)
        }

        for (count in listOf(4, 8, 16)) {
            road.sample(392f, 256f, 888f, 376f, NavCarPose.NOSE_Y, 0f, count)
            for (slot in 0 until count) {
                check(slot, 18f, 11f, compact = false)
                check(slot, 24f, 12f, compact = false)
                // 超宽时仅横向收窄 scaleX < 1，绝不静默丢失短标
                check(slot, 48f, 14f, compact = true)
                if (count >= 8) assertTrue(placement.scaleX < 1f)
            }
        }
        assertEquals(6, F510sNavRoadCanvas.SPECIAL_LANE_TYPE_COUNT)
        val expectedSpecialLabels = mapOf(
            1 to "公交",
            2 to "潮汐",
            3 to "可变",
            4 to "多乘",
            5 to "专用",
            6 to "ETC",
        )
        for ((laneType, expectedLabel) in expectedSpecialLabels) {
            assertEquals("specialLaneLabel($laneType)", expectedLabel, F510sNavRoadCanvas.specialLaneLabel(laneType))
            assertEquals("resolveLaneTypeTag($laneType)", expectedLabel, F510sAmapNavVectorLogic.resolveLaneTypeTag(laneType))
        }
        for (invalidType in listOf(-1, 0, 7, 99)) {
            assertNull("specialLaneLabel($invalidType)", F510sNavRoadCanvas.specialLaneLabel(invalidType))
            assertEquals("resolveLaneTypeTag($invalidType)", "", F510sAmapNavVectorLogic.resolveLaneTypeTag(invalidType))
        }
    }

    @Test
    fun specialLaneBadgeRejectsInvalidInkAndLaneIndicesInBothModes() {
        val road = NavRoadGeometry()
        road.sample(392f, 256f, 888f, 376f, 319f, 0f, 16)
        val placement = SpecialBadgePlacement()
        for (compact in listOf(false, true)) {
            for (invalid in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
                assertFalse(placement.fit(road, 1, 16, invalid, 11f, compact))
                assertFalse(placement.fit(road, 1, 16, 18f, invalid, compact))
            }
            assertFalse(placement.fit(road, -1, 16, 18f, 11f, compact))
            assertFalse(placement.fit(road, 16, 16, 18f, 11f, compact))
            assertFalse(placement.fit(road, 0, 0, 18f, 11f, compact))
            assertFalse(placement.fit(road, 0, 17, 18f, 11f, compact))
        }
    }

    @Test
    fun rollingDashPerspectiveExpandsSmoothlyFromHorizonToNose() {
        assertEquals(256f, dashScreenY(0f), 0f)
        assertEquals(294.4f, dashScreenY(0.5f), 0.001f)
        assertEquals(376f, dashScreenY(1f), 0f)
        assertEquals(0.36f, dashHalfWidth(0f), 0f)
        assertEquals(1.31f, dashHalfWidth(1f), 0.001f)
        var last = 0f
        for (i in 0..6) {
            val q = i / 7f
            val length = dashScreenY(q + 0.073f) - dashScreenY(q)
            assertTrue(length > last)
            last = length
        }
    }

    @Test
    fun unifiedCarPoseAndFrozenPhaseControllerBehaveDeterministically() {
        // 1. M5 三态统一车模居中锚点 cx=640, groundY=367, 50×56, noseY=311
        assertEquals(640f, NavCarPose.CX, 0f)
        assertEquals(367f, NavCarPose.GROUND_Y, 0f)
        assertEquals(50f, NavCarPose.WIDTH, 0f)
        assertEquals(56f, NavCarPose.HEIGHT, 0f)
        assertEquals(311f, NavCarPose.NOSE_Y, 0f)

        // M5 固定等腰梯形道路：无论传入何种 bend，中线恒为 640，零弯折漂移
        val road = NavRoadGeometry()
        road.sample(
            left = F510sAmapNavVectorLogic.ROAD_LEFT,
            top = F510sAmapNavVectorLogic.ROAD_TOP,
            right = F510sAmapNavVectorLogic.ROAD_RIGHT,
            bottom = F510sAmapNavVectorLogic.ROAD_BOTTOM,
            noseY = NavCarPose.NOSE_Y,
            bend = 1f,
            laneCount = 8,
        )
        assertEquals(0f, road.bend, 0f)
        assertEquals(NavCarPose.CX, road.centerAtY(270f), 1e-4f)
        assertEquals(NavCarPose.CX, road.centerAtY(NavCarPose.NOSE_Y), 1e-4f)
        assertEquals(NavCarPose.CX, road.centerAtY(NavCarPose.GROUND_Y), 1e-4f)

        // 2. navRoadFrozenPhase 确定性与重置语义
        val leftGuide = NavGuideData(turnIcon = 2, nextRoadProgressPercent = 50)
        val leftVisual = F510sNavVisualGeometry.resolveVisualGuidance(leftGuide, null)
        assertEquals(0f, F510sNavVisualGeometry.targetBendFor(leftVisual.glyph, 50), 0f)
        val snap = ClusterNavSnapshot(
            sourceEpoch = 1L,
            routeEpoch = 10L,
            visibleVersion = 1L,
            mode = NavMode.NAVIGATING,
            guide = leftGuide,
        )
        val driveState = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 60)

        val controller = NavRoadMotionController()
        controller.update(snap, NavMode.NAVIGATING, leftVisual, 1000L, driveState, navRoadAdvance = true, navRoadFrozenPhase = null, navRoadResetToken = 0L)
        controller.update(snap.copy(visibleVersion = 2L), NavMode.NAVIGATING, leftVisual, 1100L, driveState, navRoadAdvance = true, navRoadFrozenPhase = null, navRoadResetToken = 0L)
        val phaseAfterRun = controller.motion.phase
        assertTrue("visibleVersion 变更绝不应重置滚动相位", phaseAfterRun > 0f)

        controller.update(snap.copy(visibleVersion = 3L), NavMode.NAVIGATING, leftVisual, 1150L, driveState, navRoadAdvance = false, navRoadFrozenPhase = null, navRoadResetToken = 0L)
        assertEquals(phaseAfterRun, controller.motion.phase, 0f)

        val frozenA = controller.update(snap, NavMode.NAVIGATING, leftVisual, 2000L, driveState, navRoadAdvance = true, navRoadFrozenPhase = 0.375f, navRoadResetToken = 0L)
        assertEquals(NavRoadMotionMode.FROZEN_PREVIEW, frozenA.mode)
        assertEquals(0.375f, frozenA.phase, 1e-6f)
        assertEquals(0f, frozenA.bend, 1e-6f)
        assertEquals(0, frozenA.uTurnSide)
        assertEquals(0f, frozenA.uTurnAmount, 0f)

        val frozenB = controller.update(snap, NavMode.NAVIGATING, leftVisual, 9999L, StandardVehicleState(gear = "P"), navRoadAdvance = false, navRoadFrozenPhase = 0.375f, navRoadResetToken = 0L)
        assertEquals(frozenA.phase, frozenB.phase, 0f)
        assertEquals(frozenA.bend, frozenB.bend, 0f)
        assertEquals(frozenA.uTurnSide, frozenB.uTurnSide)

        controller.update(snap, NavMode.NAVIGATING, leftVisual, 3000L, driveState, navRoadAdvance = true, navRoadFrozenPhase = null, navRoadResetToken = 0L)
        controller.update(snap, NavMode.NAVIGATING, leftVisual, 3100L, driveState, navRoadAdvance = true, navRoadFrozenPhase = null, navRoadResetToken = 0L)
        assertTrue(controller.motion.phase > 0f)
        controller.update(snap.copy(routeEpoch = 11L), NavMode.NAVIGATING, leftVisual, 3200L, driveState, navRoadAdvance = true, navRoadFrozenPhase = null, navRoadResetToken = 0L)
        assertEquals("routeEpoch 变更必须先重置 phase 至 0", 0f, controller.motion.phase, 0f)

        controller.update(snap.copy(routeEpoch = 11L), NavMode.NAVIGATING, leftVisual, 3300L, driveState, navRoadAdvance = true, navRoadFrozenPhase = null, navRoadResetToken = 0L)
        assertTrue(controller.motion.phase > 0f)
        controller.update(snap.copy(routeEpoch = 11L), NavMode.NAVIGATING, leftVisual, 3400L, driveState, navRoadAdvance = true, navRoadFrozenPhase = null, navRoadResetToken = 1L)
        assertEquals("navRoadResetToken 变更必须先重置 phase 至 0", 0f, controller.motion.phase, 0f)
    }

    @Test
    fun sharedHardCornerVectorMasterProducesCleanSymmetricContoursWithoutArtifacts() {
        val points = FloatArray(NavLaneGeometry.MAX_TEMPLATE_VERTICES * 2)
        val sizes = IntArray(NavLaneGeometry.MAX_TEMPLATE_CONTOURS)
        val tips = IntArray(NavLaneGeometry.MAX_TEMPLATE_VERTICES)
        val laneGeo = NavLaneGeometry()

        // 1. 全量 20 个有效协议方向图标（0..14, 16..20）× 4 细节档：轮廓数严格等于方向分支数、坐标有限且非退化
        val validLaneIcons = (0..14).toList() + (16..20).toList()
        for (icon in validLaneIcons) {
            val mask = F510sAmapNavVectorLogic.resolveLaneArrowMask(icon)
            val expectedContours = listOf(
                mask.straight,
                mask.left,
                mask.right,
                mask.uTurnLeft,
                mask.uTurnRight,
            ).count { it }
            for (level in 0..3) {
                val contours = F510sNavVectorAssets.buildLaneVertices(icon, level, 36f, 0f, points, sizes, tips)
                assertEquals("icon=$icon level=$level contours", expectedContours, contours)
                var totalVerts = 0
                for (c in 0 until contours) {
                    assertTrue("icon=$icon level=$level contour=$c verts>=7", sizes[c] >= 7)
                    totalVerts += sizes[c]
                }
                for (k in 0 until totalVerts * 2) {
                    assertTrue("icon=$icon level=$level finite coord", points[k].isFinite())
                }
                val tpl = laneGeo.templateFor(icon, LaneArrowDetail.values()[level])
                assertEquals("icon=$icon level=$level template verts", totalVerts, tpl.totalVertices)
            }
        }

        // 2. 空枚举（15, 21..25）及非法参数安全返回 0，不抛异常、不伪造直行
        for (emptyOrInvalid in listOf(-1, 15, 21, 22, 23, 24, 25, 26)) {
            assertEquals("icon=$emptyOrInvalid", 0, F510sNavVectorAssets.buildLaneVertices(emptyOrInvalid, 0, 36f, 0f, points, sizes, tips))
        }
        assertEquals(0, F510sNavVectorAssets.buildLaneVertices(0, -1, 36f, 0f, points, sizes, tips))
        assertEquals(0, F510sNavVectorAssets.buildLaneVertices(0, 4, 36f, 0f, points, sizes, tips))
        assertEquals(0, F510sNavVectorAssets.buildLaneVertices(0, 0, 0f, 0f, points, sizes, tips))
        assertEquals(0, F510sNavVectorAssets.buildLaneVertices(0, 0, Float.NaN, 0f, points, sizes, tips))

        // 3. 同源硬折角左/右转（icon=1 vs 3）：严格镜像、横臂上下缘等高无斜切残线、横向箭尖方向精确
        val leftPts = FloatArray(32)
        val leftSizes = IntArray(4)
        val leftTips = IntArray(16)
        val rightPts = FloatArray(32)
        val rightSizes = IntArray(4)
        val rightTips = IntArray(16)
        assertEquals(1, F510sNavVectorAssets.buildLaneVertices(1, 0, 36f, 0f, leftPts, leftSizes, leftTips))
        assertEquals(1, F510sNavVectorAssets.buildLaneVertices(3, 0, 36f, 0f, rightPts, rightSizes, rightTips))
        assertEquals(9, leftSizes[0])
        assertEquals(9, rightSizes[0])
        assertEquals(-1, leftTips[4])
        assertEquals(1, rightTips[4])
        // 横臂外缘(1->2)与内缘(6->7)均严格水平等高（无斜切残线）
        assertEquals(leftPts[1 * 2 + 1], leftPts[2 * 2 + 1], 1e-4f)
        assertEquals(leftPts[6 * 2 + 1], leftPts[7 * 2 + 1], 1e-4f)
        assertEquals(rightPts[1 * 2 + 1], rightPts[2 * 2 + 1], 1e-4f)
        assertEquals(rightPts[6 * 2 + 1], rightPts[7 * 2 + 1], 1e-4f)
        // 左右转逆序镜像重合（左转顶点 i 与右转顶点 8-i 的 x 互为相反数、y 相等）
        for (i in 0 until 9) {
            val j = 8 - i
            assertEquals("mirror x at $i", -leftPts[2 * i], rightPts[2 * j], 1e-4f)
            assertEquals("mirror y at $i", leftPts[2 * i + 1], rightPts[2 * j + 1], 1e-4f)
        }

        // 4. 独立左/右掉头（icon=5 vs 8）：平顶双折角且严格左右镜像
        assertEquals(1, F510sNavVectorAssets.buildLaneVertices(5, 0, 36f, 0f, leftPts, leftSizes, leftTips))
        assertEquals(1, F510sNavVectorAssets.buildLaneVertices(8, 0, 36f, 0f, rightPts, rightSizes, rightTips))
        assertEquals(11, leftSizes[0])
        assertEquals(11, rightSizes[0])
        // 外顶边(1->2)与内顶边(8->9)严格水平
        assertEquals(leftPts[1 * 2 + 1], leftPts[2 * 2 + 1], 1e-4f)
        assertEquals(leftPts[8 * 2 + 1], leftPts[9 * 2 + 1], 1e-4f)
        assertTrue(abs(leftPts[1 * 2 + 1] - rightPts[9 * 2 + 1]) < 1e-4f)
        for (i in 0 until 11) {
            val j = 10 - i
            assertEquals("uTurn mirror x at $i", -leftPts[2 * i], rightPts[2 * j], 1e-4f)
            assertEquals("uTurn mirror y at $i", leftPts[2 * i + 1], rightPts[2 * j + 1], 1e-4f)
        }
    }

    @Test
    fun oemRearCarResourceAndPoseBoundsMatchM5Contract() {
        assertEquals("/org/wulingcluster/theme/f510s_oem_ego_car_rear.png", F510sNavVectorAssets.OEM_CAR_RESOURCE)

        // 验证 125×96 原厂追尾真车目标矩形 [598.33, 311, 681.67, 375) 严格落在路面 [392, 256, 888, 376) 且零侵入呼吸带
        val pngHalfW = (62.5f / 84f) * NavCarPose.HEIGHT
        assertEquals(598.33f, NavCarPose.CX - pngHalfW, 0.02f)
        assertEquals(681.67f, NavCarPose.CX + pngHalfW, 0.02f)
        assertEquals(311f, NavCarPose.GROUND_Y - NavCarPose.HEIGHT, 0f)
        assertEquals(375f, NavCarPose.GROUND_Y + NavCarPose.HEIGHT * NavCarPose.SHADOW_DEPTH, 0.001f)
        assertTrue(NavCarPose.GROUND_Y + NavCarPose.HEIGHT * NavCarPose.SHADOW_DEPTH <= F510sAmapNavVectorLogic.ROAD_BOTTOM)
        assertTrue(NavCarPose.GROUND_Y + NavCarPose.HEIGHT * NavCarPose.SHADOW_DEPTH < F510sAmapNavVectorLogic.SAFE_BOTTOM)

        val stream = F510sNavVectorAssets::class.java.getResourceAsStream(F510sNavVectorAssets.OEM_CAR_RESOURCE)
        Assume.assumeNotNull("OEM rear car resource unavailable on current test classpath", stream)
        val data = stream!!.use { it.readBytes() }
        assertTrue("OEM PNG payload truncated", data.size >= 24)
        assertEquals(0x89.toByte(), data[0])
        assertEquals('P'.code.toByte(), data[1])
        assertEquals('N'.code.toByte(), data[2])
        assertEquals('G'.code.toByte(), data[3])
        assertEquals(0x0D.toByte(), data[4])
        assertEquals(0x0A.toByte(), data[5])
        assertEquals(0x1A.toByte(), data[6])
        assertEquals(0x0A.toByte(), data[7])
        val width = ((data[16].toInt() and 0xFF) shl 24) or
            ((data[17].toInt() and 0xFF) shl 16) or
            ((data[18].toInt() and 0xFF) shl 8) or
            (data[19].toInt() and 0xFF)
        val height = ((data[20].toInt() and 0xFF) shl 24) or
            ((data[21].toInt() and 0xFF) shl 16) or
            ((data[22].toInt() and 0xFF) shl 8) or
            (data[23].toInt() and 0xFF)
        assertEquals(125, width)
        assertEquals(96, height)
    }
}
