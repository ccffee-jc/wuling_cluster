package org.wulingcluster.sdk

import org.json.JSONArray
import org.json.JSONObject

/**
 * 原车雷达分区 1..12 按顺序压为 12 个三位码，最低三位为分区 1。
 * 两个厘米数分别属于前方和后方，不代表每个分区的距离。
 * pageGear 只反映已核对的车况帧条件，不代表原车内部界面一定正在显示。
 */
data class ParkingRadar(
    val packedZones: Long,
    val rawFrontCm: Int,
    val rawRearCm: Int,
    val pageGear: String?,
    val frontCm: Int?,
    val rearCm: Int?,
) {
    val pageRequested: Boolean get() = pageGear != null

    init {
        require(packedZones in 0..ZONE_MASK)
        require(pageGear == null || pageGear == "D" || pageGear == "R")
        require(rawFrontCm in 0..255 && rawRearCm in 0..255)
        require(frontCm == distance(rawFrontCm, pageRequested && frontCm != null))
        require(rearCm == distance(rawRearCm, pageRequested && rearCm != null))
    }

    /** 下标从 0 开始，越界返回 -1，避免移位回绕后误取另一个分区。 */
    fun rawZone(index: Int): Int =
        if (index in 0..11) (packedZones ushr (3 * index)).toInt() and 7 else -1

    // 原车码 4 隐藏所在组。按画面编号分为前 1..4、后 5..8、左 9/11、右 10/12。
    private val suppressed = run {
        var mask = 0
        for (i in 0..11) {
            if (rawZone(i) == 4) mask = mask or when (i) {
                in 0..3 -> 0x00F
                in 4..7 -> 0x0F0
                8, 10 -> 0x500
                else -> 0xA00
            }
        }
        mask
    }

    /** 0 无亮区，1 绿，2 黄，3 红。隐藏、未定义和越界均返回 null。 */
    fun zone(index: Int): Int? =
        rawZone(index).takeIf { it in 0..3 && suppressed and (1 shl index) == 0 }

    fun toJson() = JSONObject().apply {
        put("packedZones", packedZones)
        put("zones", JSONArray().apply { for (i in 0..11) put(zone(i) ?: JSONObject.NULL) })
        put("pageGear", pageGear ?: JSONObject.NULL)
        put("pageRequested", pageRequested)
        put("rawFrontCm", rawFrontCm)
        put("rawRearCm", rawRearCm)
        put("frontCm", frontCm ?: JSONObject.NULL)
        put("rearCm", rearCm ?: JSONObject.NULL)
    }

    companion object {
        private const val ZONE_MASK = (1L shl 36) - 1

        // 车头朝上，从左向右。与 zone(index) 一致，使用从 0 起的下标。
        val frontIndices = listOf(8, 0, 1, 2, 3, 9)
        val rearIndices = listOf(10, 4, 5, 6, 7, 11)

        fun supports(modelId: String) = modelId == "F410S" || modelId == "EQ100"

        // 101..120 只保持可见性，数值仍取当前帧。0 和 >=121 立即清除。
        fun distance(rawCm: Int, wasVisible: Boolean): Int? =
            rawCm.takeIf { it in 1..100 || (wasVisible && it in 101..120) }

        internal fun fromJson(o: JSONObject?): ParkingRadar? {
            o ?: return null
            fun unsigned(key: String, max: Long): Long? {
                val v = o.opt(key)
                if (v !is Int && v !is Long) return null
                return (v as Number).toLong().takeIf { it in 0..max }
            }

            val gear = when (o.opt("pageGear")) {
                "D" -> "D"
                "R" -> "R"
                null, JSONObject.NULL -> null
                else -> return null
            }
            val rawFront = unsigned("rawFrontCm", 255)?.toInt() ?: return null
            val rawRear = unsigned("rawRearCm", 255)?.toInt() ?: return null
            // 仅在滞回区间恢复已经显示的同一数值。显示数组由原始码重新计算。
            return ParkingRadar(
                unsigned("packedZones", ZONE_MASK) ?: return null,
                rawFront, rawRear, gear,
                distance(rawFront, gear != null && unsigned("frontCm", 120)?.toInt() == rawFront),
                distance(rawRear, gear != null && unsigned("rearCm", 120)?.toInt() == rawRear),
            )
        }
    }
}
