package org.wulingcluster.theme

import kotlin.math.roundToInt
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.ParkingRadar
import org.wulingcluster.sdk.StandardVehicleState

/** 同一份字典供车况页、V2 绑定、条件选择器和独立组件使用。未知值不参与数值比较。 */
object InstrumentSignals {
    private const val UNAVAILABLE = "—"
    private class Field<T>(val key: String, val title: String, val read: T.() -> String?)
    private class Measure(val key: String, val title: String, val read: StandardVehicleState.() -> Number?)
    internal class Body(val key: String, val title: String, val mask: Int, val door: Boolean = false)

    private val StandardVehicleState.assist: DriverAssistState?
        get() = if (DriverAssistState.supports(modelId)) driverAssist else null

    private fun Int.code(vararg labels: String) = labels.getOrNull(this) ?: "未知码 $this"

    fun indicatorLabel(a: DriverAssistState) =
        a.workingIndicator.code("未亮", "绿灯闪烁", "绿灯常亮", "紫灰方向盘", "蓝色方向盘", "灰色方向盘")

    fun speedLabel(a: DriverAssistState) = when {
        a.setSpeedStyle == 0 -> "未显示"
        a.setSpeedKmh == null -> "原值 ${a.rawSetSpeed}"
        else -> "${a.setSpeedKmh} km/h"
    }

    fun gapLabel(a: DriverAssistState) = when {
        a.followingGap != null -> "第 ${a.followingGap} 档"
        a.timeGap > 4 -> "未知码 ${a.timeGap}"
        else -> "未显示"
    }

    internal fun speedSignFlashes(a: DriverAssistState, model: String) =
        a.speedLimitFlash && a.speedLimitCode >= if (model == "F410S") 2 else 1

    fun speedSignLabel(a: DriverAssistState, model: String = ""): String {
        val sign = when (a.speedLimitCode) {
            0 -> return "无标志"
            1 -> "解除"
            else -> "${a.speedLimitKmh} km/h"
        }
        return if (speedSignFlashes(a, model)) "$sign 闪烁" else sign
    }

    private fun line(type: Int, color: Int): String {
        val shape = type.code("未显示", "实线", "虚线")
        if (type !in 1..2) return shape
        return color.code("灰色", "蓝色", "黄色", "红色") + shape
    }

    fun targetLabel(a: DriverAssistState): String {
        if (a.targetType == 0) return "无图标"
        val target = NavFrontTarget.fromCode(a.targetType) ?: return "未知码 ${a.targetType}"
        if (target == NavFrontTarget.CONE) return target.label
        return a.targetColor.code("灰色", "蓝色", "黄色", "橙色", "红色") + target.label
    }

    private fun message(id: Int, text: String?): String = when {
        id <= 0 -> ""
        text.isNullOrBlank() -> "#$id  未收录"
        else -> text.replace('\n', ' ')
    }

    private val assistDetails = listOf(
        Field<DriverAssistState>("front_collision", "前碰撞预警") {
            frontCollision.code("未亮", "黄灯常亮", "黄闪 4 Hz", "黄闪 2 Hz", "黄闪 1 Hz", "灰色 OFF", "红闪 4 Hz")
        },
        Field<DriverAssistState>("rear_collision", "后碰撞预警") { if (rearCollision) "亮起" else "未亮" },
        Field<DriverAssistState>("takeover", "接管提醒") { takeover.code("未亮", "蓝色方向盘", "红闪 · 2", "红闪 · 3") },
        Field<DriverAssistState>("lane_departure", "车道偏离") { laneDeparture.code("未亮", "红色", "黄色") },
        Field<DriverAssistState>("left_line", "左车道线") { line(leftLineType, leftLineColor) },
        Field<DriverAssistState>("right_line", "右车道线") { line(rightLineType, rightLineColor) },
        Field<DriverAssistState>("lane_change", "变道指示") { laneChange.code("未亮", "左闪", "右闪") },
        Field<DriverAssistState>("front_target", "前方目标") { targetLabel(this) },
        Field<DriverAssistState>("speed_sign", "仪表限速") { speedSignLabel(this) },
        Field<DriverAssistState>("traffic_light", "交通信号灯") { trafficLight.code("未亮", "红灯", "黄灯", "绿灯") },
        Field<DriverAssistState>("memory_driving", "记忆领航 / 云海城市领航") { memoryDriving.code("未亮", "灰色", "蓝色") },
        Field<DriverAssistState>("charging_page", "下电充电画面") {
            chargingPage?.code("原值 0", "灰色", "已接线", "充电中", "已充满")
        },
    )

    private val instrumentDetails = listOf(
        Field<StandardVehicleState>("brake_system", "制动系统") {
            when {
                brakeRedActive -> "红灯"
                brakeYellowActive -> "黄灯"
                else -> "未亮"
            }
        },
        Field<StandardVehicleState>("auto_high_beam", "自动远光") {
            if (modelId == "EQ100") null else if (autoHighBeamMode == 2 && hasLamp("high_beam")) "蓝灯" else "模式码 $autoHighBeamMode"
        },
        Field<StandardVehicleState>("hdc", "陡坡缓降") {
            if (modelId == "EQ100") null else if (modelId == "F510C") "原值 ${(lampWord2 ushr 22) and 3}"
            else hdcState.code("未亮", "绿灯", "绿闪 1 Hz", "红灯")
        },
        Field<StandardVehicleState>("fuel_indicator", "燃油图标") {
            fuelIndicator.code("未显示", "普通", "黄色")
        },
        Field<StandardVehicleState>("hybrid_mode", "混动模式") {
            hybridMode.code("未显示", "绿色 EV", "绿色 HEV", "蓝色 EV")
        },
        Field<StandardVehicleState>("hv", "HV 指示") { if (hasLamp("hv")) "亮起" else "未亮" },
        Field<StandardVehicleState>("rear_sound", "后方音效请求") {
            when (rearSoundRequested) {
                true -> "有请求"
                false -> "无请求"
                null -> null
            }
        },
        Field<StandardVehicleState>("parking_assist", "泊车辅助") {
            when (adasPopupId) {
                30 -> "功能提示 #30"
                35 -> "检查雷达 #35"
                else -> "未收到提示"
            }
        },
    )

    internal fun pilotTitle(model: String) = if (model == "F410S") "城市领航" else "记忆领航"

    // 云海仅在信号组合已核实且没有相矛盾的退出提示时确认激活。原车弹窗保留原文。
    internal fun pilotCode(a: DriverAssistState, model: String, adasPopupId: Int): Int? =
        if (model == "F410S") a.f410sPilotState?.takeUnless {
            it == 2 && (adasPopupId == 13 || adasPopupId == 47)
        } else a.memoryDriving

    private fun Field<DriverAssistState>.reading(a: DriverAssistState, model: String, adasPopupId: Int): String? = when {
        key == "memory_driving" && model == "F410S" ->
            pilotCode(a, model, adasPopupId)?.code("未亮", "待命", "已激活")
        key == "lane_departure" && model == "EQ100" -> null // 仅有 #40 偏离文字，未证实独立等级
        key == "speed_sign" -> speedSignLabel(a, model)
        else -> read(a)
    }

    fun assistReadings(a: DriverAssistState, model: String = "", adasPopupId: Int = 0) =
        assistDetails.map {
            val title = if (it.key == "memory_driving") pilotTitle(model) else it.title
            title to (it.reading(a, model, adasPopupId) ?: UNAVAILABLE)
        }
    fun instrumentReadings(s: StandardVehicleState) = instrumentDetails.map { it.title to (it.read(s) ?: UNAVAILABLE) }

    // 车身字、告警灯字与挡位是互相独立的信号，不能从制动故障或 R 挡反推刹车灯、倒车灯。
    internal val body = with(NavCarSignals) {
        listOf(
            Body("front_left", "左前门", LEFT_FRONT, true),
            Body("front_right", "右前门", RIGHT_FRONT, true),
            Body("rear_left", "左后门", LEFT_REAR, true),
            Body("rear_right", "右后门", RIGHT_REAR, true),
            Body("tail", "尾门", TAIL, true),
            Body("low_beam", "近光灯", LOW_BEAM),
            Body("high_beam", "远光灯", HIGH_BEAM),
            Body("turn_left", "左转向", TURN_LEFT),
            Body("turn_right", "右转向", TURN_RIGHT),
            Body("position", "示宽灯", POSITION),
            Body("rear_fog", "后雾灯", REAR_FOG),
            Body("brake", "刹车灯", BRAKE),
            Body("reverse", "倒车灯", REVERSE),
        )
    }

    val bodyBits = body.map { it.mask.countTrailingZeroBits() to it.title }

    internal val ambient = Body("ambient", "贯穿灯（云朵）", NavCarSignals.AMBIENT)
    private val eq100Bits = bodyBits + (ambient.mask.countTrailingZeroBits() to ambient.title)
    fun bodyBitsFor(model: String) = if (model == "EQ100") eq100Bits else bodyBits

    private fun StandardVehicleState.bodyActive(mask: Int): Boolean? {
        if (mask == ambient.mask && modelId != "EQ100") return null
        return validBodyWord()?.let { it and mask != 0 }
    }

    private val wheels = listOf("左前", "右前", "左后", "右后")

    private fun Boolean.flag() = if (this) 1 else 0
    private val StandardVehicleState.modelRadar get() = parkingRadar?.takeIf { ParkingRadar.supports(modelId) }
    private fun Int.twoDigits() = toString().padStart(2, '0')
    private fun pair(month: Int?, day: Int?, separator: String): String? =
        if (month == null || day == null) null else month.twoDigits() + separator + day.twoDigits()

    // u32 不能经 Float 转换，完整字以 8 位十六进制文本提供。
    private fun Long.hexWord() = "0x" + toString(16).padStart(8, '0').uppercase()

    private val measures = listOf(
        Measure("fuel_gauge_percent", "原车油表指示比例（%）") {
            if (powertrain == "PHEV" && FuelGauge.valid(fuelBars))
                (FuelGauge.fraction(fuelBars) * 100).roundToInt() else null
        },
        Measure("vehicle_fresh", "实时车况可用") { vehicleFresh?.flag() },
        Measure("frame_flags", "帧头标志原值") { frameFlags },
        Measure("power_raw", "原始功率字") { powerRaw },
        Measure("screen_width", "仪表宽度（像素）") { screenWidth },
        Measure("screen_height", "仪表高度（像素）") { screenHeight },
        Measure("allow_disp", "允许投屏") { allowDisp.flag() },
        Measure("disp_mode", "显示模式码") { dispMode },
        Measure("anim_done", "启动动画完成") { animDone.flag() },
        Measure("cur_page", "当前页号（主题中为逻辑页）") { curPage },
        Measure("theme_dark", "仪表夜间主题") { themeDark.flag() },
        Measure("page_status_number", "翻页字页号") { pageStatusNumber },
        Measure("rolling_switch", "翻页提示位") { rollingSwitch?.flag() },
        Measure("energy_flow_code", "能量流工况（EngyFlw 0–13）") { energyFlowCode },
        Measure("energy_flow_engine_active", "能量流发动机工作指示（1 工作，0 停止）") { energyFlowEngineActive?.flag() },
        Measure("instant_fuel_l_per_100km", "瞬时油耗（L/100 km，需独立数据源）") { instantFuelLPer100Km },
        Measure("last_50km_fuel_l_per_100km", "近 50 km 平均油耗（L/100 km）") { last50KmFuelLPer100Km },
        Measure("cumulative_fuel_l_per_100km", "累计平均油耗（L/100 km）") { cumulativeFuelLPer100Km },
        Measure("avg_fuel_raw", "平均油耗原值（近 50 km）") { avgFuelRaw },
        Measure("avg_electric_raw", "平均电耗原值") { avgElectricRaw },
        Measure("last_50km_electric_kwh_per_100km", "近 50 km 平均电耗（kWh/100 km）") { last50KmElectricKwhPer100Km },
        Measure("combined_fuel_l_per_100km", "综合油耗（L/100 km）") { combinedFuelLPer100Km },
        Measure("charging_power_kw", "充电功率（kW）") { chargingPowerKw },
        Measure("charge_minutes_remaining", "预计充满剩余时间（分钟）") {
            chargeMinutesRemaining.takeIf { modelId == "F410S" && driverAssist?.chargingPage == 3 }
        },
        Measure("instrument_month", "仪表月份") { instrumentMonth },
        Measure("instrument_day", "仪表日") { instrumentDay },
        Measure("instrument_second", "仪表秒") { instrumentSecond },
        Measure("mcu_version_major", "MCU 主版本原值") { mcuVersionMajor },
        Measure("mcu_version_minor", "MCU 次版本原值") { mcuVersionMinor },
        Measure("gear_valid", "挡位有效") { gearValid.flag() },
        Measure("powertrain_code", "动力类型原码") { powertrainCode },
        Measure("hybrid_mode_code", "混动图标原码") { if (modelId == "EQ100") null else ((lampWord2 ushr 17) and 7L).toInt() },
        Measure("fuel_indicator_code", "燃油图标原码") { if (modelId == "EQ100") null else ((lampWord2 ushr 20) and 3L).toInt() },
        Measure("auto_high_beam_code", "自动远光模式码") { if (modelId == "EQ100") null else autoHighBeamMode },
        Measure("hdc_code", "陡坡缓降原始位") { if (modelId == "EQ100") null else ((lampWord2 ushr 22) and 3L).toInt() },
        Measure("brake_red_active", "制动系统红灯") { brakeRedActive.flag() },
        Measure("brake_yellow_active", "制动系统黄灯") { brakeYellowActive.flag() },
        Measure("unknown_lamp_state", "未定义灯态") { unknownLampState.flag() },
        Measure("fault_popup_id", "车辆提示编号") { faultPopupId },
        Measure("adas_popup_id", "驾驶辅助提示编号") { adasPopupId },
        Measure("car_body_word", "车模门灯标准字") { carBodyWord },
        Measure("lamp_words_active", "任一标准灯位置位") { (lampWord1 != 0L || lampWord2 != 0L).flag() },
        Measure("active_lamp_count", "亮起的指示灯数量") { activeLamps.size },
        Measure("rear_sound_requested", "后方音效请求位") { rearSoundRequested?.flag() },
        Measure("sound_processing_skipped", "本帧跳过音效处理") {
            soundProcessingSkipped?.takeIf { modelId == "EQ100" || modelId == "F410S" }?.flag()
        },
        Measure("front_collision_code", "前碰撞预警码") { assist?.frontCollision },
        Measure("rear_collision_active", "后碰撞预警状态") { assist?.rearCollision?.flag() },
        Measure("speed_limit_flash", "限速闪烁位") { assist?.speedLimitFlash?.flag() },
        Measure("acc_state", "ACC 显示状态码") { assist?.accState },
        Measure("level1_speed", "一级巡航速度显示位") { assist?.level1Speed?.flag() },
        Measure("raw_set_speed", "设定速度原值") { assist?.rawSetSpeed },
        Measure("time_gap", "跟车间距原码") { assist?.timeGap },
        Measure("working_indicator", "巡航工作灯码") { assist?.workingIndicator },
        Measure("takeover_code", "接管提醒码") { assist?.takeover },
        Measure("speed_limit_code", "仪表限速原码") { assist?.speedLimitCode },
        Measure("memory_driving_code", "记忆领航 / 云海城市领航原码") { assist?.memoryDriving },
        Measure("set_speed_style", "巡航速度环样式码") { assist?.setSpeedStyle },
        Measure("lane_change_code", "变道指示码") { assist?.laneChange },
        Measure("left_line_type", "左车道线类型码") { assist?.leftLineType },
        Measure("left_line_color", "左车道线颜色码") { assist?.leftLineColor },
        Measure("right_line_type", "右车道线类型码") { assist?.rightLineType },
        Measure("right_line_color", "右车道线颜色码") { assist?.rightLineColor },
        Measure("traffic_light_code", "仪表信号灯码") { assist?.trafficLight },
        Measure("target_type", "前方目标类型码") { assist?.targetType },
        Measure("target_color", "前方目标颜色码") { assist?.targetColor },
        Measure("lane_departure_code", "车道偏离提示码") { if (modelId == "EQ100") null else assist?.laneDeparture },
        Measure("charging_page_code", "下电充电画面原码") { assist?.chargingPage },
        Measure("combined_range", "综合续航") {
            when {
                evRangeKm < 0 -> null
                powertrain == "EV" -> evRangeKm
                powertrain == "PHEV" && fuelRangeKm >= 0 -> evRangeKm.toLong() + fuelRangeKm
                else -> null
            }
        },
        Measure("hev_odo_km", "混动累计里程") { hevOdoKm.takeIf { powertrain == "PHEV" && it >= 0 } },
        Measure("cruise_speed", "巡航设定速度") { assist?.setSpeedKmh },
        Measure("following_gap", "跟车间距档位") { assist?.followingGap },
        Measure("speed_limit", "仪表限速值") { assist?.speedLimitKmh },
        Measure("motor_speed_rpm", "电机转速（rpm）") { motorSpeedRpm.takeIf { modelId == "EQ100" } },
        Measure("battery_voltage_v", "动力电池电压（V）") { batteryVoltageV.takeIf { modelId == "EQ100" } },
        Measure("battery_current_a", "动力电池电流（A）") { batteryCurrentA.takeIf { modelId == "EQ100" } },
        Measure("separate_speed_limit_kmh", "独立限速显示（km/h）") { separateSpeedLimitKmh.takeIf { modelId == "EQ100" } },
        Measure("radar_front_cm", "泊车雷达 · 前方距离（cm）") { modelRadar?.frontCm },
        Measure("radar_rear_cm", "泊车雷达 · 后方距离（cm）") { modelRadar?.rearCm },
        Measure("radar_page_requested", "泊车雷达 · 页面请求") { modelRadar?.pageRequested?.flag() },
    ).toMutableList().apply {
        for (i in 0..11) {
            add(Measure("radar_zone_${i + 1}", "泊车雷达 · ${i + 1} 区（0 灭 1 绿 2 黄 3 红）") { modelRadar?.zone(i) })
        }
        for ((i, title) in wheels.withIndex()) {
            add(Measure("tire_alert_code_$i", "${title}轮胎原车告警码") { tireAlert.getOrNull(i) })
            add(Measure("tire_warning_flags_$i", "${title}轮胎综合告警位") {
                tireWarningFlags(i).takeIf { it != 0 || tirePressureKpa(i) != null }
            })
        }
        for (part in body) {
            add(Measure("body_${part.key}_active", "车模 · ${part.title}状态位") { bodyActive(part.mask)?.flag() })
        }
    }.associateBy { it.key }

    private val fields = buildList<Field<StandardVehicleState>> {
        add(Field<StandardVehicleState>("uptime_ms", "仪表运行毫秒数") { uptimeMs.toString() })
        add(Field<StandardVehicleState>("frame_sequence", "帧头变化计数") { frameSequence?.toString() })
        add(Field<StandardVehicleState>("instrument_date", "仪表月日") { pair(instrumentMonth, instrumentDay, "-") })
        add(Field<StandardVehicleState>("instrument_clock", "仪表时分秒") { instrumentSecond?.let { "$clockText:${it.twoDigits()}" } })
        add(Field<StandardVehicleState>("mcu_version", "MCU 版本（主.次）") { if (mcuVersionMajor != null && mcuVersionMinor != null) "$mcuVersionMajor.$mcuVersionMinor" else null })
        add(Field<StandardVehicleState>("active_lamps", "已亮指示灯标识列表") { activeLamps.joinToString(",") })
        add(Field<StandardVehicleState>("lamp_words", "标准灯字 W1/W2") { RuntimeSignals.lampWords(this) })
        add(Field<StandardVehicleState>("lamp_word_1", "标准灯字 W1") { lampWord1.hexWord() })
        add(Field<StandardVehicleState>("lamp_word_2", "标准灯字 W2") { lampWord2.hexWord() })
        add(Field<StandardVehicleState>("sound_word", "声音请求低字") { soundWord?.hexWord() })
        add(Field<StandardVehicleState>("sound_word_high", "声音请求高字") { soundWordHigh?.hexWord() })
        add(Field<StandardVehicleState>("sound_word_extra", "云朵声音请求第三字") { soundWordExtra?.takeIf { modelId == "EQ100" }?.hexWord() })
        add(Field<StandardVehicleState>("page_status_word", "翻页状态原始字") { pageStatusWord?.hexWord() })
        add(Field<StandardVehicleState>("adas_word_60", "驾驶辅助标准字 0x60") { assist?.word60?.hexWord() })
        add(Field<StandardVehicleState>("adas_word_64", "驾驶辅助标准字 0x64") { assist?.word64?.hexWord() })
        add(Field<StandardVehicleState>("drive_mode_raw", "驾驶模式原字符") { driveMode })
        add(Field<StandardVehicleState>("model_id", "车型标识") { modelId.ifBlank { UNAVAILABLE } })
        add(Field<StandardVehicleState>("sw_version", "仪表软件版本") { swVersion.ifBlank { UNAVAILABLE } })
        add(Field<StandardVehicleState>("powertrain", "动力类型") { powertrain.ifBlank { UNAVAILABLE } })
        add(Field<StandardVehicleState>("drive_mode", "驾驶模式名称") { driveModeDisplay.label })
        add(Field<StandardVehicleState>("energy_flow_engine", "能量流发动机状态") {
            energyFlowEngineActive?.let { if (it) "工作中" else "已停止" }
        })
        add(Field<StandardVehicleState>("power_state", "行驶就绪状态") { driveStatusText() })
        add(Field<StandardVehicleState>("hv_ready", "READY 就绪") { if (hasLamp("hv_ready")) "已点亮" else "未亮" })
        add(Field<StandardVehicleState>("fault_popup", "车辆提示文字") { message(faultPopupId, faultPopupText) })
        add(Field<StandardVehicleState>("adas_popup", "驾驶辅助提示文字") { message(adasPopupId, adasPopupText) })
        add(Field<StandardVehicleState>("cruise_indicator", "巡航工作灯") { assist?.let(::indicatorLabel) })
        add(Field<StandardVehicleState>("speed_ring", "巡航速度环") { assist?.setSpeedStyle?.code("无", "蓝色", "灰色", "深蓝色") })
        addAll(instrumentDetails)
        for (field in assistDetails) {
            add(Field<StandardVehicleState>(field.key, field.title) { assist?.let { field.reading(it, modelId, adasPopupId) } })
        }
        for ((i, title) in wheels.withIndex()) {
            add(Field<StandardVehicleState>("tire_alert_$i", "${title}轮胎告警") {
                when {
                    L31AuroraWingLogic.isTireAbnormal(this, i) -> "异常"
                    tirePressureKpa(i) == null -> null
                    else -> "正常"
                }
            })
        }
        for (part in body) {
            add(Field<StandardVehicleState>("body_${part.key}", "车模 · ${part.title}") {
                when (bodyActive(part.mask)) {
                    true -> if (part.door) "已打开" else "亮起"
                    false -> if (part.door) "已关闭" else "未亮"
                    null -> null
                }
            })
        }
    }.associateBy { it.key }

    val names: Map<String, String> = measures.mapValues { it.value.title } + fields.mapValues { it.value.title }
    val numeric: List<String> = measures.keys.toList()

    // 型号、尺寸和版本为设备属性。旧 SDK 快照没有 fresh 标记，保留其历史行为。
    private val deviceFields = setOf("vehicle_fresh", "model_id", "sw_version", "screen_width", "screen_height")
    private fun stale(key: String, s: StandardVehicleState) = s.vehicleFresh == false && key !in deviceFields

    fun number(key: String, s: StandardVehicleState): Float? =
        if (stale(key, s)) null else measures[key]?.read?.invoke(s)?.toFloat()

    fun text(key: String, s: StandardVehicleState): String? {
        if (stale(key, s)) return if (key in names) UNAVAILABLE else null
        measures[key]?.let { return it.read(s)?.toString() ?: UNAVAILABLE }
        val field = fields[key] ?: return null
        return field.read(s) ?: UNAVAILABLE
    }

    private class Rule(val label: String, val test: StandardVehicleState.() -> Boolean)

    private val rules = buildMap<String, Rule> {
        fun rule(key: String, label: String, matches: StandardVehicleState.() -> Boolean) {
            put(key, Rule(label, matches))
        }
        fun driver(key: String, label: String, matches: DriverAssistState.() -> Boolean) {
            rule("state:$key", label) { assist?.let(matches) == true }
        }

        for (model in listOf("F510C", "F510S", "F410S", "EQ100")) rule("model:$model", "车型 · $model") { modelId == model }
        val modes = mapOf(
            "N" to DriveModeDisplay.STANDARD, "E" to DriveModeDisplay.ECO, "e" to DriveModeDisplay.ECO_PLUS,
            "S" to DriveModeDisplay.SPORT, "P" to DriveModeDisplay.PERSONAL,
        )
        for ((key, mode) in modes) rule("drive:$key", "驾驶模式 · ${mode.label}") { driveModeDisplay == mode }

        rule("state:eq100_ambient", "云朵 · 贯穿灯亮") {
            bodyActive(ambient.mask) == true && bodyActive(NavCarSignals.TAIL) == false
        }
        rule("state:vehicle_fresh", "已收到实时车况") { vehicleFresh == true }
        rule("state:ready", "READY 就绪灯亮") { hasLamp("hv_ready") }
        rule("state:fault_active", "有已识别故障告警灯") { RuntimeSignals.faultActive(this) > 0f }
        rule("state:rolling_switch", "翻页提示位置位") { rollingSwitch == true }
        rule("state:hv", "HV 高压指示亮") { hasLamp("hv") }
        rule("state:hv_only", "HV 上电且未就绪") { hasLamp("hv") && !hasLamp("hv_ready") }
        rule("state:hybrid_ev", "混动指示 · EV") { hybridMode == 1 || hybridMode == 3 }
        rule("state:flow_engine_on", "能量流 · 发动机工作") { energyFlowEngineActive == true }
        rule("state:flow_engine_off", "能量流 · 发动机停止") { energyFlowEngineActive == false }
        rule("state:hybrid_hev", "混动指示 · HEV") { hybridMode == 2 }
        rule("state:hybrid_ev_blue", "混动指示 · 蓝色 EV") { hybridMode == 3 }
        rule("state:fuel_amber", "燃油图标 · 黄色") { fuelIndicator == 2 }
        rule("state:fault_popup", "有车辆提示") { faultPopupId > 0 }
        rule("state:adas_popup", "有驾驶辅助提示") { adasPopupId > 0 }
        rule("state:parking_assist", "有泊车辅助提示") { adasPopupId == 30 || adasPopupId == 35 }
        rule("state:rear_sound", "后方音效请求") { rearSoundRequested == true }
        rule("state:critical", "紧急整车故障") { L31AuroraWingLogic.isCritical(this) }
        rule("state:tire_warning", "胎压总灯或任一轮胎异常") { VehicleAlerts.tireWarning(this) }
        rule("state:alert", "紧急故障或胎压告警") { L31AuroraWingLogic.hasAlert(this) }
        rule("state:brake_red", "制动系统 · 红灯") { brakeRedActive }
        rule("state:brake_yellow", "制动系统 · 黄灯") { brakeYellowActive && !brakeRedActive }
        rule("state:auto_high_beam", "自动远光 · 蓝灯") { autoHighBeamMode == 2 && hasLamp("high_beam") }
        rule("state:hdc_red", "陡坡缓降 · 红灯") { (modelId == "F510S" || modelId == "F410S") && hdcState == 3 }
        rule("state:hdc_green", "陡坡缓降 · 绿灯") { (modelId == "F510S" || modelId == "F410S") && hdcState in 1..2 }
        rule("state:parking_radar", "泊车雷达 · 页面请求") { modelRadar?.pageRequested == true }
        rule("state:separate_speed_limit", "云朵 · 独立限速显示") { modelId == "EQ100" && separateSpeedLimitKmh != null }
        rule("state:collision_red", "前碰撞预警 · 红灯") { adasCollisionState == 6 }
        rule("state:collision_yellow", "前碰撞预警 · 黄灯") { adasCollisionState in 1..4 }
        rule("state:collision_off", "前碰撞预警 · 灰色 OFF") { adasCollisionState == 5 }

        driver("cruise_indicator", "巡航工作灯显示") { workingIndicator in 1..5 }
        driver("cruise_speed", "巡航设定速度有效") { setSpeedKmh != null }
        driver("following_gap", "跟车间距档位有效") { followingGap != null }
        driver("speed_limit", "仪表限速值有效") { speedLimitKmh != null }
        rule("state:speed_limit_flash", "仪表限速闪烁") { assist?.let { speedSignFlashes(it, modelId) } == true }
        driver("rear_collision", "后碰撞预警亮") { rearCollision }
        driver("takeover", "接管提醒亮") { takeover in 1..3 }
        rule("state:lane_departure", "车道偏离提醒亮") {
            if (modelId == "EQ100") adasPopupId == 40 else assist?.laneDeparture in 1..2
        }
        driver("lane_left", "变道指示 · 左") { laneChange == 1 }
        driver("lane_right", "变道指示 · 右") { laneChange == 2 }
        driver("left_line", "左车道线显示") { isValidLaneLine(leftLineType, leftLineColor) }
        driver("right_line", "右车道线显示") { isValidLaneLine(rightLineType, rightLineColor) }
        driver("front_target", "有前方目标图标") { targetType in 1..7 }
        for (target in NavFrontTarget.entries) {
            driver("target_${target.name.lowercase()}", "前方目标 · ${target.label}") { targetType == target.code }
        }
        val colors = listOf("gray" to "灰色", "blue" to "蓝色", "yellow" to "黄色", "orange" to "橙色", "red" to "红色")
        for ((index, color) in colors.withIndex()) {
            driver("target_${color.first}", "前方目标 · ${color.second}") {
                targetType in 1..7 && targetType != NavFrontTarget.CONE.code && targetColor == index
            }
        }
        rule("state:memory_driving", "记忆领航 / 云海城市领航指示有效") {
            assist?.let { pilotCode(it, modelId, adasPopupId) } in 1..2
        }
        driver("traffic_red", "仪表信号灯 · 红") { trafficLight == 1 }
        driver("traffic_yellow", "仪表信号灯 · 黄") { trafficLight == 2 }
        driver("traffic_green", "仪表信号灯 · 绿") { trafficLight == 3 }
        driver("charge_plugged", "下电充电画面 · 已接线") { chargingPage == 2 }
        driver("charging", "下电充电画面 · 充电中") { chargingPage == 3 }
        driver("charge_full", "下电充电画面 · 已充满") { chargingPage == 4 }

        for ((i, title) in wheels.withIndex()) {
            rule("state:tire_alert_$i", "${title}轮胎异常") { L31AuroraWingLogic.isTireAbnormal(this, i) }
            rule("state:tire_flag_$i", "${title}轮原车告警位有效") { isTireCodeAlert(i) }
        }
        for (part in body) {
            val label = "车模 · ${part.title}"
            rule("body:${part.key}", label + if (part.door) "打开" else "亮") { bodyActive(part.mask) == true }
            rule("body_off:${part.key}", label + if (part.door) "关闭" else "灭") { bodyActive(part.mask) == false }
        }
    }

    val conditions: Map<String, String> = rules.mapValues { it.value.label }

    fun matches(condition: String, s: StandardVehicleState): Boolean =
        (s.vehicleFresh != false || condition.startsWith("model:")) && rules[condition]?.test?.invoke(s) == true

    /** 其余字段由 Input 的 MODE、FUEL、RANGE、TIRES、LAMPS 和 CARD 检测；无需按报文时间重绘。 */
    fun changed(a: StandardVehicleState, b: StandardVehicleState): Boolean =
        a.vehicleFresh != b.vehicleFresh || a.screenWidth != b.screenWidth || a.screenHeight != b.screenHeight ||
            a.allowDisp != b.allowDisp || a.dispMode != b.dispMode || a.animDone != b.animDone ||
            a.avgFuelRaw != b.avgFuelRaw || a.avgElectricRaw != b.avgElectricRaw ||
            a.combinedFuelRaw != b.combinedFuelRaw || a.chargeMinutesRemaining != b.chargeMinutesRemaining ||
            (a.powerRaw != b.powerRaw && a.chargingPowerKw != b.chargingPowerKw) ||
            a.hasHybridData != b.hasHybridData || a.energyFlowCode != b.energyFlowCode || a.cumulativeAvgFuelRaw != b.cumulativeAvgFuelRaw ||
            a.instantFuelLPer100Km != b.instantFuelLPer100Km ||
            a.pageStatusWord != b.pageStatusWord || a.soundWordHigh != b.soundWordHigh ||
            a.soundWordExtra != b.soundWordExtra || a.soundProcessingSkipped != b.soundProcessingSkipped ||
            a.parkingRadar != b.parkingRadar ||
            a.motorSpeedRpm != b.motorSpeedRpm || a.batteryVoltageV != b.batteryVoltageV ||
            a.batteryCurrentA != b.batteryCurrentA || a.separateSpeedLimitKmh != b.separateSpeedLimitKmh ||
            a.instrumentMonth != b.instrumentMonth || a.instrumentDay != b.instrumentDay ||
            a.instrumentSecond != b.instrumentSecond || a.clockText != b.clockText ||
            a.mcuVersionMajor != b.mcuVersionMajor || a.mcuVersionMinor != b.mcuVersionMinor ||
            a.carBodyWord != b.carBodyWord || a.driverAssist != b.driverAssist ||
            a.soundWord != b.soundWord || a.powertrainCode != b.powertrainCode ||
            a.autoHighBeamMode != b.autoHighBeamMode || a.brakeYellowActive != b.brakeYellowActive ||
            a.gearValid != b.gearValid || a.unknownLampState != b.unknownLampState ||
            a.hybridMode != b.hybridMode || a.fuelIndicator != b.fuelIndicator
}
