package org.wulingcluster.renderer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.ClusterThemeCapabilities
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavCameraAlertData
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavDiagnostics
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLocationData
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavRouteOverviewData
import org.wulingcluster.sdk.NavSafetyAlertData
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTrafficLightItem
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.sdk.resolveThemeCapabilities
import org.wulingcluster.theme.ThemeCanvasRenderer
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage

class NavCompositorPolicyTest {

    private fun buildFp(
        themeId: String = L31Constants.AMAP_NAV_VECTOR_THEME_ID,
        caps: ClusterThemeCapabilities = resolveThemeCapabilities(themeId),
        mode: ClusterOutputMode = ClusterOutputMode.FULL_THEME,
        musicStateVersion: Long = 1L,
        l31Prefs: L31VisualPrefs = L31VisualPrefs(),
        navSnapshot: ClusterNavSnapshot = ClusterNavSnapshot.EMPTY,
        nowMs: Long = 1_000L,
    ) = ClusterCompositorEngine.buildVisibleFingerprint(
        themeId = themeId,
        themeIdentityHash = 42,
        caps = caps,
        mode = mode,
        showAllIconsPreview = false,
        showSlotGuides = false,
        hudThreshold = 24,
        jpegQuality = 78,
        state = StandardVehicleState(),
        animDone = true,
        allowDisp = true,
        screenWidth = 1280,
        screenHeight = 480,
        musicStateVersion = musicStateVersion,
        l31Prefs = l31Prefs,
        navSnapshot = navSnapshot,
        nowMs = nowMs,
    )

    @Test
    fun visibleFingerprintTracksNavVersionAndLightCountdown() {
        val base = ClusterNavSnapshot(
            visibleVersion = 10L,
            mode = NavMode.NAVIGATING,
            trafficLight = NavTrafficLightData(
                redCountDownSec = 10,
                anchorElapsedMs = 1_000L,
                expiresAtElapsedMs = 20_000L,
            ),
        )
        val fp10 = buildFp(navSnapshot = base, nowMs = 1_000L)
        val fpStill10 = buildFp(navSnapshot = base, nowMs = 1_999L)
        val fp9 = buildFp(navSnapshot = base, nowMs = 2_000L)
        val fpVersionBump = buildFp(navSnapshot = base.copy(visibleVersion = 11L), nowMs = 1_000L)
        val fpZero1 = buildFp(navSnapshot = base, nowMs = 11_000L)
        val fpZero2 = buildFp(navSnapshot = base, nowMs = 15_000L)

        assertEquals(10L, fp10.navVisibleVersion)
        assertEquals(10, fp10.navLightRemainingSec)
        assertEquals(fp10, fpStill10)
        assertNotEquals(fp10, fp9)
        assertEquals(9, fp9.navLightRemainingSec)
        assertNotEquals(fp10, fpVersionBump)
        assertEquals(0, fpZero1.navLightRemainingSec)
        assertEquals(fpZero1, fpZero2)
    }

    @Test
    fun visibleFingerprintIgnoresDiagnosticsAndDeadlines() {
        val snapA = ClusterNavSnapshot(
            visibleVersion = 7L,
            nextVisualDeadlineElapsedMs = 2_000L,
            diagnostics = NavDiagnostics(
                connectionState = NavConnectionState.READY,
                aidlBound = true,
                aidlPackets = 10L,
                broadcastPackets = 2L,
                lastProtocolId = 10001,
                seenProtocolIds = listOf(10001),
                lastPacketElapsedMs = 1_000L,
                lastError = "",
            ),
        )
        val snapB = snapA.copy(
            nextVisualDeadlineElapsedMs = 9_999L,
            diagnostics = NavDiagnostics(
                connectionState = NavConnectionState.BACKOFF,
                aidlBound = false,
                aidlPackets = 999L,
                broadcastPackets = 88L,
                lastProtocolId = 60070,
                seenProtocolIds = listOf(10001, 60070),
                lastPacketElapsedMs = 5_555L,
                lastError = "timeout",
            ),
        )
        assertEquals(buildFp(navSnapshot = snapA), buildFp(navSnapshot = snapB))
    }

    @Test
    fun nonNavThemesIgnoreNavigationState() {
        val navA = ClusterNavSnapshot(
            visibleVersion = 1L,
            trafficLight = NavTrafficLightData(redCountDownSec = 12, anchorElapsedMs = 1_000L),
        )
        val navB = ClusterNavSnapshot(
            visibleVersion = 99L,
            trafficLight = NavTrafficLightData(redCountDownSec = 3, anchorElapsedMs = 1_000L),
        )

        val l31A = buildFp(themeId = L31Constants.THEME_ID, navSnapshot = navA)
        val l31B = buildFp(themeId = L31Constants.THEME_ID, navSnapshot = navB)
        assertEquals(0L, l31A.navVisibleVersion)
        assertEquals(0, l31A.navLightRemainingSec)
        assertEquals(l31A, l31B)
        assertNotEquals(buildFp(navSnapshot = navA), buildFp(navSnapshot = navB))
        val legacyA = buildFp(
            themeId = "legacy_bmw",
            musicStateVersion = 1L,
            l31Prefs = L31VisualPrefs(inspectAll45Lamps = false),
            navSnapshot = navA,
        )
        val legacyB = buildFp(
            themeId = "legacy_bmw",
            musicStateVersion = 88L,
            l31Prefs = L31VisualPrefs(inspectAll45Lamps = true),
            navSnapshot = navB,
        )
        assertEquals(legacyA, legacyB)
    }

    @Test
    fun demoSnapshotNeverEntersFormalSnapshot() {
        val demo = ClusterNavSnapshot(visibleVersion = 3L, mode = NavMode.NAVIGATING, isDemo = true)
        assertSame(
            ClusterNavSnapshot.EMPTY,
            ClusterCompositorEngine.filterFormalNavSnapshot(demo, true, port10010Connected = false, allowSimulationNavOnCluster = false),
        )
        assertSame(
            ClusterNavSnapshot.EMPTY,
            ClusterCompositorEngine.filterFormalNavSnapshot(demo, true, port10010Connected = false, allowSimulationNavOnCluster = true),
        )
        assertSame(
            ClusterNavSnapshot.EMPTY,
            ClusterCompositorEngine.filterFormalNavSnapshot(demo, true, port10010Connected = true, allowSimulationNavOnCluster = true),
        )

        val subdomainDemos = listOf(
            ClusterNavSnapshot(guide = NavGuideData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(lanes = NavLaneData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(trafficLight = NavTrafficLightData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(camera = NavCameraAlertData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(safetyAlert = NavSafetyAlertData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(tmc = NavTmcData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(location = NavLocationData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(maneuverVector = NavManeuverVectorData(source = NavChannelSource.DEMO)),
            ClusterNavSnapshot(routeOverview = NavRouteOverviewData(source = NavChannelSource.DEMO)),
        )
        for (snap in subdomainDemos) {
            assertSame(
                ClusterNavSnapshot.EMPTY,
                ClusterCompositorEngine.filterFormalNavSnapshot(snap, true, port10010Connected = false, allowSimulationNavOnCluster = true),
            )
            assertSame(
                ClusterNavSnapshot.EMPTY,
                ClusterCompositorEngine.filterFormalNavSnapshot(snap, true, port10010Connected = true, allowSimulationNavOnCluster = true),
            )
        }
    }

    @Test
    fun simulationSnapshotIsBlockedOn10010UnlessExplicitlyAllowed() {
        val sim = ClusterNavSnapshot(visibleVersion = 5L, mode = NavMode.NAVIGATING, isSimulation = true)
        val real = ClusterNavSnapshot(visibleVersion = 6L, mode = NavMode.NAVIGATING)

        // 离线本地预览允许透传模拟导航
        assertSame(
            sim,
            ClusterCompositorEngine.filterFormalNavSnapshot(sim, true, port10010Connected = false, allowSimulationNavOnCluster = false),
        )
        // 连上 10010 后默认屏蔽模拟导航
        assertSame(
            ClusterNavSnapshot.EMPTY,
            ClusterCompositorEngine.filterFormalNavSnapshot(sim, true, port10010Connected = true, allowSimulationNavOnCluster = false),
        )
        // 显式放行后才允许模拟导航上车
        assertSame(
            sim,
            ClusterCompositorEngine.filterFormalNavSnapshot(sim, true, port10010Connected = true, allowSimulationNavOnCluster = true),
        )
        // 真实导航仅在导航协议主题下透传
        assertSame(
            real,
            ClusterCompositorEngine.filterFormalNavSnapshot(real, true, port10010Connected = true, allowSimulationNavOnCluster = false),
        )
        assertSame(
            ClusterNavSnapshot.EMPTY,
            ClusterCompositorEngine.filterFormalNavSnapshot(real, false, port10010Connected = true, allowSimulationNavOnCluster = true),
        )
        assertSame(
            ClusterNavSnapshot.EMPTY,
            ClusterCompositorEngine.filterFormalNavSnapshot(null, true, port10010Connected = false, allowSimulationNavOnCluster = true),
        )
    }

    @Test
    fun navDeadlineSchedulingAndPreviewThrottlePolicy() {
        assertNull(ClusterCompositorEngine.computeNavDeadlineDelayMs(false, 2_000L, 1_000L))
        assertNull(ClusterCompositorEngine.computeNavDeadlineDelayMs(true, Long.MAX_VALUE, 1_000L))
        assertEquals(1_500L, ClusterCompositorEngine.computeNavDeadlineDelayMs(true, 2_500L, 1_000L))
        assertEquals(16L, ClusterCompositorEngine.computeNavDeadlineDelayMs(true, 1_010L, 1_000L))
        assertEquals(16L, ClusterCompositorEngine.computeNavDeadlineDelayMs(true, 900L, 1_000L))

        val idle = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_000L,
            hasPreviousFrame = true,
            canAttemptSend = false,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navDeadlineDue = false,
            navDeadlineDelayMs = 1_500L,
        )
        assertFalse(idle.mustRender)
        assertEquals(1_500L, idle.idleSleepMs)

        val due = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 2_500L,
            hasPreviousFrame = true,
            canAttemptSend = false,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navDeadlineDue = true,
            navDeadlineDelayMs = 50L,
        )
        assertTrue(due.mustRender)

        assertEquals(80L, ClusterCompositorEngine.PREVIEW_MIN_INTERVAL_MS)
        assertEquals(140L, ClusterCompositorEngine.PREVIEW_FULL_MIN_INTERVAL_MS)
        assertEquals(80L, ClusterCompositorEngine.previewMinIntervalMs(false))
        assertEquals(140L, ClusterCompositorEngine.previewMinIntervalMs(true))
        assertEquals(640 to 240, ClusterCompositorEngine.resolvePreviewDimensions(1280, 480, false))
        assertEquals(1280 to 480, ClusterCompositorEngine.resolvePreviewDimensions(1280, 480, true))
        assertEquals(1 to 1, ClusterCompositorEngine.resolvePreviewDimensions(1, 1, false))
    }

    @Test
    fun navRoadTickFollowsOutputUpTo60fpsAndSkipsMissedTicks() {
        assertEquals(16L, ClusterCompositorEngine.NAV_ROAD_TICK_INTERVAL_MS)
        assertEquals(125L, ClusterCompositorEngine.NAV_ROAD_DEGRADED_INTERVAL_MS)
        assertEquals(384_000, ClusterCompositorEngine.NAV_STRICT_MAX_JPEG_BYTES_EXCLUSIVE)

        // 全局合成器负责毫秒余数，道路动画不能额外限在 20 fps。
        assertEquals(16L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(90, false))
        assertEquals(16L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(60, false))
        assertEquals(22L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(45, false))
        assertEquals(33L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(30, false))
        assertEquals(125L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(60, true))
        assertEquals(50L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(targetFps = 20, degraded = false))
        assertEquals(125L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(targetFps = 20, degraded = true))
        assertEquals(100L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(targetFps = 10, degraded = false))
        assertEquals(125L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(targetFps = 8, degraded = false))
        assertEquals(200L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(targetFps = 5, degraded = false))
        assertEquals(200L, ClusterCompositorEngine.resolveNavRoadTickIntervalMs(targetFps = 5, degraded = true))

        // 按周期递推，延误时跳过过期周期不补帧
        assertEquals(1_100L, ClusterCompositorEngine.advanceNavRoadTickDeadline(1_000L, 1_000L, 100L))
        assertEquals(1_100L, ClusterCompositorEngine.advanceNavRoadTickDeadline(1_000L, 1_018L, 100L))
        assertEquals(1_200L, ClusterCompositorEngine.advanceNavRoadTickDeadline(1_000L, 1_100L, 100L))
        assertEquals(1_400L, ClusterCompositorEngine.advanceNavRoadTickDeadline(1_000L, 1_350L, 100L))
        assertEquals(1_125L, ClusterCompositorEngine.advanceNavRoadTickDeadline(1_000L, 1_005L, 125L))

        // 10fps / 8fps 未到点精确休眠，到点立即唤醒
        val sleep10fps = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_000L,
            hasPreviousFrame = true,
            canAttemptSend = true,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 1_000L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = false,
            navRoadDelayMs = 100L,
        )
        assertFalse(sleep10fps.mustRender)
        assertEquals(100L, sleep10fps.idleSleepMs)

        val sleep8fps = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_000L,
            hasPreviousFrame = true,
            canAttemptSend = true,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 1_000L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = false,
            navRoadDelayMs = 125L,
        )
        assertFalse(sleep8fps.mustRender)
        assertEquals(125L, sleep8fps.idleSleepMs)

        val due10fps = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_100L,
            hasPreviousFrame = true,
            canAttemptSend = true,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 1_000L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = true,
            navRoadDelayMs = 1L,
        )
        assertTrue(due10fps.mustRender)

        // 导航矢量主题施加严格 384_000 独占字节上限，非导航主题与非 FULL_THEME 维持默认上限
        val navCaps = resolveThemeCapabilities(L31Constants.AMAP_NAV_VECTOR_THEME_ID)
        val l31Caps = resolveThemeCapabilities(L31Constants.THEME_ID)
        val legacyCaps = resolveThemeCapabilities("legacy_bmw")
        assertEquals(
            384_000,
            ClusterCompositorEngine.resolveMaxJpegBytesExclusive(ClusterOutputMode.FULL_THEME, navCaps),
        )
        assertEquals(
            JpegBudgetController.DEFAULT_MAX_BYTES_EXCLUSIVE,
            ClusterCompositorEngine.resolveMaxJpegBytesExclusive(ClusterOutputMode.FULL_THEME, l31Caps),
        )
        assertEquals(
            JpegBudgetController.DEFAULT_MAX_BYTES_EXCLUSIVE,
            ClusterCompositorEngine.resolveMaxJpegBytesExclusive(ClusterOutputMode.FULL_THEME, legacyCaps),
        )
        assertEquals(
            JpegBudgetController.DEFAULT_MAX_BYTES_EXCLUSIVE,
            ClusterCompositorEngine.resolveMaxJpegBytesExclusive(ClusterOutputMode.OEM_PIP, navCaps),
        )
    }

    @Test
    fun navRoadTickNeverBypasses250msSendBackoff() {
        val navCaps = resolveThemeCapabilities(L31Constants.AMAP_NAV_VECTOR_THEME_ID)
        val retryAllowedAt = 1_000L + ClusterCompositorEngine.RETRY_BACKOFF_MS // 1_250L

        assertTrue(ClusterCompositorEngine.isInSendBackoff(canAttemptSend = true, nowMs = 1_100L, nextRetryAllowedMs = retryAllowedAt))
        assertFalse(
            ClusterCompositorEngine.isNavRoadTickActive(
                mode = ClusterOutputMode.FULL_THEME,
                caps = navCaps,
                roadAnimationActive = true,
                hasOutputConsumer = true,
                inBackoff = true,
            ),
        )

        // 250ms 退避期内即使传入 navRoadTickDue=true / navRoadDelayMs=100L，绝不提前唤醒或触发渲染
        val duringBackoff = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_100L,
            hasPreviousFrame = true,
            canAttemptSend = true,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = retryAllowedAt,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = true,
            navRoadDelayMs = 100L,
        )
        assertFalse(duringBackoff.mustRender)
        assertFalse(duringBackoff.keepaliveDue)
        assertEquals(150L, duringBackoff.idleSleepMs)

        // 退避期满后恢复唤醒
        assertFalse(ClusterCompositorEngine.isInSendBackoff(canAttemptSend = true, nowMs = retryAllowedAt, nextRetryAllowedMs = retryAllowedAt))
        val afterBackoff = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = retryAllowedAt,
            hasPreviousFrame = true,
            canAttemptSend = true,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = retryAllowedAt,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = true,
            navRoadDelayMs = 1L,
        )
        assertTrue(afterBackoff.mustRender)
        assertTrue(afterBackoff.keepaliveDue)

        // 离线本地预览（canAttemptSend=false）不视作 10010 发送退避，允许 10fps 道路节拍唤醒
        assertFalse(ClusterCompositorEngine.isInSendBackoff(canAttemptSend = false, nowMs = 1_100L, nextRetryAllowedMs = retryAllowedAt))
        val offlinePreview = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_100L,
            hasPreviousFrame = true,
            canAttemptSend = false,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = retryAllowedAt,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = true,
            navRoadDelayMs = 100L,
        )
        assertTrue(offlinePreview.mustRender)
    }

    @Test
    fun navRoadTickZeroWakeWhenParkedZeroSpeedOrNoConsumer() {
        val navTheme = ThemePackage(
            manifest = ThemeManifest(id = L31Constants.AMAP_NAV_VECTOR_THEME_ID, name = "Amap Nav"),
            widgets = emptyList(),
        )
        val navCaps = resolveThemeCapabilities(L31Constants.AMAP_NAV_VECTOR_THEME_ID)
        val navigating = ClusterNavSnapshot(visibleVersion = 1L, mode = NavMode.NAVIGATING)
        val standby = ClusterNavSnapshot(visibleVersion = 1L, mode = NavMode.STANDBY)

        val parked = StandardVehicleState(gear = "P", gearValid = true, speedKmh = 30)
        val zeroSpeedD = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 0)
        val drivingD = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 62)

        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, parked, navigating, allowSimSpeed = false))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, zeroSpeedD, navigating, allowSimSpeed = false))
        assertFalse(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, drivingD, standby, allowSimSpeed = false))
        assertTrue(ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, drivingD, navigating, allowSimSpeed = false))

        // 无消费者（既无有效 10010 推流也无本地预览订阅）-> 非活跃 -> 0 唤醒
        val noConsumerActive = ClusterCompositorEngine.isNavRoadTickActive(
            mode = ClusterOutputMode.FULL_THEME,
            caps = navCaps,
            roadAnimationActive = ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, drivingD, navigating),
            hasOutputConsumer = false,
            inBackoff = false,
        )
        assertFalse(noConsumerActive)
        assertNull(ClusterCompositorEngine.computeNavRoadDelayMs(noConsumerActive, 1_100L, 1_000L))

        val idleSchedule = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_100L,
            hasPreviousFrame = true,
            canAttemptSend = false,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = false,
            navRoadDelayMs = null,
        )
        assertFalse(idleSchedule.mustRender)
        assertEquals(2_000L, idleSchedule.idleSleepMs)

        // 正常行驶 + 有消费者 + 非退避 -> 活跃
        assertTrue(
            ClusterCompositorEngine.isNavRoadTickActive(
                mode = ClusterOutputMode.FULL_THEME,
                caps = navCaps,
                roadAnimationActive = ThemeCanvasRenderer.isNavRoadAnimationActive(navTheme, drivingD, navigating),
                hasOutputConsumer = true,
                inBackoff = false,
            ),
        )
    }

    @Test
    fun navRoadOfflineFallbackActivates10fpsPreviewWithoutBreakingZeroWakeOrOnlineRules() {
        val navTheme = ThemePackage(
            manifest = ThemeManifest(id = L31Constants.AMAP_NAV_VECTOR_THEME_ID, name = "Amap Nav"),
            widgets = emptyList(),
        )
        val navCaps = resolveThemeCapabilities(L31Constants.AMAP_NAV_VECTOR_THEME_ID)
        val navigating = ClusterNavSnapshot(visibleVersion = 1L, mode = NavMode.NAVIGATING)
        val standby = ClusterNavSnapshot(visibleVersion = 1L, mode = NavMode.STANDBY)
        val parkedZeroSpeed = StandardVehicleState(gear = "P", gearValid = true, speedKmh = 0)
        val zeroSpeedD = StandardVehicleState(gear = "D", gearValid = true, speedKmh = 0)

        // 1. 离线未连仪表预览（allowOfflineFallback=true）：P 档 0 km/h + NAVIGATING + 有输出消费者 -> 激活 10fps (100ms)
        val offlineRoadActive = ThemeCanvasRenderer.isNavRoadAnimationActive(
            theme = navTheme,
            state = parkedZeroSpeed,
            navSnapshot = navigating,
            allowSimSpeed = true,
            allowOfflineFallback = true,
        )
        assertTrue(offlineRoadActive)
        assertTrue(
            ThemeCanvasRenderer.isNavRoadAnimationActive(
                theme = navTheme,
                state = parkedZeroSpeed,
                navSnapshot = navigating,
                allowSimSpeed = false,
                allowOfflineFallback = true,
            ),
        )
        assertFalse(
            ThemeCanvasRenderer.isNavRoadAnimationActive(
                theme = navTheme,
                state = parkedZeroSpeed,
                navSnapshot = standby,
                allowSimSpeed = true,
                allowOfflineFallback = true,
            ),
        )

        val offlineTickActive = ClusterCompositorEngine.isNavRoadTickActive(
            mode = ClusterOutputMode.FULL_THEME,
            caps = navCaps,
            roadAnimationActive = offlineRoadActive,
            hasOutputConsumer = true,
            inBackoff = false,
        )
        assertTrue(offlineTickActive)
        val intervalMs = ClusterCompositorEngine.resolveNavRoadTickIntervalMs(targetFps = 20, degraded = false)
        assertEquals(50L, intervalMs)
        val delayMs = ClusterCompositorEngine.computeNavRoadDelayMs(
            navRoadActive = offlineTickActive,
            nextNavRoadTickMs = 1_000L + intervalMs,
            nowMs = 1_000L,
        )
        assertEquals(50L, delayMs)

        val previewSleep = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_000L,
            hasPreviousFrame = true,
            canAttemptSend = false,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = false,
            navRoadDelayMs = delayMs,
        )
        assertFalse(previewSleep.mustRender)
        assertEquals(50L, previewSleep.idleSleepMs)

        val previewDue = ClusterCompositorEngine.evaluateRenderSchedule(
            nowMs = 1_100L,
            hasPreviousFrame = true,
            canAttemptSend = false,
            samplePresenceChanged = false,
            blinkDue = false,
            fingerprintChanged = false,
            motionActive = false,
            lastSendMs = 0L,
            nextRetryAllowedMs = 0L,
            idleSleepCapMs = 2_000L,
            navRoadTickDue = true,
            navRoadDelayMs = 1L,
        )
        assertTrue(previewDue.mustRender)

        // 2. 无输出消费者或处于发送退避期 -> 即使离线回退生效也严格返回 false（零唤醒）
        val noConsumerTick = ClusterCompositorEngine.isNavRoadTickActive(
            mode = ClusterOutputMode.FULL_THEME,
            caps = navCaps,
            roadAnimationActive = offlineRoadActive,
            hasOutputConsumer = false,
            inBackoff = false,
        )
        assertFalse(noConsumerTick)
        assertNull(ClusterCompositorEngine.computeNavRoadDelayMs(noConsumerTick, 1_100L, 1_000L))

        val backoffTick = ClusterCompositorEngine.isNavRoadTickActive(
            mode = ClusterOutputMode.FULL_THEME,
            caps = navCaps,
            roadAnimationActive = offlineRoadActive,
            hasOutputConsumer = true,
            inBackoff = true,
        )
        assertFalse(backoffTick)
        assertNull(ClusterCompositorEngine.computeNavRoadDelayMs(backoffTick, 1_100L, 1_000L))

        // 3. 实车已连 10010（allowOfflineFallback=false）：P 档或 D 档 0 km/h（等红灯）严格返回 false（零空转）
        val onlineParkedActive = ThemeCanvasRenderer.isNavRoadAnimationActive(
            theme = navTheme,
            state = parkedZeroSpeed,
            navSnapshot = navigating,
            allowSimSpeed = false,
            allowOfflineFallback = false,
        )
        assertFalse(onlineParkedActive)
        assertFalse(
            ClusterCompositorEngine.isNavRoadTickActive(
                mode = ClusterOutputMode.FULL_THEME,
                caps = navCaps,
                roadAnimationActive = onlineParkedActive,
                hasOutputConsumer = true,
                inBackoff = false,
            ),
        )

        val onlineRedLightActive = ThemeCanvasRenderer.isNavRoadAnimationActive(
            theme = navTheme,
            state = zeroSpeedD,
            navSnapshot = navigating,
            allowSimSpeed = false,
            allowOfflineFallback = false,
        )
        assertFalse(onlineRedLightActive)
        assertFalse(
            ClusterCompositorEngine.isNavRoadTickActive(
                mode = ClusterOutputMode.FULL_THEME,
                caps = navCaps,
                roadAnimationActive = onlineRedLightActive,
                hasOutputConsumer = true,
                inBackoff = false,
            ),
        )
    }

    @Test
    fun other20fpsBusinessRedrawDoesNotPolluteVisibleFingerprintOrRoadTick() {
        val navSnap = ClusterNavSnapshot(
            visibleVersion = 12L,
            mode = NavMode.NAVIGATING,
            trafficLight = NavTrafficLightData(
                redCountDownSec = 8,
                anchorElapsedMs = 1_000L,
                expiresAtElapsedMs = 20_000L,
            ),
        )
        // 同一秒内多个 50ms/100ms 道路节拍时刻，VisibleFingerprint 保持完全一致（不塞入道路节拍字段）
        val fp1000 = buildFp(navSnapshot = navSnap, nowMs = 1_000L)
        val fp1050 = buildFp(navSnapshot = navSnap, nowMs = 1_050L)
        val fp1100 = buildFp(navSnapshot = navSnap, nowMs = 1_100L)
        val fp1200 = buildFp(navSnapshot = navSnap, nowMs = 1_200L)
        assertEquals(fp1000, fp1050)
        assertEquals(fp1000, fp1100)
        assertEquals(fp1000, fp1200)

        // 其他 20fps 业务重绘在 1_050ms 触发，但道路下次截止点在 1_100ms，未到点不推进截止点也不误判到期
        val nextRoadTickMs = 1_100L
        assertEquals(nextRoadTickMs, ClusterCompositorEngine.advanceNavRoadTickDeadline(nextRoadTickMs, 1_050L, 100L))
        assertEquals(50L, ClusterCompositorEngine.computeNavRoadDelayMs(true, nextRoadTickMs, 1_050L))
    }

    @Test
    fun visibleFingerprintTracksMultiLightSecondaryCountdownAndSafetyAlertValidity() {
        // 主灯字段固定已归零（status=3 黄灯），仅非主灯项（左转红灯）按秒推进
        val multiLightSnap = ClusterNavSnapshot(
            visibleVersion = 20L,
            mode = NavMode.NAVIGATING,
            trafficLight = NavTrafficLightData(
                dir = 2,
                status = 3,
                redCountDownSec = 0,
                greenLastSec = 0,
                anchorElapsedMs = 1_000L,
                expiresAtElapsedMs = 10_000L,
                items = listOf(
                    NavTrafficLightItem(dir = 2, status = 3, redCountDownSec = 0, greenLastSec = 0),
                    NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 5, greenLastSec = 0, waitRound = 1),
                ),
            ),
            safetyAlert = NavSafetyAlertData(
                active = true,
                facilityType = 11,
                distanceMeters = 280,
                limitSpeed = 60,
                updatedAtElapsedMs = 1_000L,
                expiresAtElapsedMs = 8_000L,
                source = NavChannelSource.AIDL,
            ),
        )

        val fpT1000 = buildFp(navSnapshot = multiLightSnap, nowMs = 1_000L)
        val fpT1999 = buildFp(navSnapshot = multiLightSnap, nowMs = 1_999L)
        val fpT2000 = buildFp(navSnapshot = multiLightSnap, nowMs = 2_000L)
        val fpT6000 = buildFp(navSnapshot = multiLightSnap, nowMs = 6_000L) // 非主灯 5s 归零，仅剩黄灯
        val fpT8000 = buildFp(navSnapshot = multiLightSnap, nowMs = 8_000L) // safetyAlert 刚好过期（now == expiresAt）
        val fpT10000 = buildFp(navSnapshot = multiLightSnap, nowMs = 10_000L) // trafficLight 刚好过期（now == expiresAt）

        assertEquals(0, fpT1000.navLightRemainingSec)
        assertNotEquals(0, fpT1000.navTrafficLightItemsHash)
        assertNotEquals(0, fpT1000.navSafetyAlertHash)
        // 同秒内指纹一致
        assertEquals(fpT1000, fpT1999)
        // 非主灯跨秒推进触发指纹变化
        assertNotEquals(fpT1000, fpT2000)
        assertNotEquals(fpT1000.navTrafficLightItemsHash, fpT2000.navTrafficLightItemsHash)
        // 非主灯归零后仅剩黄灯仍非零，但与此前不同
        assertNotEquals(fpT2000, fpT6000)
        assertNotEquals(0, fpT6000.navTrafficLightItemsHash)
        // safetyAlert 在 now == expiresAt 失效归零
        assertNotEquals(fpT6000, fpT8000)
        assertEquals(0, fpT8000.navSafetyAlertHash)
        // trafficLight 在 now == expiresAt 失效归零
        assertNotEquals(fpT8000, fpT10000)
        assertEquals(0, fpT10000.navTrafficLightItemsHash)

        // safetyAlert 内容变更触发指纹变化
        val alertChanged = multiLightSnap.copy(
            safetyAlert = multiLightSnap.safetyAlert!!.copy(distanceMeters = 240),
        )
        assertNotEquals(
            fpT1000.navSafetyAlertHash,
            buildFp(navSnapshot = alertChanged, nowMs = 1_000L).navSafetyAlertHash,
        )

        // 非导航主题必须严格屏蔽 safetyAlert 与多灯 items 指纹
        val l31Fp = buildFp(themeId = L31Constants.THEME_ID, navSnapshot = multiLightSnap, nowMs = 1_000L)
        assertEquals(0, l31Fp.navSafetyAlertHash)
        assertEquals(0, l31Fp.navTrafficLightItemsHash)
    }

    @Test
    fun navContractBoundariesForTrafficLightCameraAndSafetyAlert() {
        // 1. NavSafetyAlertData.isValidAt 边界（含 now == expiresAt 过期）
        val safety = NavSafetyAlertData(
            active = true,
            facilityType = 12,
            distanceMeters = 300,
            limitSpeed = 50,
            updatedAtElapsedMs = 1_000L,
            expiresAtElapsedMs = 5_000L,
            source = NavChannelSource.AIDL,
        )
        assertTrue(safety.isValidAt(4_999L))
        assertFalse(safety.isValidAt(5_000L))
        assertFalse(safety.isValidAt(5_001L))
        assertFalse(safety.copy(active = false).isValidAt(2_000L))
        assertFalse(safety.copy(expiresAtElapsedMs = 0L).isValidAt(2_000L))

        // 2. NavCameraAlertData.isIntervalSpeedCamera & isValidAt 边界
        val camNormal = NavCameraAlertData(
            active = true,
            cameraType = 0,
            distanceMeters = 350,
            limitSpeed = 80,
            expiresAtElapsedMs = 6_000L,
        )
        assertFalse(camNormal.isIntervalSpeedCamera())
        assertTrue(camNormal.isValidAt(5_999L))
        assertFalse(camNormal.isValidAt(6_000L))
        assertFalse(camNormal.copy(active = false).isValidAt(2_000L))
        assertFalse(camNormal.copy(expiresAtElapsedMs = 0L).isValidAt(2_000L))
        assertFalse(camNormal.copy(cameraType = 5).isIntervalSpeedCamera())
        for (kind in 7..9) assertTrue(camNormal.copy(cameraType = kind).isIntervalSpeedCamera())
        assertTrue(camNormal.copy(intervalDistance = 5_000).isIntervalSpeedCamera())
        assertTrue(camNormal.copy(averageSpeed = 92).isIntervalSpeedCamera())

        // 3. NavTrafficLightData：isExpiredAt / itemRemainingSec / effectiveLightRemainingSec / hasAnyActiveItem
        val redItem1 = NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 10, greenLastSec = 99, waitRound = 1)
        val redItem4 = NavTrafficLightItem(dir = 1, status = 4, redCountDownSec = 8, greenLastSec = 77, waitRound = 2)
        val greenItem2 = NavTrafficLightItem(dir = 2, status = 2, redCountDownSec = 88, greenLastSec = 6, waitRound = 0)
        val yellowItem3 = NavTrafficLightItem(dir = 3, status = 3, redCountDownSec = 5, greenLastSec = 5, waitRound = 1)
        val offItem0 = NavTrafficLightItem(dir = 2, status = 0, redCountDownSec = 12, greenLastSec = 12)
        val unknownSingleRed = NavTrafficLightItem(dir = 2, status = -1, redCountDownSec = 7, greenLastSec = 0)
        val unknownSingleGreen = NavTrafficLightItem(dir = 2, status = -1, redCountDownSec = 0, greenLastSec = 4)
        val unknownConflict = NavTrafficLightItem(dir = 2, status = -1, redCountDownSec = 7, greenLastSec = 4)

        val light = NavTrafficLightData(
            dir = 2,
            status = 2,
            redCountDownSec = 99,
            greenLastSec = 6,
            anchorElapsedMs = 1_000L,
            expiresAtElapsedMs = 10_000L,
            items = listOf(redItem1, redItem4, greenItem2, yellowItem3, offItem0),
        )
        assertFalse(light.isExpiredAt(9_999L))
        assertTrue(light.isExpiredAt(10_000L))
        assertTrue(light.copy(expiresAtElapsedMs = 0L).isExpiredAt(1_000L))

        // 红灯 status=1/4 仅取 redCountDownSec；绿灯 status=2 仅取 greenLastSec；黄灯 3 / 灭灯 0 恒返回 0
        assertEquals(10, light.itemRemainingSec(redItem1, 500L)) // now < anchor 钳位为 0s 扣减
        assertEquals(8, light.itemRemainingSec(redItem1, 3_000L))
        assertEquals(6, light.itemRemainingSec(redItem4, 3_000L))
        assertEquals(4, light.itemRemainingSec(greenItem2, 3_000L))
        assertEquals(0, light.itemRemainingSec(greenItem2, 7_000L)) // 归零不猜下一灯色
        assertEquals(0, light.itemRemainingSec(yellowItem3, 3_000L))
        assertEquals(0, light.itemRemainingSec(offItem0, 3_000L))
        assertEquals(5, light.itemRemainingSec(unknownSingleRed, 3_000L))
        assertEquals(2, light.itemRemainingSec(unknownSingleGreen, 3_000L))
        assertEquals(0, light.itemRemainingSec(unknownConflict, 3_000L))
        // now == expiresAt 过期全部返回 0
        assertEquals(0, light.itemRemainingSec(redItem1, 10_000L))

        // effectiveLightRemainingSec 与 ClusterNavSnapshot 委托一致性
        assertEquals(4, light.effectiveLightRemainingSec(3_000L))
        assertEquals(4, ClusterNavSnapshot(trafficLight = light).effectiveLightRemainingSec(3_000L))
        assertEquals(0, light.effectiveLightRemainingSec(10_000L))
        assertEquals(0, ClusterNavSnapshot(trafficLight = light).effectiveLightRemainingSec(10_000L))
        assertEquals(0, light.copy(status = 3, redCountDownSec = 10, greenLastSec = 10).effectiveLightRemainingSec(2_000L))

        // hasAnyActiveItem：过期为 false；仅剩黄灯仍为 true；全归零/灭灯为 false；无 items 走主字段
        assertTrue(light.hasAnyActiveItem(3_000L))
        assertFalse(light.hasAnyActiveItem(10_000L))
        assertTrue(light.copy(items = listOf(yellowItem3)).hasAnyActiveItem(3_000L))
        assertFalse(light.copy(items = listOf(offItem0)).hasAnyActiveItem(3_000L))
        assertFalse(light.copy(items = listOf(greenItem2)).hasAnyActiveItem(7_000L))
        assertTrue(light.copy(items = emptyList(), status = 3, redCountDownSec = 0, greenLastSec = 0).hasAnyActiveItem(3_000L))
        assertFalse(light.copy(items = emptyList(), status = 2, greenLastSec = 2).hasAnyActiveItem(3_000L))
    }

    @Test
    fun declarativeSafetyTopBarDefaultsOffAndPreservesScratchPartialRedrawSavings() {
        // 默认不对传统/V2 声明式主题强盖 45 灯黑条顶栏
        assertEquals(30, ClusterCompositorEngine.DEFAULT_DYNAMIC_FPS)
        assertEquals(60, ClusterCompositorEngine.MAX_DYNAMIC_FPS)
        assertFalse(ClusterCompositorEngine.DEFAULT_SHOW_SAFETY_OVERLAY)

        // 关闭开关时，无论全帧、脏区或 scratch 状态，均不得重绘声明式安全顶栏
        assertFalse(
            ClusterCompositorEngine.shouldRedrawDeclarativeSafetyTopBar(
                showSafetyOverlay = false,
                damageFull = true,
                safetyTopBarDirty = true,
                scratch = false,
            ),
        )
        assertFalse(
            ClusterCompositorEngine.shouldRedrawDeclarativeSafetyTopBar(
                showSafetyOverlay = false,
                damageFull = false,
                safetyTopBarDirty = true,
                scratch = true,
            ),
        )

        // 开启开关 + scratch 局部增量路径：顶栏未脏且非全帧时不重绘顶栏，保留局部重绘收益
        assertFalse(
            ClusterCompositorEngine.shouldRedrawDeclarativeSafetyTopBar(
                showSafetyOverlay = true,
                damageFull = false,
                safetyTopBarDirty = false,
                scratch = true,
            ),
        )
        // 顶栏脏、全帧或非 scratch 路径时必须重绘顶栏
        assertTrue(
            ClusterCompositorEngine.shouldRedrawDeclarativeSafetyTopBar(
                showSafetyOverlay = true,
                damageFull = false,
                safetyTopBarDirty = true,
                scratch = true,
            ),
        )
        assertTrue(
            ClusterCompositorEngine.shouldRedrawDeclarativeSafetyTopBar(
                showSafetyOverlay = true,
                damageFull = true,
                safetyTopBarDirty = false,
                scratch = true,
            ),
        )
        assertTrue(
            ClusterCompositorEngine.shouldRedrawDeclarativeSafetyTopBar(
                showSafetyOverlay = true,
                damageFull = false,
                safetyTopBarDirty = false,
                scratch = false,
            ),
        )

        // 安全顶栏输入指纹：屏蔽车速/功率/SOC 等非顶栏字段，仅对顶栏可见输入敏感
        val baseState = StandardVehicleState(
            speedKmh = 30,
            powerPct = 10,
            soc = 80,
            gear = "D",
            gearValid = true,
            clockText = "09:21",
            activeLamps = listOf("low_beam"),
        )
        val baseKey = ClusterCompositorEngine.buildSafetyTopBarKey(baseState, showAllIcons = false, iconProviderHash = 7)
        val onlySpeedChanged = ClusterCompositorEngine.buildSafetyTopBarKey(
            baseState.copy(speedKmh = 95, powerPct = 42, soc = 75, curPage = 3),
            showAllIcons = false,
            iconProviderHash = 7,
        )
        assertEquals(baseKey, onlySpeedChanged)

        assertNotEquals(
            baseKey,
            ClusterCompositorEngine.buildSafetyTopBarKey(
                baseState.copy(activeLamps = listOf("low_beam", "seat_belt")),
                showAllIcons = false,
                iconProviderHash = 7,
            ),
        )
        assertNotEquals(
            baseKey,
            ClusterCompositorEngine.buildSafetyTopBarKey(baseState, showAllIcons = true, iconProviderHash = 7),
        )
        assertNotEquals(
            baseKey,
            ClusterCompositorEngine.buildSafetyTopBarKey(baseState.copy(gear = "R"), showAllIcons = false, iconProviderHash = 7),
        )
        assertNotEquals(
            baseKey,
            ClusterCompositorEngine.buildSafetyTopBarKey(baseState.copy(clockText = "09:22"), showAllIcons = false, iconProviderHash = 7),
        )
        assertNotEquals(
            baseKey,
            ClusterCompositorEngine.buildSafetyTopBarKey(baseState.copy(hdcState = 2), showAllIcons = false, iconProviderHash = 7),
        )
        assertNotEquals(
            baseKey,
            ClusterCompositorEngine.buildSafetyTopBarKey(baseState.copy(adasCollisionState = 3), showAllIcons = false, iconProviderHash = 7),
        )
        assertNotEquals(
            baseKey,
            ClusterCompositorEngine.buildSafetyTopBarKey(baseState, showAllIcons = false, iconProviderHash = 8),
        )
    }
}
