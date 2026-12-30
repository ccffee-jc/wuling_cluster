package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

enum class ComponentGroup(val label: String) {
    SAFETY("安全"), VEHICLE("车辆"), NAV("导航"), MEDIA("音乐"), INFO("日期和行程"), GAUGE("仪表")
}

/** Stable component keys are persisted in V2 layouts. Labels and editor sizes can change independently. */
enum class ClusterComponent(
    val group: ComponentGroup, val label: String, val width: Int, val height: Int,
) {
    CRUISE(ComponentGroup.SAFETY, "巡航工作灯与设定速度", 100, 160),
    ALERTS(ComponentGroup.SAFETY, "车辆及驾驶辅助中文提示", 520, 120),
    INDICATOR(ComponentGroup.SAFETY, "原厂多状态指示灯", 64, 64),
    TIRE_STATUS(ComponentGroup.SAFETY, "四轮胎压与异常告警", 352, 210),
    DRIVER_ASSIST(ComponentGroup.SAFETY, "驾驶辅助与跟车状态", 400, 200),
    SAFETY_BAR(ComponentGroup.SAFETY, "安全顶栏", 1280, 104),
    CAR(ComponentGroup.VEHICLE, "车型车模与门灯联动", 200, 272),
    POWER_STATE(ComponentGroup.VEHICLE, "行驶就绪与动力状态", 264, 76),
    ENERGY(ComponentGroup.VEHICLE, "电量与燃油信息", 320, 132),
    RANGE(ComponentGroup.VEHICLE, "综合续航", 220, 66),
    CHARGING(ComponentGroup.VEHICLE, "充电状态", 260, 76),
    NAVIGATION(ComponentGroup.NAV, "官方导航全景", 520, 314),
    MAP_FULLBLEED(ComponentGroup.NAV, "全幅自绘地图", 1280, 480),
    NAV_TURN(ComponentGroup.NAV, "路口转向与出口", 496, 100),
    NAV_LANES(ComponentGroup.NAV, "道路与车道引导", 496, 126),
    NAV_LIMIT(ComponentGroup.NAV, "导航限速牌", 56, 56),
    NAV_LIGHT(ComponentGroup.NAV, "红绿灯倒计时", 152, 96),
    NAV_EVENTS(ComponentGroup.NAV, "电子眼与安全提醒", 216, 36),
    NAV_TRIP(ComponentGroup.NAV, "剩余里程时间与预计到达", 336, 36),
    NAV_TRAFFIC(ComponentGroup.NAV, "分段路况", 228, 24),
    NAV_SERVICE(ComponentGroup.NAV, "沿途服务区", 240, 33),
    NAV_ROAD(ComponentGroup.NAV, "当前道路", 264, 44),
    MUSIC(ComponentGroup.MEDIA, "音乐播放卡片", 460, 196),
    COVER(ComponentGroup.MEDIA, "专辑封面", 144, 144),
    TRACK(ComponentGroup.MEDIA, "曲名与歌手", 296, 76),
    LYRICS(ComponentGroup.MEDIA, "同步歌词", 420, 94),
    MUSIC_PROGRESS(ComponentGroup.MEDIA, "播放进度与时长", 300, 50),
    DATE(ComponentGroup.INFO, "日期", 126, 38),
    TRIP(ComponentGroup.INFO, "行程卡片", 304, 156),
    NEEDLE(ComponentGroup.GAUGE, "动态指针", 280, 280),
    TRAIL(ComponentGroup.GAUGE, "弧形拖尾", 280, 280),
    SEGMENTS(ComponentGroup.GAUGE, "分段电量条", 300, 22),
    POWER_RAIL(ComponentGroup.GAUGE, "驱动与回收双向功率条", 280, 54),
    ASSIST_ROAD(ComponentGroup.VEHICLE, "智驾道路、车模与跟车距离", 496, 120),
    FRONT_TARGET(ComponentGroup.VEHICLE, "前方目标自动识别图标", 64, 64),
    ROAD_MESSAGES(ComponentGroup.SAFETY, "路面中文提示与充电提醒", 496, 48),
    TAKEOVER(ComponentGroup.SAFETY, "接管提醒方向盘", 64, 52),
    REAR_WARNING(ComponentGroup.SAFETY, "后碰撞预警", 56, 42),
    LANE_DEPARTURE(ComponentGroup.SAFETY, "车道偏离告警", 56, 42),
    LANE_CHANGE(ComponentGroup.SAFETY, "辅助变道指示", 56, 48),
    NAV_BACKDROP(ComponentGroup.VEHICLE, "官方导航背景与分隔线", 1280, 480),
    NAV_LEFT_WING(ComponentGroup.VEHICLE, "官方左翼车速、功率与巡航", 380, 376),
    NAV_RIGHT_WING(ComponentGroup.VEHICLE, "官方右翼能源与续航", 380, 126),
    NAV_BAY(ComponentGroup.MEDIA, "官方智能副舱（音乐、行程、胎压）", 304, 220),
    NAV_ODO(ComponentGroup.INFO, "官方总里程与小计", 520, 32),
    NAV_TOP_BAR(ComponentGroup.SAFETY, "官方三态安全顶栏", 1280, 104),

    // Optional enhanced components. They are independent nodes so the official components above
    // keep their original defaults and can coexist with (or be replaced by) these variants.
    SAFETY_TOP_BAR_CUSTOM(ComponentGroup.SAFETY, "三态安全顶栏改", 1280, 104),
    NAV_BAY_FIVE_LINE(ComponentGroup.MEDIA, "官方智能副舱改五行", 345, 385),
    NAV_ODO_FOUR_ITEM(ComponentGroup.INFO, "里程四项版", 520, 32);

    val isMeter get() = this == NEEDLE || this == TRAIL || this == SEGMENTS
    val usesRoad get() = this == NAVIGATION || this == NAV_LANES || this == MAP_FULLBLEED || this == ASSIST_ROAD
    internal val isOfficialRoad get() = when (this) {
        NAVIGATION, NAV_LANES, ASSIST_ROAD, FRONT_TARGET, ROAD_MESSAGES,
        TAKEOVER, REAR_WARNING, LANE_DEPARTURE, LANE_CHANGE -> true
        else -> false
    }
    internal val isOfficialWing get() = when (this) {
        NAV_BACKDROP, NAV_LEFT_WING, NAV_RIGHT_WING, NAV_BAY, NAV_ODO, NAV_TOP_BAR,
        SAFETY_TOP_BAR_CUSTOM, NAV_BAY_FIVE_LINE, NAV_ODO_FOUR_ITEM -> true
        else -> false
    }
    internal val isSafetyTopBarNode get() = this == NAV_TOP_BAR || this == SAFETY_TOP_BAR_CUSTOM
    internal val isNavBayNode get() = this == NAV_BAY || this == NAV_BAY_FIVE_LINE

    /** 自绘视觉默认注册 key（布局未显式写 `visual` 时回退；旧主题包兼容）。 */
    val defaultVisualKey: String
        get() = when (this) {
            MAP_FULLBLEED -> "nav.fullbleed"
            else -> ""
        }
    val usesCar get() = this == CAR || usesRoad

    fun create(id: String, canvasWidth: Int, canvasHeight: Int): ThemeWidget {
        val scale = minOf(1f, canvasWidth.toFloat() / width, canvasHeight.toFloat() / height)
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        val source = when (this) {
            SEGMENTS -> "soc"
            NEEDLE, TRAIL -> "speed_kmh"
            POWER_RAIL -> "power_pct"
            else -> ""
        }
        // Official parts snap to their original positions only on the native canvas.
        val native = canvasWidth == 1280 && canvasHeight == 480
        val x = when {
            native && this == NAV_LEFT_WING -> 0
            native && this == NAV_RIGHT_WING -> 900
            native && this == NAV_BAY -> 936
            native && this == NAV_BAY_FIVE_LINE -> 925
            else -> (canvasWidth - w) / 2
        }
        val y = when {
            this == SAFETY_BAR || this == NAV_TOP_BAR || this == SAFETY_TOP_BAR_CUSTOM -> 0
            native && (this == NAV_LEFT_WING || this == NAV_RIGHT_WING || this == NAVIGATION) -> 104
            native && (this == NAV_ODO || this == NAV_ODO_FOUR_ITEM) -> 418
            native && this == NAV_BAY -> 230
            native && this == NAV_BAY_FIVE_LINE -> 65
            else -> (canvasHeight - h) / 2
        }
        return ThemeWidget(
            id, label, WidgetType.INSTRUMENT, x, y, w, h,
            component = this, binding = source, modeTint = this == TRAIL || this == NEEDLE,
            topSafety = group == ComponentGroup.SAFETY || this == NAV_LEFT_WING,
            locked = this == NAV_BACKDROP,
            zIndex = when (this) {
                NAV_BACKDROP -> 0
                ALERTS, ROAD_MESSAGES, TAKEOVER, REAR_WARNING, LANE_DEPARTURE, LANE_CHANGE -> 100
                SAFETY_BAR, NAV_TOP_BAR, SAFETY_TOP_BAR_CUSTOM -> 40
                else -> 10
            },
            lampKey = if (this == INDICATOR) "brake_system" else "",
        )
    }
}

internal val ThemeWidget.isSafetyLamp: Boolean
    get() = type == WidgetType.LAMP || component == ClusterComponent.INDICATOR ||
        component == ClusterComponent.SAFETY_BAR || component == ClusterComponent.CRUISE ||
        component == ClusterComponent.ALERTS || component == NAV_TOP_BAR || component == SAFETY_TOP_BAR_CUSTOM || component == TAKEOVER ||
        component == REAR_WARNING || component == LANE_DEPARTURE || component == LANE_CHANGE ||
        component == ROAD_MESSAGES

/** Each mode has a distinct tint, including the case-sensitive economy variants. */
internal fun StandardVehicleState.modeAccent(fallback: Int): Int = when (driveModeDisplay) {
    DriveModeDisplay.ECO -> if (themeDark) 0xFF42DBA1.toInt() else 0xFF08764D.toInt()
    DriveModeDisplay.ECO_PLUS -> if (themeDark) 0xFF9FDF56.toInt() else 0xFF4F7400.toInt()
    DriveModeDisplay.SPORT -> if (themeDark) 0xFFFF795E.toInt() else 0xFFBF351B.toInt()
    DriveModeDisplay.PERSONAL -> if (themeDark) 0xFFC59BFF.toInt() else 0xFF7347A9.toInt()
    else -> fallback
}

internal fun instrumentDate(): String {
    val today = java.time.LocalDate.now()
    return "%02d/%02d".format(java.util.Locale.ROOT, today.monthValue, today.dayOfMonth)
}

internal fun ClusterComponent.changed(a: StandardVehicleState, b: StandardVehicleState): Boolean {
    if (a.modelId != b.modelId) return true
    if ((group == ComponentGroup.NAV || isOfficialRoad || isOfficialWing) &&
        a.driveModeDisplay.paletteKey != b.driveModeDisplay.paletteKey) return true
    return when (this) {
        NAVIGATION, NAV_LANES, ASSIST_ROAD, ROAD_MESSAGES ->
            (usesRoad && CAR.changed(a, b)) || a.faultPopupId != b.faultPopupId ||
                a.adasPopupId != b.adasPopupId || NavAssistDisplay.resolve(a) != NavAssistDisplay.resolve(b) ||
                NavRoadMessages.chargingFallbackId(a) != NavRoadMessages.chargingFallbackId(b) ||
                (usesRoad && (a.speedKmh != b.speedKmh || a.gear != b.gear || a.gearValid != b.gearValid))
        FRONT_TARGET -> {
            val prev = NavAssistDisplay.resolve(a)
            val next = NavAssistDisplay.resolve(b)
            prev.targetType != next.targetType || prev.targetColor != next.targetColor
        }
        TAKEOVER -> NavAssistDisplay.takeoverFor(a) != NavAssistDisplay.takeoverFor(b)
        LANE_DEPARTURE -> NavAssistDisplay.resolve(a).laneDeparture != NavAssistDisplay.resolve(b).laneDeparture
        LANE_CHANGE -> NavAssistDisplay.resolve(a).laneChange != NavAssistDisplay.resolve(b).laneChange
        REAR_WARNING -> NavAssistDisplay.resolve(a).rearCollision != NavAssistDisplay.resolve(b).rearCollision
        NAV_LEFT_WING -> a.speedKmh != b.speedKmh || POWER_RAIL.changed(a, b) ||
            CRUISE.changed(a, b) || TAKEOVER.changed(a, b)
        NAV_TOP_BAR, SAFETY_TOP_BAR_CUSTOM -> SAFETY_BAR.changed(a, b) || a.driveModeDisplay != b.driveModeDisplay
        NAV_BAY, NAV_BAY_FIVE_LINE -> TRIP.changed(a, b) || TIRE_STATUS.changed(a, b) || ALERTS.changed(a, b)
        NAV_ODO -> TRIP.changed(a, b)
        NAV_ODO_FOUR_ITEM -> TRIP.changed(a, b) || a.evRangeKm != b.evRangeKm || a.fuelRangeKm != b.fuelRangeKm
        NAV_RIGHT_WING -> ENERGY.changed(a, b)
        CAR, MAP_FULLBLEED ->
            NavCarSignals.visibleWord(a.modelId, a.carBodyWord) != NavCarSignals.visibleWord(b.modelId, b.carBodyWord) ||
                (usesRoad && (a.speedKmh != b.speedKmh || a.gear != b.gear || a.gearValid != b.gearValid))
        CRUISE -> a.driverAssist != b.driverAssist
        ALERTS -> a.faultPopupId != b.faultPopupId || a.adasPopupId != b.adasPopupId ||
            L31AuroraWingLogic.panelAlerts(a) != L31AuroraWingLogic.panelAlerts(b)
        DRIVER_ASSIST -> a.driverAssist != b.driverAssist || a.adasPopupId != b.adasPopupId
        INDICATOR, SAFETY_BAR -> a.lampStripChanged(b) || a.autoHighBeamMode != b.autoHighBeamMode ||
            a.gear != b.gear || a.gearValid != b.gearValid || a.clockText != b.clockText ||
            a.brakeYellowActive != b.brakeYellowActive || a.unknownLampState != b.unknownLampState
        TIRE_STATUS -> a.tireDataChanged(b) || a.hasLamp("tire_pressure") != b.hasLamp("tire_pressure")
        POWER_STATE -> a.driveMode != b.driveMode || a.powertrain != b.powertrain ||
            a.hybridMode != b.hybridMode || a.driveStatusText() != b.driveStatusText()
        ENERGY, RANGE -> a.evRangeKm != b.evRangeKm || a.fuelRangeKm != b.fuelRangeKm ||
            a.soc != b.soc || a.fuelBars != b.fuelBars || a.fuelIndicator != b.fuelIndicator ||
            a.powertrain != b.powertrain || a.hybridMode != b.hybridMode
        CHARGING -> a.driverAssist?.chargingPage != b.driverAssist?.chargingPage ||
            a.lampStripChanged(b) || a.soc != b.soc
        TRIP -> a.odoKm != b.odoKm || a.hevOdoKm != b.hevOdoKm || a.tripKm != b.tripKm ||
            a.powertrain != b.powertrain
        POWER_RAIL -> a.powerKw != b.powerKw || a.powerPct != b.powerPct
        else -> false
    }
}
