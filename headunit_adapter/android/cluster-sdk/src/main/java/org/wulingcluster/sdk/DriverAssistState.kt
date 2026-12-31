package org.wulingcluster.sdk

import org.json.JSONObject

/**
 * 仪表显示信号。星光保留两个小端原字，云朵适配器将已确认的字段转换到同一位序。
 * 巡航灯、设定速度、接管提醒和弹窗是独立信号，不能互相推断车辆控制状态。
 */
data class DriverAssistState(
    val word60: Long,
    val word64: Long,
    val chargingPage: Int? = null, // 下电充电画面编号，星光 0x45，云朵 0x33
) {
    init {
        require(word60 in 0..0xFFFF_FFFFL && word64 in 0..0xFFFF_FFFFL)
        require(chargingPage == null || chargingPage in 0..255)
    }

    private fun Long.bits(offset: Int, mask: Int) = (this ushr offset).toInt() and mask

    val frontCollision get() = word60.bits(0, 7)
    val rearCollision get() = word60.bits(3, 1) != 0
    val speedLimitFlash get() = word60.bits(4, 1) != 0
    val accState get() = word60.bits(5, 3)
    val level1Speed get() = word60.bits(7, 1) != 0
    val rawSetSpeed get() = word60.bits(8, 255)
    val timeGap get() = word60.bits(16, 7)
    val workingIndicator get() = word60.bits(19, 7)
    val takeover get() = word60.bits(22, 3)
    val speedLimitCode get() = word60.bits(24, 31)
    val memoryDriving get() = word60.bits(29, 7)

    /**
     * F410S 实测（2026-12-31 抓包对照 VHAL 0x21417007）：
     * - 城市领航 NOHD 激活：`accState=1, workingIndicator=4, memoryDriving=2` ↔ `[2,1,0,0,0,2]`
     * - 城市领航 NOHD 待命：`accState=0, workingIndicator=5, memoryDriving=1` ↔ `[1,0,0,0,0,1]`
     * - 定速巡航 ACC 激活：`accState=1, workingIndicator=0, memoryDriving=0` ↔ `[0,1,0,0,0,0]`
     * 仅供 F410S。0 表示指示位未亮，未核实的组合不推断领航状态，原码仍由 memoryDriving 提供。
     */
    val f410sPilotState: Int?
        get() = when {
            memoryDriving == 0 -> 0
            memoryDriving == 1 && accState == 0 && workingIndicator == 5 -> 1
            memoryDriving == 2 && accState == 1 && workingIndicator == 4 -> 2
            else -> null
        }

    // 原厂显示优先级。0 隐藏，1 蓝，2 灰，3 深蓝（Lv01）。
    val setSpeedStyle: Int
        get() = when (val acc = accState) {
            1, 2 -> acc
            else -> if (level1Speed) 3 else 0
        }
    val setSpeedKmh: Int? get() = rawSetSpeed.takeIf { setSpeedStyle != 0 && it in 1..254 }
    val followingGap: Int? get() = timeGap.takeIf { accState in 1..2 && it in 1..4 }
    val speedLimitKmh: Int?
        get() = speedLimitCode.takeIf { it >= 2 }?.let { (it.coerceAtMost(30) - 1) * 5 }

    val laneChange get() = word64.bits(0, 3)
    val leftLineType get() = word64.bits(2, 7)
    val leftLineColor get() = word64.bits(5, 7)
    val rightLineType get() = word64.bits(8, 7)
    val rightLineColor get() = word64.bits(11, 7)
    val trafficLight get() = word64.bits(14, 3)
    val targetType get() = word64.bits(16, 15)
    val targetColor get() = word64.bits(20, 7)
    val laneDeparture get() = word64.bits(28, 3)

    fun toJson() = JSONObject().apply {
        put("word60", word60)
        put("word64", word64)
        put("chargingPage", chargingPage ?: JSONObject.NULL)
        put("frontCollision", frontCollision)
        put("rearCollision", rearCollision)
        put("speedLimitFlash", speedLimitFlash)
        put("accState", accState)
        put("level1Speed", level1Speed)
        put("rawSetSpeed", rawSetSpeed)
        put("setSpeedStyle", setSpeedStyle)
        put("setSpeedKmh", setSpeedKmh ?: JSONObject.NULL)
        put("timeGap", timeGap)
        put("followingGap", followingGap ?: JSONObject.NULL)
        put("workingIndicator", workingIndicator)
        put("takeover", takeover)
        put("speedLimitCode", speedLimitCode)
        put("speedLimitKmh", speedLimitKmh ?: JSONObject.NULL)
        put("memoryDriving", memoryDriving)
        put("laneChange", laneChange)
        put("leftLineType", leftLineType)
        put("leftLineColor", leftLineColor)
        put("rightLineType", rightLineType)
        put("rightLineColor", rightLineColor)
        put("trafficLight", trafficLight)
        put("targetType", targetType)
        put("targetColor", targetColor)
        put("laneDeparture", laneDeparture)
    }

    companion object {
        fun supports(modelId: String) =
            modelId == "F510C" || modelId == "F510S" || modelId == "F410S" || modelId == "EQ100"

        // 只从原始整数恢复，旧快照、截断值或非法负数不能成为有效巡航状态。
        internal fun fromJson(obj: JSONObject?): DriverAssistState? {
            obj ?: return null
            fun unsigned(key: String, max: Long): Long? {
                val value = obj.opt(key)
                if (value !is Int && value !is Long) return null
                return (value as Number).toLong().takeIf { it in 0..max }
            }
            return DriverAssistState(
                unsigned("word60", 0xFFFF_FFFFL) ?: return null,
                unsigned("word64", 0xFFFF_FFFFL) ?: return null,
                unsigned("chargingPage", 255)?.toInt(),
            )
        }
    }
}
