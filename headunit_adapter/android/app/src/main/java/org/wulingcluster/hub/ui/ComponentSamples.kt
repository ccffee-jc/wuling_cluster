package org.wulingcluster.hub.ui

import org.wulingcluster.hub.themeVehicleModels
import org.wulingcluster.protocol.Xg10Protocol
import org.wulingcluster.sdk.*
import org.wulingcluster.theme.NavCarSignals

internal enum class NavigationPreview(val label: String) {
    NAVIGATION("路线导航"), CRUISE("道路巡航"), INTERVAL("区间测速"), EXPIRED("提醒过期"), IDLE("无导航")
}

internal enum class PreviewWarning(val label: String) {
    ALL("全部预警"), TAKEOVER("接管"), REAR("后碰撞"), DEPARTURE("车道偏离")
}

internal data class AssistPreview(
    val targetType: Int = 3,
    val targetColor: Int = 1,
    val laneChange: Int = 1,
    val warning: PreviewWarning = PreviewWarning.ALL,
)

/** 仅供主题编辑器预览，独立于实车数据源及主题文件。 */
internal object ComponentSamples {
    // 静态画布固定在闪烁亮相，避免进入编辑器时碰巧看不到变道指示。
    val models = themeVehicleModels.keys.toList()
    const val PREVIEW_TIME_MS = 60_000L
    const val ASSIST = 4
    const val ASSIST_WARNING = 5
    private val lampBits = Xg10Protocol.lampsFor("F510S").associateBy { it.key }
    private val eq100Lamps = Xg10Protocol.lampsFor("EQ100").map { it.key }.toSet()

    fun supportsLamp(model: String, key: String) = when (model) {
        "EQ100" -> key in eq100Lamps
        else -> key != "hdc" || model == "F510S" || model == "F410S"
    }

    fun nav(now: Long, preview: NavigationPreview = NavigationPreview.NAVIGATION): ClusterNavSnapshot {
        if (preview == NavigationPreview.IDLE) return ClusterNavSnapshot.EMPTY
        val expiry = now + 60_000L
        val source = NavChannelSource.DEMO
        if (preview == NavigationPreview.CRUISE || preview == NavigationPreview.EXPIRED) {
            val deadline = if (preview == NavigationPreview.EXPIRED) now else expiry
            return ClusterNavSnapshot(
                mode = NavMode.CRUISE, isDemo = true, isSimulation = true, visibleVersion = 2,
                guide = NavGuideData(curRoadName = "沿江南路", limitedSpeed = 60,
                    updatedAtElapsedMs = now, expiresAtElapsedMs = expiry, source = source),
                trafficLight = NavTrafficLightData(
                    dir = 2, status = 2, greenLastSec = 18, anchorElapsedMs = now,
                    items = listOf(
                        NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 26),
                        NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 18),
                        NavTrafficLightItem(dir = 3, status = 3),
                        NavTrafficLightItem(dir = 4, status = 1, redCountDownSec = 120, waitRound = 2),
                    ), expiresAtElapsedMs = deadline, source = source,
                ),
                camera = NavCameraAlertData(active = true, cameraType = 3, distanceMeters = 160,
                    cameraName = "人行道拍照", breakRuleSubTypes = listOf(15), updatedAtElapsedMs = now,
                    expiresAtElapsedMs = deadline, source = source),
            )
        }
        val interval = preview == NavigationPreview.INTERVAL
        return ClusterNavSnapshot(
            mode = NavMode.NAVIGATING, isDemo = true, isSimulation = true,
            sourceEpoch = 1, routeEpoch = 1, visibleVersion = 1,
            guide = NavGuideData(
                curRoadName = "滨江快速路", nextRoadName = "湖滨大道", nextNextRoadName = "湖滨东路",
                newTurnIcon = 3, turnIcon = 3, nextNextTurnIcon = 2,
                segRemainDis = 320, nextSegRemainDis = 180, nextRoadProgressPercent = 62,
                routeRemainDis = 12_600, routeRemainTime = 1080, routeAllDis = 20_000,
                etaText = "09:39", exitNameInfo = "12B", sapaName = "绿洲服务区", sapaDist = 3200,
                limitedSpeed = 80, routeRemainTrafficLightNum = 5, endPoiName = "湖滨公园",
                updatedAtElapsedMs = now, expiresAtElapsedMs = expiry, source = source,
            ),
            lanes = NavLaneData(
                enabled = true,
                items = listOf(NavLaneItem(0, 1), NavLaneItem(1, 0), NavLaneItem(2, 0), NavLaneItem(3, 3, true)),
                updatedAtElapsedMs = now, expiresAtElapsedMs = expiry, source = source,
            ),
            trafficLight = NavTrafficLightData(
                dir = 3, status = 2, greenLastSec = 28,
                items = listOf(NavTrafficLightItem(dir = 3, status = 2, greenLastSec = 28)),
                anchorElapsedMs = now, expiresAtElapsedMs = expiry, source = source,
            ),
            camera = NavCameraAlertData(
                active = true, cameraType = if (interval) 8 else 0, distanceMeters = 160, limitSpeed = 80,
                averageSpeed = if (interval) 68 else 0, intervalDistance = if (interval) 2000 else 0,
                updatedAtElapsedMs = now, expiresAtElapsedMs = expiry, source = source,
            ),
            tmc = NavTmcData(
                enabled = true, totalDistance = 20_000, remainDistance = 12_600, finishDistance = 7400,
                items = listOf(NavTmcItem(1, 8600, .43f), NavTmcItem(2, 2600, .13f),
                    NavTmcItem(3, 1400, .07f), NavTmcItem(1, 7400, .37f)),
                updatedAtElapsedMs = now, expiresAtElapsedMs = expiry, source = source,
            ),
        )
    }

    val music: L31MusicDataSource = object : L31MusicDataSource {
        private val state = L31MusicRenderState(
            snapshot = L31MusicSnapshot(
                title = "曲目名称示例", artist = "歌手名称示例", hasTrack = true,
                playbackState = L31MusicSnapshot.PLAYBACK_PAUSED,
                positionMs = 90_000L, durationMs = 225_000L, bridgeAvailable = true,
                sourcePkg = "local.preview", lyricsRevision = 1L,
            ),
            lyrics = listOf(
                L31LyricLine(80_000L, "上一行歌词示例"),
                L31LyricLine(89_000L, "当前歌词高亮预览"),
                L31LyricLine(94_000L, "下一行歌词示例"),
            ),
            stateVersion = 1L,
        )

        override fun snapshotMusic() = state
        override fun musicStateVersion() = state.stateVersion
    }

    fun vehicle(
        base: StandardVehicleState, model: String, mode: String, scenario: Int, bodyWord: Int,
        preview: AssistPreview = AssistPreview(),
    ): StandardVehicleState {
        val drivingAssist = scenario == ASSIST || scenario == ASSIST_WARNING
        fun show(kind: PreviewWarning) = scenario == ASSIST_WARNING &&
            (preview.warning == PreviewWarning.ALL || preview.warning == kind)
        val takeover = show(PreviewWarning.TAKEOVER)
        val cruise = scenario == 1 || drivingAssist
        val warning = scenario == 2
        val charging = scenario == 3
        val eq100 = model == "EQ100"
        val yunhai = model == "F410S"
        val parking = ParkingRadar.supports(model) && scenario == 0 && base.gear == "R" && base.speedKmh < 3
        val hybrid = !eq100 && base.powertrain == "PHEV"
        val lamps = (base.activeLamps + when (scenario) {
            1, ASSIST, ASSIST_WARNING -> listOf("hv_ready")
            2 -> listOf("tire_pressure", "adas_collision")
            3 -> listOf("charging_line", "charging_status")
            else -> emptyList()
        }).distinct().filter { supportsLamp(model, it) }
        val collision = if ("adas_collision" in lamps) 1 else 0
        val hdc = if ("hdc" in lamps) 1 else 0
        val yellowBrake = "brake_system" in lamps
        val assist = if (DriverAssistState.supports(model)) {
            // 按 DriverAssistState 的位域构造，确保车道、跟车和巡航文字来自同一组原字。
            var speed = collision.toLong()
            var lanes = 0L
            if (cruise) {
                val indicator = if (drivingAssist) 4L else 2L
                speed = speed or (1L shl 5) or (90L shl 8) or (3L shl 16) or
                    (indicator shl 19) or (17L shl 24)
                val type = if (drivingAssist) preview.targetType.coerceIn(0, 7) else 1
                val color = if (drivingAssist && type != 5) preview.targetColor.coerceIn(0, 4) else 1
                lanes = (1L shl 2) or (1L shl 5) or (2L shl 8) or (1L shl 11) or
                    (3L shl 14) or (type.toLong() shl 16) or (color.toLong() shl 20)
            }
            if (scenario == ASSIST) {
                speed = speed or (2L shl 29)
                lanes = lanes or preview.laneChange.coerceIn(0, 2).toLong()
            }
            if (takeover) speed = speed or (2L shl 22)
            if (show(PreviewWarning.REAR)) speed = speed or (1L shl 3)
            if (!eq100 && show(PreviewWarning.DEPARTURE)) lanes = lanes or (1L shl 28)
            DriverAssistState(speed, lanes, chargingPage = if (charging) 3 else 0)
        } else null
        var word1 = 0L
        var word2 = if (charging && hybrid) (2L shl 17) or (1L shl 20) else 0L
        for (key in lamps) {
            val lamp = lampBits[key] ?: continue
            when (lamp.word) {
                1 -> word1 = word1 or (1L shl lamp.bit)
                2 -> word2 = word2 or (1L shl lamp.bit)
            }
        }
        val kw = if (charging || parking) 0 else base.powerKw
        return base.copy(
            vehicleFresh = true, allowDisp = true, dispMode = 2, animDone = true,
            uptimeMs = PREVIEW_TIME_MS, frameSequence = 1200L, frameFlags = 0,
            powerRaw = if (yunhai && charging) 1086 else ((if (eq100) 4100 else 1020) + 10 * kw).coerceIn(0, 0x7FFF),
            avgFuelRaw = if (hybrid) 52 else null,
            avgElectricRaw = when { eq100 -> null; yunhai -> 643; else -> 143 },
            combinedFuelRaw = if (yunhai && hybrid) 47 else null,
            chargeMinutesRemaining = if (yunhai && charging) 84 else null,
            motorSpeedRpm = if (eq100) (if (charging || parking) 0 else 3200) else null,
            batteryVoltageV = if (eq100) 396 else null,
            batteryCurrentA = if (eq100) (if (charging) -17 else kw * 1000 / 396) else null,
            separateSpeedLimitKmh = if (eq100 && cruise) 90 else null,
            parkingRadar = if (parking) ParkingRadar(0x482DA291L, 75, 38, "R", 75, 38) else null,
            pageStatusWord = if (eq100) base.curPage.toLong().takeIf { it in 0L..2L } else base.curPage.toLong() shl 1,
            soundWord = 0L, soundWordHigh = 0L, soundWordExtra = if (eq100) 0L else null,
            soundProcessingSkipped = if (eq100 || yunhai) false else null,
            instrumentMonth = 12, instrumentDay = 28, instrumentSecond = 4,
            mcuVersionMajor = if (eq100) null else 1, mcuVersionMinor = if (eq100) null else 2,
            swVersion = "DEMO-" + model,
            modelId = model, driveMode = mode, powertrainCode = if (hybrid) 1 else 0,
            powertrain = if (hybrid) "PHEV" else "EV",
            hevOdoKm = if (hybrid) base.hevOdoKm else 0L,
            fuelRangeKm = if (hybrid) base.fuelRangeKm else 0,
            fuelBars = when {
                !hybrid -> 0
                warning -> 12
                else -> base.fuelBars
            },
            carBodyWord = NavCarSignals.visibleWord(model, bodyWord),
            gear = if (charging) "P" else base.gear,
            speedKmh = if (charging) 0 else base.speedKmh,
            powerKw = kw,
            powerPct = if (charging || parking) 0 else base.powerPct,
            activeLamps = lamps, hdcState = hdc, brakeYellowActive = yellowBrake,
            lampWord1 = word1, lampWord2 = word2,
            driverAssist = assist, adasCollisionState = collision,
            faultPopupId = when {
                !warning -> 0
                eq100 -> 3
                else -> 6
            },
            adasPopupId = when {
                warning -> 2
                takeover -> 6
                eq100 && show(PreviewWarning.DEPARTURE) -> 40
                else -> 0
            },
            tireKpa = if (warning) intArrayOf(182, 238, 242, 245) else base.tireKpa,
            tireAlert = if (warning) intArrayOf(1, 0, 0, 0) else base.tireAlert,
        )
    }
}
