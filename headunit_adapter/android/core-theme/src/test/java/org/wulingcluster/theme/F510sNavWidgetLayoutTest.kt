package org.wulingcluster.theme

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import org.wulingcluster.theme.F510sAmapNavVectorLogic as Logic
import org.wulingcluster.theme.F510sNavWidgetLayout as Layout

class F510sNavWidgetLayoutTest {

    @Test
    fun headerAndSignalBoundsStayInsideNavHeaderWithoutTopBarIntrusion() {
        // 顶栏 Y < 104 零侵入；导航头严格锁在 [392, 108, 888, 204)
        assertEquals(104f, Logic.STAGE_TOP, 0f)
        assertEquals(392f, Logic.CONTENT_LEFT, 0f)
        assertEquals(888f, Logic.CONTENT_RIGHT, 0f)
        assertEquals(108f, Logic.TBT_TOP, 0f)
        assertEquals(204f, Logic.TBT_BOTTOM, 0f)
        assertTrue(Logic.TBT_TOP > Logic.STAGE_TOP)

        // 主转向 72px + 主文案区
        assertEquals(392f, Logic.TURN_ICON_LEFT, 0f)
        assertEquals(130f, Logic.TURN_ICON_TOP, 0f)
        assertEquals(72f, Logic.TURN_ICON_SIZE, 0f)
        assertEquals(428f, Logic.TURN_ICON_CX, 0f)
        assertEquals(166f, Logic.TURN_ICON_CY, 0f)
        assertEquals(476f, Logic.TBT_TEXT_X, 0f)
        assertEquals(884f, Logic.TBT_TEXT_RIGHT, 0f)
        assertEquals(166f, Logic.TBT_DIST_BASELINE, 0f)
        assertEquals(144f, Logic.TBT_DIST_COMPACT_BASELINE, 0f)
        assertEquals(198f, Logic.TBT_ROAD_BASELINE, 0f)
        assertEquals(173f, Logic.TBT_ROAD_COMPACT_BASELINE, 0f)
        assertEquals(884f, Logic.MODE_LABEL_RIGHT, 0f)
        assertEquals(121f, Logic.MODE_LABEL_BASELINE, 0f)

        // M5 大红绿灯移至导航头右侧 [736, 108, 888, 204)，不与感知带混排
        assertEquals(736f, Layout.SIGNAL_LEFT, 0f)
        assertEquals(108f, Layout.SIGNAL_TOP, 0f)
        assertEquals(888f, Layout.SIGNAL_RIGHT, 0f)
        assertEquals(204f, Layout.SIGNAL_BOTTOM, 0f)
        assertEquals(160f, Layout.SIGNAL_CY, 0f)
        assertEquals(28f, Layout.SIGNAL_PILLAR_WIDTH, 0f)
        assertEquals(68f, Layout.SIGNAL_PILLAR_HEIGHT, 0f)
        assertEquals(752f, Layout.SIGNAL_PILLAR_CX, 0f)
        assertEquals(24f, Layout.SIGNAL_INNER_WIDTH, 0f)
        assertEquals(64f, Layout.SIGNAL_INNER_HEIGHT, 0f)
        assertEquals(7.5f, Layout.SIGNAL_LAMP_RADIUS, 0f)
        assertEquals(6f, Layout.SIGNAL_HIGHLIGHT_RADIUS, 0f)

        // 灯柱 [738, 126, 766, 194) 与大秒数/下排箭头/轮次互不重叠且绝不越界
        val pillarLeft = Layout.SIGNAL_PILLAR_CX - Layout.SIGNAL_PILLAR_WIDTH * 0.5f
        val pillarRight = Layout.SIGNAL_PILLAR_CX + Layout.SIGNAL_PILLAR_WIDTH * 0.5f
        val pillarTop = Layout.SIGNAL_CY - Layout.SIGNAL_PILLAR_HEIGHT * 0.5f
        val pillarBottom = Layout.SIGNAL_CY + Layout.SIGNAL_PILLAR_HEIGHT * 0.5f
        assertTrue(pillarLeft >= Layout.SIGNAL_LEFT && pillarRight < Layout.SIGNAL_NUM_X)
        assertTrue(pillarTop >= Layout.SIGNAL_TOP && pillarBottom <= Layout.SIGNAL_BOTTOM)
        assertTrue(Layout.SIGNAL_TOP >= Logic.TBT_TOP && Layout.SIGNAL_BOTTOM <= Logic.TBT_BOTTOM)
        assertTrue(Layout.SIGNAL_RIGHT <= Logic.CONTENT_RIGHT)
    }

    @Test
    fun perceptionBandFixesThreeAnchorsWithoutOverlapOrHorizontalDrift() {
        assertEquals(210f, Layout.PERCEPTION_TOP, 0f)
        assertEquals(254f, Layout.PERCEPTION_BOTTOM, 0f)
        assertEquals(232f, Layout.PERCEPTION_CY, 0f)

        // 左随后：文案 x=396，紧凑图标中心 (452, 232) 32px
        assertEquals(396f, Logic.NEXT_TURN_LABEL_X, 0f)
        assertEquals(238f, Logic.NEXT_TURN_LABEL_BASELINE, 0f)
        assertEquals(452f, Logic.NEXT_TURN_ICON_CX, 0f)
        assertEquals(232f, Logic.NEXT_TURN_ICON_CY, 0f)
        assertEquals(32f, Logic.NEXT_TURN_ICON_SIZE, 0f)
        val nextTurnRight = Logic.NEXT_TURN_ICON_CX + Logic.NEXT_TURN_ICON_SIZE * 0.5f

        // 中限速：(640, 232) 直径 40px，与舞台/车模中线 x=640 垂直对齐
        assertEquals(620f, Layout.LIMIT_LEFT, 0f)
        assertEquals(212f, Layout.LIMIT_TOP, 0f)
        assertEquals(660f, Layout.LIMIT_RIGHT, 0f)
        assertEquals(252f, Layout.LIMIT_BOTTOM, 0f)
        assertEquals(640f, Layout.LIMIT_CX, 0f)
        assertEquals(232f, Layout.LIMIT_CY, 0f)
        assertEquals(40f, Layout.LIMIT_DIAMETER, 0f)
        assertEquals(20f, Layout.LIMIT_RADIUS, 0f)
        assertEquals(28f, Layout.LIMIT_TEXT_WIDTH, 0f)
        assertEquals(0xFFDF2536.toInt(), Layout.LIMIT_RING)
        assertEquals(0xFF151D26.toInt(), Layout.LIMIT_DIGITS)
        assertEquals(Logic.STAGE_CX, Layout.LIMIT_CX, 0f)
        assertEquals(NavCarPose.CX, Layout.LIMIT_CX, 0f)

        // 右事件：[672, 214, 888, 250)，圆角 7px
        assertEquals(672f, Layout.EVENT_LEFT, 0f)
        assertEquals(214f, Layout.EVENT_TOP, 0f)
        assertEquals(888f, Layout.EVENT_RIGHT, 0f)
        assertEquals(250f, Layout.EVENT_BOTTOM, 0f)
        assertEquals(7f, Layout.EVENT_RADIUS, 0f)
        assertEquals(692f, Layout.EVENT_ICON_CX, 0f)

        // 三锚点自左至右严格不重叠且位于感知带安全区 [392, 210, 888, 254) 内
        assertTrue(Logic.NEXT_TURN_LABEL_X >= Logic.CONTENT_LEFT)
        assertTrue(nextTurnRight < Layout.LIMIT_LEFT)
        assertTrue(Layout.LIMIT_RIGHT < Layout.EVENT_LEFT)
        assertTrue(Layout.EVENT_RIGHT <= Logic.CONTENT_RIGHT)
        assertTrue(Layout.LIMIT_TOP >= Layout.PERCEPTION_TOP && Layout.LIMIT_BOTTOM <= Layout.PERCEPTION_BOTTOM)
        assertTrue(Layout.EVENT_TOP >= Layout.PERCEPTION_TOP && Layout.EVENT_BOTTOM <= Layout.PERCEPTION_BOTTOM)
    }

    @Test
    fun signalKeepsTwoRowsIsolatedInsideHeaderRightBox() {
        assertEquals(776f, Layout.SIGNAL_NUM_X, 0f)
        assertEquals(91f, Layout.SIGNAL_NUM_WIDTH, 0f)
        assertEquals(5f, Layout.SIGNAL_UNIT_GAP, 0f)
        assertEquals(165f, Layout.SIGNAL_NUM_BASELINE, 0f)
        assertEquals(788f, Layout.SIGNAL_ARROW_CX, 0f)
        assertEquals(190f, Layout.SIGNAL_ARROW_CY, 0f)
        assertEquals(24f, Layout.SIGNAL_ARROW_SIZE, 0f)
        assertEquals(808f, Layout.SIGNAL_ROUND_X, 0f)
        assertEquals(196f, Layout.SIGNAL_ROUND_BASELINE, 0f)
        assertEquals(884f, Layout.SIGNAL_TEXT_RIGHT, 0f)

        val arrowLeft = Layout.SIGNAL_ARROW_CX - Layout.SIGNAL_ARROW_SIZE * 0.5f
        val arrowRight = Layout.SIGNAL_ARROW_CX + Layout.SIGNAL_ARROW_SIZE * 0.5f
        val arrowTop = Layout.SIGNAL_ARROW_CY - Layout.SIGNAL_ARROW_SIZE * 0.5f
        val arrowBottom = Layout.SIGNAL_ARROW_CY + Layout.SIGNAL_ARROW_SIZE * 0.5f
        assertEquals(Layout.SIGNAL_NUM_X, arrowLeft, 0f)
        assertTrue(arrowTop > Layout.SIGNAL_NUM_BASELINE)
        assertTrue(arrowBottom <= Layout.SIGNAL_BOTTOM)
        assertTrue(arrowRight < Layout.SIGNAL_ROUND_X)
        assertTrue(Layout.SIGNAL_TEXT_RIGHT - Layout.SIGNAL_ROUND_X >= 70f)

        // M5 两排解耦：秒数右界与轮次起点恒定不漂移
        for (hasArrow in listOf(false, true)) {
            assertEquals(Layout.SIGNAL_ROUND_X, Layout.signalRoundX(hasArrow), 0f)
            for (hasRound in listOf(false, true)) {
                assertEquals(Layout.SIGNAL_TEXT_RIGHT, Layout.signalCountdownRight(hasArrow, hasRound), 0f)
            }
        }
    }

    @Test
    fun eventChipUsesMeasuredWidthsAndOnlyInsertsGapAfterDistance() {
        assertEquals(710f, Layout.EVENT_TEXT_X, 0f)
        assertEquals(238f, Layout.EVENT_TEXT_BASELINE, 0f)
        assertEquals(8f, Layout.EVENT_LABEL_GAP, 0f)
        assertEquals(46f, Layout.EVENT_FIXED_WIDTH, 0f)
        assertEquals(170f, Layout.EVENT_TEXT_BUDGET, 0f)
        assertEquals(710f, Layout.eventLabelX(0f), 0f)
        assertEquals(760.25f, Layout.eventLabelX(42.25f), 0f)
        assertEquals(106f, Layout.eventChipWidth(0f, 60f), 0f)
        assertEquals(156.5f, Layout.eventChipWidth(42.25f, 60.25f), 0f)
        assertEquals(216f, Layout.eventChipWidth(99f, 100f), 0f)
        assertEquals(Layout.EVENT_RIGHT - Layout.EVENT_LEFT, Layout.eventChipWidth(99f, 100f), 0f)
        assertEquals(Layout.EVENT_RIGHT, Layout.eventLabelX(102f) + 60f + Layout.EVENT_PADDING_X, 0f)
    }

    @Test
    fun footerAndAllWidgetsRespectBottom12PxBreathingZone() {
        assertEquals(380f, Logic.STAGE_LEFT, 0f)
        assertEquals(104f, Logic.STAGE_TOP, 0f)
        assertEquals(900f, Logic.STAGE_RIGHT, 0f)
        assertEquals(418f, Logic.STAGE_BOTTOM, 0f)
        assertEquals(406f, Logic.SAFE_BOTTOM, 0f)
        assertEquals(12f, Logic.BOTTOM_BREATHING_HEIGHT, 0f)
        assertEquals(384f, Layout.FOOTER_TOP, 0f)
        assertEquals(406f, Layout.FOOTER_BOTTOM, 0f)
        assertEquals(400f, Layout.FOOTER_BASELINE, 0f)

        // 底栏五区水平坐标单调不重叠且在 [392, 888) 内
        assertEquals(396f, Layout.FOOTER_DIST_LEFT, 0f)
        assertEquals(472f, Layout.FOOTER_DIST_RIGHT, 0f)
        assertEquals(480f, Layout.FOOTER_TIME_LEFT, 0f)
        assertEquals(546f, Layout.FOOTER_TIME_RIGHT, 0f)
        assertEquals(554f, Layout.FOOTER_ETA_LEFT, 0f)
        assertEquals(616f, Layout.FOOTER_ETA_RIGHT, 0f)
        assertEquals(632f, Layout.TMC_BAR_LEFT, 0f)
        assertEquals(708f, Layout.TMC_BAR_RIGHT, 0f)
        assertEquals(76, Layout.TMC_BAR_WIDTH)
        assertEquals(724f, Layout.SERVICE_LEFT, 0f)
        assertEquals(884f, Layout.SERVICE_RIGHT, 0f)

        assertTrue(Layout.FOOTER_DIST_RIGHT < Layout.FOOTER_TIME_LEFT)
        assertTrue(Layout.FOOTER_TIME_RIGHT < Layout.FOOTER_ETA_LEFT)
        assertTrue(Layout.FOOTER_ETA_RIGHT < Layout.TMC_BAR_LEFT)
        assertTrue(Layout.TMC_BAR_RIGHT < Layout.SERVICE_LEFT)
        assertTrue(Layout.SERVICE_RIGHT <= Logic.CONTENT_RIGHT)

        // 纵向分区严格单调隔离，无重叠、顶栏 Y<104 零侵入、呼吸带 [406, 418) 零侵入
        assertTrue(Logic.STAGE_TOP < Logic.TBT_TOP)
        assertTrue(Logic.TBT_BOTTOM < Layout.PERCEPTION_TOP)
        assertTrue(Layout.PERCEPTION_BOTTOM < Logic.ROAD_TOP)
        assertEquals(256f, Logic.ROAD_TOP, 0f)
        assertEquals(376f, Logic.ROAD_BOTTOM, 0f)
        assertTrue(Logic.ROAD_BOTTOM < Layout.FOOTER_TOP)
        assertTrue(Layout.FOOTER_BOTTOM <= Logic.SAFE_BOTTOM)
        assertTrue(Layout.TMC_BAR_BOTTOM <= Logic.SAFE_BOTTOM)
        assertTrue(Layout.TMC_TICK_BOTTOM <= Logic.SAFE_BOTTOM)
        assertTrue(Layout.SERVICE_ICON_CY + Layout.SERVICE_ICON_SIZE * 0.5f <= Logic.SAFE_BOTTOM)
    }

    @Test
    fun compactEtaKeepsCompleteClockAndExplicitDayOffsetOnly() {
        assertEquals("19:08", Layout.compactEta("预计19:08到达"))
        assertEquals("09:05", Layout.compactEta("预计 9：05 抵达"))
        assertEquals("23:59", Layout.compactEta("23:59"))
        assertEquals("+1 00:00", Layout.compactEta("预计次日00:00到达"))
        assertEquals("+1 01:23", Layout.compactEta("明天1:23"))
        assertEquals("+2 08:10", Layout.compactEta("预计后天 08:10 到达"))
        assertEquals("+1 00:15", Layout.compactEta("00:15 (+1天)"))
        assertEquals("+2 12:03", Layout.compactEta("预计2天后12:03抵达"))
        assertEquals("19:08", Layout.compactEta("预计19:08 UTC+12:00"))
        for (bad in listOf("", "预计19…", "24:00", "01:60", "119:30", "19:300", "12:3", "25:12:34")) {
            assertEquals(bad, "", Layout.compactEta(bad))
        }
    }

    @Test
    fun serviceNameEllipsisRetainsFacilitySuffixWhenSpaceAllows() {
        // 以等宽字符模拟底栏的 measureText / fit，验证分配给前缀的真实预算。
        fun compact(raw: String, columns: Int): String = Layout.compactServiceName(
            raw, columns * 14f, { it.length * 14f },
        ) { text, width ->
            val count = (width / 14f).toInt()
            if (count < 1) "" else text.take(count - 1) + "…"
        }
        assertEquals("伶俐服务区", compact(" 伶俐服务区 ", 5))
        for (suffix in listOf("服务区", "停车区", "停车场", "收费站", "加油站", "充电站")) {
            assertEquals("南宁…$suffix", compact("南宁东部高速$suffix", 6))
            assertEquals(suffix, compact("南宁东部高速$suffix", 3))
        }
        assertEquals("南宁东…", compact("南宁东部枢纽", 4))
        assertEquals("南…", compact("南宁东部服务区", 2))
    }

    @Test
    fun tmcTickIsAlwaysTwoWholeColumnsInsideContinuous76By4Bar() {
        assertEquals(76f, Layout.TMC_BAR_RIGHT - Layout.TMC_BAR_LEFT, 0f)
        assertEquals(4f, Layout.TMC_BAR_BOTTOM - Layout.TMC_BAR_TOP, 0f)
        assertEquals(2f, Layout.TMC_TICK_WIDTH, 0f)
        assertEquals(8f, Layout.TMC_TICK_BOTTOM - Layout.TMC_TICK_TOP, 0f)
        assertEquals(632f, Layout.tmcTickLeft(0f), 0f)
        assertEquals(669f, Layout.tmcTickLeft(0.5f), 0f)
        assertEquals(706f, Layout.tmcTickLeft(1f), 0f)
        var previous = Layout.TMC_BAR_LEFT
        for (i in 0..1000) {
            val left = Layout.tmcTickLeft(i / 1000f)
            assertEquals(left.toInt().toFloat(), left, 0f)
            assertTrue(left >= previous && left + 2f <= Layout.TMC_BAR_RIGHT)
            previous = left
        }
        val cols = IntArray(Layout.TMC_BAR_WIDTH)
        Layout.rasterTmc(NavTmcData(enabled = true, items = listOf(
            NavTmcItem(3, 1, 0f), NavTmcItem(1, 74, 0f), NavTmcItem(4, 1, 0f),
        )), cols)
        assertEquals(3, cols.first())
        for (i in 1..74) assertEquals(1, cols[i])
        assertEquals(4, cols.last())
    }

    @Test
    fun horizontal76PxTmcRasterPreservesSubpixelCongestionAndClearsWhenDisabled() {
        val cols = IntArray(Layout.TMC_BAR_WIDTH)
        val tmc = NavTmcData(
            enabled = true,
            items = listOf(
                NavTmcItem(3, 0, 0.001f),
                NavTmcItem(1, 0, 50f),
                NavTmcItem(4, 0, 0.001f),
                NavTmcItem(2, 0, 0.001f),
                NavTmcItem(1, 0, 50f),
                NavTmcItem(3, 0, 0.001f),
            ),
        )
        Layout.rasterTmc(tmc, cols, Layout.TMC_BAR_WIDTH)
        assertEquals(76, cols.size)
        assertEquals(3, cols.first())
        assertEquals(4, cols[38])
        assertEquals(3, cols.last())
        assertEquals(73, cols.count { it == 1 })

        // 距离回退与关闭数据清空复用数组
        val small = IntArray(5)
        val distTmc = NavTmcData(
            enabled = true,
            items = listOf(
                NavTmcItem(1, 200, Float.NaN),
                NavTmcItem(4, 0, 0f),
                NavTmcItem(2, 800, -1f),
            ),
        )
        Layout.rasterTmc(distTmc, small, small.size)
        assertArrayEquals(intArrayOf(1, 2, 2, 2, 2), small)
        Layout.rasterTmc(NavTmcData(enabled = false, items = distTmc.items), small, small.size)
        assertArrayEquals(IntArray(5), small)
    }

    @Test
    fun exitSignUsesRoadEvidenceAndLocksM5Bounds() {
        assertFalse(Layout.greenExit(NavGuideData(roadType = 0, exitDirectionInfo = "机场高速")))
        assertFalse(Layout.greenExit(NavGuideData(curRoadName = "民族大道", exitNameInfo = "B出口")))
        assertTrue(Layout.greenExit(NavGuideData(curRoadName = "G72 泉南高速")))
        assertTrue(Layout.greenExit(NavGuideData(nextRoadName = "机场高速公路")))

        assertEquals(0xFF006E50.toInt(), Layout.EXIT_GREEN)
        assertEquals(392f, Layout.EXIT_LEFT, 0f)
        assertEquals(182f, Layout.EXIT_TOP, 0f)
        assertEquals(888f, Layout.EXIT_RIGHT, 0f)
        assertEquals(720f, Layout.EXIT_RIGHT_WITH_LIGHT, 0f)
        assertEquals(204f, Layout.EXIT_BOTTOM, 0f)
        assertEquals(2f, Layout.EXIT_RADIUS, 0f)
        assertEquals(16f, Layout.EXIT_ICON_SIZE, 0f)
        assertEquals(406f, Layout.EXIT_ICON_CX, 0f)
        assertEquals(193f, Layout.EXIT_ICON_CY, 0f)
        assertEquals(420f, Layout.EXIT_TEXT_X, 0f)
        assertEquals(400f, Layout.EXIT_TEXT_X_NO_ICON, 0f)
        assertEquals(199f, Layout.EXIT_TEXT_BASELINE, 0f)
        assertTrue(Layout.EXIT_RIGHT_WITH_LIGHT < Layout.SIGNAL_LEFT)
        assertTrue(Layout.EXIT_BOTTOM <= Logic.TBT_BOTTOM)
    }

    @Test
    fun yellowPhaseIsDisplayedWithoutCountdownOrWaitRoundAndRespectsExpiry() {
        val yellowWithResidualGreen = NavTrafficLightData(
            dir = 2,
            status = 3,
            redCountDownSec = 0,
            greenLastSec = 3,
            waitRound = 2,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
        )
        assertEquals(NavSignalPhase.YELLOW, Logic.resolveTrafficLightPhase(yellowWithResidualGreen, 2_000L))
        assertEquals(0, Logic.resolveTrafficLightDisplaySec(yellowWithResidualGreen, NavSignalPhase.YELLOW, 2_000L))

        val out = NavDisplayLight()
        val straightGuidance = NavVisualGuidance(NavTurnGlyph.STRAIGHT, null, -1, 0f)
        assertTrue(Logic.resolveDisplayTrafficLight(yellowWithResidualGreen, straightGuidance, NavMode.NAVIGATING, 2_000L, out))
        assertEquals(NavSignalPhase.YELLOW, out.phase)
        assertEquals(0, out.remainingSec)
        assertEquals(0, out.waitRound)
        assertFalse(out.showDirection)
        assertTrue(out.directionTrusted)

        // 过期边界 now >= expiresAt 返回 NONE / false
        assertEquals(NavSignalPhase.NONE, Logic.resolveTrafficLightPhase(yellowWithResidualGreen, 6_000L))
        assertFalse(Logic.resolveDisplayTrafficLight(yellowWithResidualGreen, straightGuidance, NavMode.NAVIGATING, 6_000L, out))

        // 多灯组内的黄灯同样放行展示，不带秒数和轮次
        val multiYellow = NavTrafficLightData(
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
            items = listOf(
                NavTrafficLightItem(dir = 3, status = 3, redCountDownSec = 5, waitRound = 3),
            ),
        )
        val rightGuidance = NavVisualGuidance(NavTurnGlyph.RIGHT, null, -1, 1f)
        assertTrue(Logic.resolveDisplayTrafficLight(multiYellow, rightGuidance, NavMode.NAVIGATING, 2_000L, out))
        assertEquals(NavSignalPhase.YELLOW, out.phase)
        assertEquals(0, out.remainingSec)
        assertEquals(0, out.waitRound)
    }

    @Test
    fun redGreenOffAndUnknownStatusResolvePhaseWithUnifiedExpiryBoundary() {
        val red = NavTrafficLightData(
            status = 1,
            redCountDownSec = 12,
            greenLastSec = 0,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 15_000L,
        )
        assertEquals(NavSignalPhase.RED, Logic.resolveTrafficLightPhase(red, 4_000L))
        assertEquals(9, Logic.resolveTrafficLightDisplaySec(red, NavSignalPhase.RED, 4_000L))
        assertEquals(NavSignalPhase.NONE, Logic.resolveTrafficLightPhase(red, 13_000L))

        val redAlt = red.copy(status = 4)
        assertEquals(NavSignalPhase.RED, Logic.resolveTrafficLightPhase(redAlt, 4_000L))
        assertEquals(9, Logic.resolveTrafficLightDisplaySec(redAlt, NavSignalPhase.RED, 4_000L))

        val green = NavTrafficLightData(
            status = 2,
            redCountDownSec = 0,
            greenLastSec = 8,
            anchorElapsedMs = 2_000L,
            expiresAtElapsedMs = 12_000L,
        )
        assertEquals(NavSignalPhase.GREEN, Logic.resolveTrafficLightPhase(green, 5_000L))
        assertEquals(5, Logic.resolveTrafficLightDisplaySec(green, NavSignalPhase.GREEN, 5_000L))
        assertEquals(NavSignalPhase.NONE, Logic.resolveTrafficLightPhase(green, 10_000L))

        val off = NavTrafficLightData(
            status = 0,
            redCountDownSec = 5,
            greenLastSec = 0,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 8_000L,
        )
        assertEquals(NavSignalPhase.NONE, Logic.resolveTrafficLightPhase(off, 2_000L))
        assertEquals(0, Logic.resolveTrafficLightDisplaySec(off, NavSignalPhase.NONE, 2_000L))

        // 未知 status 补齐 expiresAtElapsedMs 后按唯一单侧倒计时兼容判色，冲突或未设过期返回 NONE
        val unknownRed = NavTrafficLightData(
            status = -1,
            redCountDownSec = 7,
            greenLastSec = 0,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 10_000L,
        )
        val unknownGreen = NavTrafficLightData(
            status = -1,
            redCountDownSec = 0,
            greenLastSec = 6,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 10_000L,
        )
        val unknownConflict = NavTrafficLightData(
            status = -1,
            redCountDownSec = 7,
            greenLastSec = 6,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 10_000L,
        )
        val unknownNoExpiry = NavTrafficLightData(
            status = -1,
            redCountDownSec = 7,
            greenLastSec = 0,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 0L,
        )
        assertEquals(NavSignalPhase.RED, Logic.resolveTrafficLightPhase(unknownRed, 2_000L))
        assertEquals(6, Logic.resolveTrafficLightDisplaySec(unknownRed, NavSignalPhase.RED, 2_000L))
        assertEquals(NavSignalPhase.GREEN, Logic.resolveTrafficLightPhase(unknownGreen, 2_000L))
        assertEquals(5, Logic.resolveTrafficLightDisplaySec(unknownGreen, NavSignalPhase.GREEN, 2_000L))
        assertEquals(NavSignalPhase.NONE, Logic.resolveTrafficLightPhase(unknownConflict, 2_000L))
        assertEquals(NavSignalPhase.NONE, Logic.resolveTrafficLightPhase(unknownNoExpiry, 2_000L))
        assertEquals(NavSignalPhase.NONE, Logic.resolveTrafficLightPhase(null, 2_000L))
    }

    @Test
    fun displayTrafficLightHandlesCrossDirectionArrowsConflictsAndWaitRoundThreshold() {
        val out = NavDisplayLight()
        val rightGuidance = NavVisualGuidance(NavTurnGlyph.RIGHT, null, -1, 1f)
        val uTurnGuidance = NavVisualGuidance(NavTurnGlyph.U_TURN_LEFT, null, -1, 0f)
        val untrustedGuidance = NavVisualGuidance(null, null, -1, 0f)

        // 1. 右转导航遇多灯 [直行红, 右转绿]：精准选中右转绿，无异向箭头
        val multi = NavTrafficLightData(
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
            items = listOf(
                NavTrafficLightItem(dir = 2, status = 1, redCountDownSec = 15, waitRound = 2),
                NavTrafficLightItem(dir = 3, status = 2, greenLastSec = 9, waitRound = 0),
            ),
        )
        assertTrue(Logic.resolveDisplayTrafficLight(multi, rightGuidance, NavMode.NAVIGATING, 2_000L, out))
        assertEquals(NavSignalPhase.GREEN, out.phase)
        assertEquals(8, out.remainingSec)
        assertEquals(3, out.dir)
        assertTrue(out.directionTrusted)
        assertFalse(out.showDirection)

        // 2. 右转导航仅收到直行灯 dir=2：展示直行灯但强制 showDirection=true，绝不冒充右转放行
        val straightOnly = NavTrafficLightData(
            dir = 2,
            status = 1,
            redCountDownSec = 12,
            waitRound = 2,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
        )
        assertTrue(Logic.resolveDisplayTrafficLight(straightOnly, rightGuidance, NavMode.NAVIGATING, 2_000L, out))
        assertEquals(NavSignalPhase.RED, out.phase)
        assertEquals(11, out.remainingSec)
        assertEquals(2, out.waitRound)
        assertEquals(2, out.dir)
        assertFalse(out.directionTrusted)
        assertTrue(out.showDirection)

        // 3. 巡航多灯按方向分别显示。单灯区域不能以直行绿代表所有方向。
        val cruiseMulti = NavTrafficLightData(
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
            items = listOf(
                NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 20),
                NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 10),
            ),
        )
        assertFalse(Logic.resolveDisplayTrafficLight(cruiseMulti, null, NavMode.CRUISE, 2_000L, out))
        assertEquals(NavSignalPhase.NONE, out.phase)
        val cruise = NavCruiseLights()
        assertEquals(2, cruise.resolve(cruiseMulti, 2_000L))
        assertEquals(1, cruise[0].dir)
        assertEquals(NavSignalPhase.RED, cruise[0].phase)
        assertEquals(19, cruise[0].remainingSec)
        assertEquals(2, cruise[1].dir)
        assertEquals(NavSignalPhase.GREEN, cruise[1].phase)
        assertEquals(9, cruise[1].remainingSec)
        for (i in 0..1) {
            assertFalse(cruise[i].directionTrusted)
            assertTrue(cruise[i].showDirection)
        }
        assertEquals(0, cruise.resolve(cruiseMulti, 6_000L))

        // 4. 不可信转向或掉头态遇多个异向活跃灯：返回 false 不误导放行
        assertFalse(Logic.resolveDisplayTrafficLight(multi, untrustedGuidance, NavMode.NAVIGATING, 2_000L, out))
        assertFalse(Logic.resolveDisplayTrafficLight(multi, uTurnGuidance, NavMode.NAVIGATING, 2_000L, out))

        // 5. 同向灯色冲突（同 dir=2 同时红绿）：返回 false 拒绝放行
        val sameDirConflict = NavTrafficLightData(
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
            items = listOf(
                NavTrafficLightItem(dir = 2, status = 1, redCountDownSec = 10),
                NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 10),
            ),
        )
        val straightGuidance = NavVisualGuidance(NavTurnGlyph.STRAIGHT, null, -1, 0f)
        assertFalse(Logic.resolveDisplayTrafficLight(sameDirConflict, straightGuidance, NavMode.NAVIGATING, 2_000L, out))
        assertFalse(Logic.resolveDisplayTrafficLight(sameDirConflict, null, NavMode.CRUISE, 2_000L, out))
        assertEquals(0, cruise.resolve(sameDirConflict, 2_000L))

        // 6. STANDBY 态一律不放行展示；单灯未知 dir=0 时不强加方向箭头
        assertFalse(Logic.resolveDisplayTrafficLight(multi, rightGuidance, NavMode.STANDBY, 2_000L, out))
        val noDirLight = NavTrafficLightData(
            dir = 0,
            status = 1,
            redCountDownSec = 9,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 12_000L,
        )
        assertTrue(Logic.resolveDisplayTrafficLight(noDirLight, straightGuidance, NavMode.NAVIGATING, 2_000L, out))
        assertEquals(NavSignalPhase.RED, out.phase)
        assertEquals(8, out.remainingSec)
        assertFalse(out.showDirection)
        assertFalse(out.directionTrusted)
        // 倒计时归零后自动隐藏
        assertFalse(Logic.resolveDisplayTrafficLight(noDirLight, straightGuidance, NavMode.NAVIGATING, 10_000L, out))

        // 7. waitRound < 2 一律省略，仅红灯且 waitRound >= 2 显示轮次
        assertFalse(Layout.shouldShowWaitRound(NavSignalPhase.RED, 0))
        assertFalse(Layout.shouldShowWaitRound(NavSignalPhase.RED, 1))
        assertTrue(Layout.shouldShowWaitRound(NavSignalPhase.RED, 2))
        assertTrue(Layout.shouldShowWaitRound(NavSignalPhase.RED, 3))
        assertFalse(Layout.shouldShowWaitRound(NavSignalPhase.YELLOW, 3))
        assertFalse(Layout.shouldShowWaitRound(NavSignalPhase.GREEN, 3))
    }

    @Test
    fun intervalCameraAndResolveCameraKindStay100PercentUnifiedWithLabels() {
        val intervalByDist = NavCameraAlertData(
            active = true,
            cameraType = 4,
            distanceMeters = 1200,
            intervalDistance = 8000,
            limitSpeed = 120,
            averageSpeed = 105,
            expiresAtElapsedMs = 10_000L,
        )
        assertTrue(intervalByDist.isIntervalSpeedCamera())
        assertEquals(NavCameraKind.INTERVAL, Logic.resolveCameraKind(intervalByDist))
        assertEquals("区间测速", Layout.resolveCameraFullLabel(intervalByDist))
        assertEquals("区间", Layout.resolveCameraShortLabel(intervalByDist))
        // 进行中余程以 cameraDist（每秒递减）为准：引导包区间眼的 intervalDistance 是区间总长（恒定，
        // 优先它会导致"结束距离不变"）；80105 独立包两字段同为 endDistance（剩余，递减），优先级倒转无损。
        assertEquals("均速105 · 余1.2km", Layout.formatIntervalProgressText(intervalByDist))
        assertEquals(
            "均速92 · 余2.4km",
            Layout.formatIntervalProgressText(
                intervalByDist.copy(cameraType = 7, distanceMeters = 2350, intervalDistance = 2350, averageSpeed = 92),
            ),
        )
        assertEquals("均速105 · 余700m", Layout.formatIntervalProgressText(intervalByDist.copy(distanceMeters = 700)))
        val noIntervalDist = intervalByDist.copy(intervalDistance = 0)
        assertEquals("均速105 · 余1.2km", Layout.formatIntervalProgressText(noIntervalDist))
        assertEquals("均速105", Layout.formatIntervalProgressText(noIntervalDist.copy(distanceMeters = 0)))

        val approachingInterval = NavCameraAlertData(
            active = true,
            cameraType = 7,
            distanceMeters = 1200,
            expiresAtElapsedMs = 10_000L,
        )
        assertEquals(NavCameraKind.INTERVAL, Logic.resolveCameraKind(approachingInterval))
        assertEquals("", Layout.formatIntervalProgressText(approachingInterval))

        // 同为细类 5，公交主类仍保留自己的图标，违章主类则显示接打电话。
        val bus = NavCameraAlertData(active = true, cameraType = 4, breakRuleSubTypes = listOf(5))
        assertEquals(NavCameraKind.BUS_LANE, Logic.resolveCameraKind(bus))
        assertEquals(NavCameraKind.PHONE, Logic.resolveCameraKind(bus.copy(cameraType = 3)))
        assertEquals("公交抓拍", Layout.resolveCameraFullLabel(bus))
        assertEquals(Layout.resolveCameraFullLabel(bus), Layout.resolveCameraShortLabel(bus))

        val expectedKinds = listOf(
            0 to NavCameraKind.SPEED,
            1 to NavCameraKind.GENERIC,
            2 to NavCameraKind.RED_LIGHT,
            3 to NavCameraKind.CAPTURE,
            4 to NavCameraKind.BUS_LANE,
            5 to NavCameraKind.EMERGENCY,
            6 to NavCameraKind.BICYCLE_LANE,
            7 to NavCameraKind.INTERVAL,
            8 to NavCameraKind.INTERVAL,
            9 to NavCameraKind.INTERVAL,
            10 to NavCameraKind.SPEED,
            11 to NavCameraKind.ETC,
            99 to NavCameraKind.CAPTURE,
        )
        for ((type, kind) in expectedKinds) {
            val camera = NavCameraAlertData(active = true, cameraType = type)
            assertEquals("cameraType=$type", kind, Logic.resolveCameraKind(camera))
            assertEquals("cameraType=$type", type in 7..9, camera.isIntervalSpeedCamera())
            assertEquals(Logic.resolveCameraLabel(type), Layout.resolveCameraFullLabel(camera))
        }
    }

    @Test
    fun safetyAlertTakesPriorityOverIntervalAndNormalCameras() {
        val now = 2_000L
        val safety = NavSafetyAlertData(
            active = true,
            facilityType = 11,
            distanceMeters = 300,
            expiresAtElapsedMs = 8_000L,
        )
        val intervalCamera = NavCameraAlertData(
            active = true,
            cameraType = 5,
            distanceMeters = 1200,
            intervalDistance = 8000,
            averageSpeed = 100,
            expiresAtElapsedMs = 8_000L,
        )
        val normalCamera = NavCameraAlertData(
            active = true,
            cameraType = 1,
            distanceMeters = 150,
            expiresAtElapsedMs = 8_000L,
        )

        // 活跃安全设施优先级最高，高于区间测速与普通电子眼
        assertEquals(NavEventSlotType.SAFETY, Layout.resolveEventSlot(safety, intervalCamera, now))
        assertEquals(NavEventSlotType.SAFETY, Layout.resolveEventSlot(safety, normalCamera, now))
        assertEquals("前方急弯", Layout.resolveSafetyLabel(11))
        assertEquals("前方风险", Layout.resolveSafetyLabel(-1))

        // 安全设施过期后降级展示区间测速，区间测速无时展示普通电子眼
        val expiredSafety = safety.copy(expiresAtElapsedMs = 2_000L)
        assertEquals(NavEventSlotType.INTERVAL_CAMERA, Layout.resolveEventSlot(expiredSafety, intervalCamera, now))
        assertEquals(NavEventSlotType.CAMERA, Layout.resolveEventSlot(expiredSafety, normalCamera, now))
        assertEquals(NavEventSlotType.NONE, Layout.resolveEventSlot(expiredSafety, normalCamera.copy(expiresAtElapsedMs = 2_000L), now))
    }

    @Test
    fun nearbyServiceSlotRequiresNameAndDistanceWithin1To10000Meters() {
        assertFalse(Layout.hasVisibleService(null))
        assertFalse(Layout.hasVisibleService(NavGuideData(sapaName = "", sapaDist = 3200)))
        assertFalse(Layout.hasVisibleService(NavGuideData(sapaName = "伶俐服务区", sapaDist = 0)))
        assertFalse(Layout.hasVisibleService(NavGuideData(sapaName = "伶俐服务区", sapaDist = -50)))
        assertFalse(Layout.hasVisibleService(NavGuideData(sapaName = "伶俐服务区", sapaDist = 10_001)))

        assertTrue(Layout.hasVisibleService(NavGuideData(sapaName = "伶俐服务区", sapaDist = 1)))
        assertTrue(Layout.hasVisibleService(NavGuideData(sapaName = "伶俐服务区", sapaDist = 3200)))
        assertTrue(Layout.hasVisibleService(NavGuideData(sapaName = "伶俐服务区", sapaDist = 10_000)))
    }

    @Test
    fun intervalRemainingPrefersDecreasingCameraDistOverConstantIntervalDistance() {
        // v5.15 修复回归：引导包形态 cameraDist 递减 + intervalDistance 恒定（区间总长），
        // 结束距离必须跟随 cameraDist，不得用 intervalDistance 造成「余程冻结」。
        val guideForm = NavCameraAlertData(
            active = true, cameraType = 7,
            distanceMeters = 6500, intervalDistance = 8000, averageSpeed = 68,
        )
        assertEquals(6500, Layout.intervalRemaining(guideForm))
        assertEquals(5000, Layout.intervalRemaining(guideForm.copy(distanceMeters = 5000)))
        assertEquals(3200, Layout.intervalRemaining(guideForm.copy(distanceMeters = 3200)))

        // 80105 独立包形态：cameraDist 与 intervalDistance 同为 endDistance（递减），两者同值任取。
        val standalone = NavCameraAlertData(
            active = true, cameraType = 7,
            distanceMeters = 4200, intervalDistance = 4200,
        )
        assertEquals(4200, Layout.intervalRemaining(standalone))
    }

    @Test
    fun intervalRemainingFallsBackToIntervalDistanceOnlyWhenCameraDistMissing() {
        // cameraDist 缺失（0/负值）才回退 intervalDistance
        assertEquals(8000, Layout.intervalRemaining(
            NavCameraAlertData(active = true, cameraType = 7, distanceMeters = 0, intervalDistance = 8000)))
        assertEquals(8000, Layout.intervalRemaining(
            NavCameraAlertData(active = true, cameraType = 7, distanceMeters = -1, intervalDistance = 8000)))
        // 两者都无效 → 0（不产文案）
        assertEquals(0, Layout.intervalRemaining(
            NavCameraAlertData(active = true, cameraType = 7, distanceMeters = 0, intervalDistance = 0)))
        // 回退形态下进度文案可用
        val text = Layout.formatIntervalProgressText(
            NavCameraAlertData(active = true, cameraType = 7, distanceMeters = 0,
                intervalDistance = 8000, averageSpeed = 72))
        assertTrue(text, text.contains("8.0") || text.contains("8000") || text.contains("8"))
    }

    @Test
    fun uTurnMatchesDedicatedUTurnLightWithoutBorrowingOtherDirections() {
        val out = NavDisplayLight()
        val uTurnLeft = NavVisualGuidance(NavTurnGlyph.U_TURN_LEFT, null, -1, 0f)
        val uTurnRight = NavVisualGuidance(NavTurnGlyph.U_TURN_RIGHT, null, -1, 0f)

        // 路口包含直行绿(2)与掉头红(4)：掉头导航必须精准选中掉头红，绝不被直行绿抢占
        val withUTurn = NavTrafficLightData(
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
            items = listOf(
                NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 18),
                NavTrafficLightItem(dir = 4, status = 1, redCountDownSec = 25, waitRound = 2),
            ),
        )
        for (guidance in listOf(uTurnLeft, uTurnRight)) {
            assertTrue(Logic.resolveDisplayTrafficLight(withUTurn, guidance, NavMode.NAVIGATING, 2_000L, out))
            assertEquals(4, out.dir)
            assertEquals(NavSignalPhase.RED, out.phase)
            assertEquals(24, out.remainingSec)
            assertEquals(2, out.waitRound)
            assertTrue(out.directionTrusted)
            assertFalse(out.showDirection)
        }

        // 路口无掉头灯且存在多异向活跃灯（直行绿 + 左转红）：拒绝借用异向灯误导放行
        val withoutUTurn = NavTrafficLightData(
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 6_000L,
            items = listOf(
                NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 18),
                NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 25),
            ),
        )
        assertFalse(Logic.resolveDisplayTrafficLight(withoutUTurn, uTurnLeft, NavMode.NAVIGATING, 2_000L, out))
    }

    @Test
    fun trafficLightDiagnosticsEmitsOnlyOnStateTransitionWithHiddenReasons() {
        val diag = NavTrafficLightDiagnostics()

        // 初始待机/无灯不输出冗余日志
        assertNull(diag.onSnapshot(ClusterNavSnapshot(mode = NavMode.STANDBY), 1_000L))

        // 巡航多灯：首次输出，倒计时递减但状态不变时不重复刷屏
        val cruiseSnap = ClusterNavSnapshot(
            mode = NavMode.CRUISE,
            trafficLight = NavTrafficLightData(
                anchorElapsedMs = 1_000L,
                expiresAtElapsedMs = 6_000L,
                items = listOf(
                    NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 20),
                    NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 10),
                ),
            ),
        )
        val cruiseLine = diag.onSnapshot(cruiseSnap, 2_000L)
        assertNotNull(cruiseLine)
        assertTrue(cruiseLine!!, cruiseLine.contains("mode=CRUISE") && cruiseLine.contains("count=2") && cruiseLine.contains("reason=ok"))
        assertNull("同状态推进秒数不应刷屏", diag.onSnapshot(cruiseSnap, 3_000L))

        // 导航态无方向引导 + 多异向活跃灯：降级并排多灯展示，明确标注 fallback_multi_dir
        val ambiguousNav = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            guide = NavGuideData(turnIcon = 0, newTurnIcon = 0, expiresAtElapsedMs = 10_000L),
            trafficLight = cruiseSnap.trafficLight,
        )
        val ambiguousLine = diag.onSnapshot(ambiguousNav, 3_500L)
        assertNotNull(ambiguousLine)
        assertTrue(
            ambiguousLine!!,
            ambiguousLine.contains("shown=true") &&
                ambiguousLine.contains("fallback=multi_dir") &&
                ambiguousLine.contains("count=2") &&
                ambiguousLine.contains("reason=fallback_multi_dir"),
        )

        // 同向灯色冲突：明确标注 same_dir_conflict
        val conflictNav = ambiguousNav.copy(
            trafficLight = NavTrafficLightData(
                anchorElapsedMs = 3_000L,
                expiresAtElapsedMs = 8_000L,
                items = listOf(
                    NavTrafficLightItem(dir = 2, status = 1, redCountDownSec = 10),
                    NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 10),
                ),
            ),
        )
        val conflictLine = diag.onSnapshot(conflictNav, 4_000L)
        assertNotNull(conflictLine)
        assertTrue(conflictLine!!, conflictLine.contains("shown=false") && conflictLine.contains("reason=same_dir_conflict"))

        // 清灯空态仅在跃迁时输出一次
        val clearedLine = diag.onSnapshot(ClusterNavSnapshot(mode = NavMode.NAVIGATING, trafficLight = null), 4_500L)
        assertNotNull(clearedLine)
        assertTrue(clearedLine!!, clearedLine.contains("shown=false") && clearedLine.contains("reason=empty"))
        assertNull(diag.onSnapshot(ClusterNavSnapshot(mode = NavMode.NAVIGATING, trafficLight = null), 5_000L))
    }
}
