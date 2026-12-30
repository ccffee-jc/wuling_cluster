package org.wulingcluster.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.wulingcluster.sdk.ParkingRadar

/** pkt10[0x58..0x5F]。位偏移从 0x58 的低位起算，云朵有跨字节分区。 */
internal object ParkingRadarDecoder {
    private val f410sBits = intArrayOf(0, 3, 8, 11, 16, 19, 24, 27, 32, 35, 40, 43)
    private val eq100Bits = intArrayOf(0, 3, 8, 11, 16, 19, 22, 25, 28, 32, 35, 38)

    /** previous 仅由调用方在同一车型、同一有效车况周期内传入。 */
    fun decode(modelId: String, data: ByteBuffer, previous: ParkingRadar?): ParkingRadar? {
        if (!ParkingRadar.supports(modelId) || data.limit() < 0x60) return null
        val p = if (data.order() == ByteOrder.LITTLE_ENDIAN) data else data.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val eq = modelId == "EQ100"
        val bits = if (eq) eq100Bits else f410sBits
        val raw = p.getLong(0x58)
        var packed = 0L
        var detected = false
        for (i in bits.indices) {
            val zone = (raw ushr bits[i]).toInt() and 7
            if (zone in 1..3) detected = true
            packed = packed or (zone.toLong() shl (3 * i))
        }
        val front = (raw ushr (if (eq) 41 else 48)).toInt() and 255
        val rear = (raw ushr (if (eq) 49 else 56)).toInt() and 255

        // 已确认的页面请求条件。R 挡另有仪表内部状态，不从倒车灯或音效反推。
        val gear = p.get(if (eq) 0x22 else 0x3C).toInt()
        val speed = p.getShort(if (eq) 0x0C else 0x1C).toInt() and 0xFFFF
        val reverseEnabled = p.get(if (eq) 3 else 5).toInt() and 0x20 != 0
        val page = when {
            gear == 'D'.code && speed < 3 && detected -> "D"
            gear == 'R'.code && reverseEnabled -> "R"
            else -> null
        }
        if (previous != null && previous.pageGear == page && previous.packedZones == packed &&
            previous.rawFrontCm == front && previous.rawRearCm == rear
        ) return previous
        val last = previous?.takeIf { page != null && it.pageGear == page }
        return ParkingRadar(
            packed, front, rear, page,
            ParkingRadar.distance(front, last?.frontCm != null),
            ParkingRadar.distance(rear, last?.rearCm != null),
        )
    }
}
