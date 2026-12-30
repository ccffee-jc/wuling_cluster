package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** 只对 APP 派生的告警做仲裁。原始灯字、顶栏灯和原车弹窗始终保留。 */
internal object VehicleAlerts {
    // 位序已用于副舱手动翻页。bit 0 红制动，bit 1 胎压总灯，bit 2 起按下表。
    private val criticalLamps = arrayOf(
        "thermal_runaway" to "电池热失控",
        "vehicle_fault" to "整车故障",
        "insulated_fault" to "绝缘故障",
        "eng_oil_prs" to "机油压力报警",
        "water_overheat" to "冷却液温度过高",
        "motor_overheat" to "电机过热",
        "batt_12v_fault" to "12V 蓄电池报警",
        "airbag" to "安全气囊故障",
    )

    const val BATTERY_W1 = 1L shl 14
    const val ENGINE_W2 = 1L shl 12
    const val OIL_W2 = 1L shl 13

    /**
     * 协议没有发动机运转或自检结束位。仅在明确驻车充电、尚未 READY 且发动机灯
     * 与机油或 12V 灯成组点亮时避免额外抢页。单灯和原车其他提示均按告警处理。
     * 三个候选位的下标互不重叠，调用方按对应灯字分别取掩码。
     */
    fun chargingCheckMask(s: StandardVehicleState): Long {
        if (s.speedKmh != 0 || !s.gearValid || s.gear != "P" || s.vehicleFresh != true ||
            s.powertrainCode != 1 || s.powertrain != "PHEV" || (s.modelId != "F510S" && s.modelId != "F510C") ||
            s.hasLamp("hv_ready") || s.lampWord1 and 1L != 0L || !s.hasLamp("engine_fault")
        ) return 0L
        if (s.faultPopupId != 0 && s.faultPopupId != 62) return 0L
        val page = s.driverAssist?.chargingPage ?: 0
        if (page != 0 && page != 3) return 0L
        if (s.faultPopupId != 62 && NavRoadMessages.chargingFallbackId(s) != 62) return 0L
        val oil = if (s.hasLamp("eng_oil_prs")) OIL_W2 else 0L
        val battery = if (s.hasLamp("batt_12v_fault")) BATTERY_W1 else 0L
        return if (oil or battery == 0L) 0L else ENGINE_W2 or oil or battery
    }

    fun criticalMask(s: StandardVehicleState): Long {
        if (s.vehicleFresh == false) return 0L
        val check = chargingCheckMask(s)
        var mask = if (s.brakeRedActive) 1L else 0L
        for (i in criticalLamps.indices) {
            val key = criticalLamps[i].first
            if (key == "eng_oil_prs" && check and OIL_W2 != 0L ||
                key == "batt_12v_fault" && check and BATTERY_W1 != 0L
            ) continue
            if (s.hasLamp(key)) mask = mask or (4L shl i)
        }
        return mask
    }

    fun criticalNames(mask: Long): List<String> = buildList {
        if (mask and 1L != 0L) add("制动系统报警")
        for (i in criticalLamps.indices) {
            if (mask and (4L shl i) != 0L) add(criticalLamps[i].second)
        }
    }

    fun summary(mask: Long): String {
        val names = criticalNames(mask)
        return when (names.size) {
            0 -> "胎压异常"
            1 -> names.first()
            else -> "${names.first()}等${names.size}项"
        }
    }

    fun tireWarning(s: StandardVehicleState): Boolean =
        s.vehicleFresh != false && (s.hasLamp("tire_pressure") || (0..3).any { s.isTireAbnormal(it) })
}
