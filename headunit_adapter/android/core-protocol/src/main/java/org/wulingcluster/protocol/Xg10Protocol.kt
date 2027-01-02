package org.wulingcluster.protocol

import java.io.DataInputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Xg10Protocol {
    const val MAGIC = 0x30314758
    const val VERSION = 1
    const val HDR_SIZE = 20

    const val MSG_HELLO_TELEMETRY = 0x01
    const val MSG_VEHICLE_STATE = 0x02
    const val MSG_DEVICE_INFO = 0x03 // 可选未来多车型扩展消息（向后兼容 V1.15）
    const val MSG_START_SESSION = 0x10
    const val MSG_STOP_SESSION = 0x11
    const val MSG_PING = 0x12
    const val MSG_SET_GATE = 0x14
    const val MSG_CAPTURE_REQ = 0x15
    const val MSG_H264_PROBE_REQ = 0x16
    const val MSG_MOD_ALLOC = 0x18
    const val MSG_MOD_WRITE = 0x19
    const val MSG_MOD_ACTIVATE = 0x1A
    const val MSG_MOD_UNLOAD = 0x1B
    const val MSG_MOD_CALL = 0x1C
    const val MSG_VIDEO_MJPEG = 0x21
    const val MSG_ACK = 0x81
    const val MSG_CAPTURE_DATA = 0x82
    const val MSG_H264_PROBE_DATA = 0x83
    const val MSG_MOD_INFO = 0x84
    const val MSG_MOD_DATA = 0x85

    const val FLAG_WANT_ACK = 0x0004
    const val FLAG_NO_ACK = 0x0008
    const val SET_GATE_MAGIC = 0x00CCFFEE
    const val CAP_FB_CAPTURE = 0x80
    const val CAP_H264_PROBE = 0x100
    const val CAP_RAM_OVERLAY = 0x200

    const val MOD_OP_PING = 0x0010
    const val MOD_OP_H264_START = 0x0100
    const val MOD_OP_H264_FRAME = 0x0101
    const val MOD_OP_H264_STOP = 0x0102
    const val MOD_OP_H264_STATS = 0x0103
    const val MAX_H264_BYTES = 131_072
    const val CAPTURE_CHUNK_ROWS = 4
    const val CAPTURE_TOTAL_CHUNKS = 120
    const val CAPTURE_FLAG_REFRESHED = 0x0001

    const val ERR_OK = 0
    const val ERR_UNSUPPORTED = 2
    const val ERR_BUSY = 3
    const val ERR_NO_SESSION = 4
    const val ERR_BAD_FRAME = 7
    const val ERR_DECODE_FAIL = 8
    const val ERR_VBUF_BUSY = 9
    const val ERR_DISALLOWED = 10

    const val MAX_JPEG_BYTES = 393_216

    // 制动系统故障红位（17/18/19/31）与黄位（30）掩码
    const val BRAKE_RED_MASK = (1L shl 17) or (1L shl 18) or (1L shl 19) or (1L shl 31)
    const val BRAKE_YELLOW_MASK = 1L shl 30
    const val BRAKE_ANY_MASK = BRAKE_RED_MASK or BRAKE_YELLOW_MASK

    data class Frame(
        val msgType: Int,
        val flags: Int,
        val seq: Int,
        val payload: ByteArray,
    )

    data class Telemetry(
        val screenW: Int,
        val screenH: Int,
        val caps: Int,
        val freeHeap: Long,
        val minEverHeap: Long,
        val uptimeMs: Long,
        val reconnects: Long,
        val decodedFrames: Long,
        val animDone: Boolean,
        val videoState: Int,
        val curPage: Int,
        val allowDisp: Boolean,
        val errFrames: Int,
    )

    data class Ack(
        val reqType: Int,
        val errCode: Int,
        val freeHeap: Long,
        val uptimeMs: Long,
    )

    data class ModInfo(
        val abiVer: Int,
        val loadAddr: Int,
        val modSize: Int,
        val rxAddr: Int,
        val rxSize: Int,
        val apiAddr: Int,
        val freeHeap: Long,
    )

    data class LampBit(val key: String, val label: String, val word: Int, val bit: Int, val critical: Boolean)

    private fun indicator(key: String, word: Int, bit: Int, critical: Boolean) =
        LampBit(key, org.wulingcluster.sdk.ClusterLampLabels.names.getValue(key), word, bit, critical)

    // 两款车共用一个显示位置，ICON_HV 与 ICON_READY 却是两路独立信号。
    val HV_LAMP = indicator("hv", 2, 11, false)
    val F510S_LAMP_TABLE: List<LampBit> = listOf(
        indicator("hv_ready", 1, 0, false),
        // Word 1: pkt10[+0x08]
        indicator("side_marker", 1, 1, false),
        indicator("low_beam", 1, 2, false),
        indicator("high_beam", 1, 3, false),
        indicator("rear_fog", 1, 4, false),
        indicator("front_fog", 1, 5, false),
        indicator("turn_left", 1, 6, false),
        indicator("turn_right", 1, 7, false),
        indicator("door_open", 1, 8, true),
        indicator("hood_open", 1, 9, true),
        indicator("trunk_open", 1, 10, true),
        indicator("charging_line", 1, 11, false),
        indicator("charging_status", 1, 12, false),
        indicator("soc_low", 1, 13, false),
        indicator("batt_12v_fault", 1, 14, true),
        indicator("batt_heat", 1, 15, false),
        indicator("power_recycle", 1, 16, false),
        indicator("epb_work", 1, 20, false),
        indicator("epb_fault", 1, 21, true),
        indicator("avh_work", 1, 22, false),
        indicator("avh_fault", 1, 23, true),
        indicator("power_limit", 1, 24, true),
        indicator("insulated_fault", 1, 25, true),
        indicator("evp_fault", 1, 26, true),
        indicator("eps_fault", 1, 27, true),
        indicator("tire_pressure", 1, 28, true),
        indicator("abs_fault", 1, 29, true),
        indicator("brake_system", 1, 30, true),
        // Word 2: pkt10[+0x0C]
        indicator("thermal_runaway", 2, 0, true),
        indicator("motor_overheat", 2, 1, true),
        indicator("vehicle_fault", 2, 2, true),
        indicator("airbag", 2, 3, true),
        indicator("seat_belt", 2, 4, true),
        indicator("seat_belt2", 2, 5, true),
        indicator("antitheft", 2, 6, false),
        indicator("lam_off", 2, 8, false),
        indicator("esc_work", 2, 9, false),
        indicator("esc_off", 2, 10, false),
        indicator("engine_fault", 2, 12, true),
        indicator("eng_oil_prs", 2, 13, true),
        indicator("water_overheat", 2, 14, true),
        indicator("gpf_warn", 2, 15, false),
        indicator("trans_mlf", 2, 16, true),
        indicator("hdc", 2, 22, false), // 实际按 hdcState in 1..3 判亮
        // 多态扩展灯（pkt10[+0x60] low 3 bits）
        indicator("adas_collision", 0, 0, true), // 实际按 adasCollisionState in 1..6 判亮
    )

    private val commonLamps = F510S_LAMP_TABLE + HV_LAMP
    // EQ100 只有标准字二的 0..6 和 8..11 位。原车无发动机、机油、水温、GPF、变速箱和 HDC 灯位。
    private val eq100Lamps = commonLamps.filter { it.word != 2 || it.bit in 0..6 || it.bit in 8..11 }
    fun lampsFor(model: String): List<LampBit> = if (model == "EQ100") eq100Lamps else commonLamps

    fun packFrame(msgType: Int, seq: Int, payload: ByteArray = ByteArray(0), flags: Int = 0): ByteArray {
        val out = ByteArray(HDR_SIZE + payload.size)
        writeHeader(ByteBuffer.wrap(out), msgType, seq, payload.size, flags)
        payload.copyInto(out, HDR_SIZE)
        return out
    }

    internal fun writeHeader(bb: ByteBuffer, msgType: Int, seq: Int, length: Int, flags: Int) {
        bb.clear()
        bb.order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(MAGIC)
        bb.put(VERSION.toByte())
        bb.put(msgType.toByte())
        bb.putShort(flags.toShort())
        bb.putInt(seq)
        bb.putInt(length)
        bb.putInt(0)
    }

    fun packSetGate(enable: Boolean, playSplash: Boolean): ByteArray {
        val bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(SET_GATE_MAGIC)
        bb.put(if (enable) 1 else 0)
        bb.put(if (playSplash) 1 else 0)
        bb.putShort(0)
        return bb.array()
    }

    fun packStartSession(
        x: Int = 0,
        y: Int = 0,
        keepLayer1: Int = 0,
        l1Alpha: Int = 0,
        l0Alpha: Int = 0,
    ): ByteArray {
        val bb = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(x.toShort())
        bb.putShort(y.toShort())
        bb.put(keepLayer1.toByte())
        bb.put(l1Alpha.toByte())
        bb.put(l0Alpha.toByte())
        bb.put(0)
        bb.putInt(0)
        return bb.array()
    }

    fun packModAlloc(modSize: Int, rxSize: Int): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(modSize).putInt(rxSize).array()

    fun packModWrite(offset: Int, data: ByteArray, dataOff: Int, dataLen: Int): ByteArray {
        val out = ByteArray(4 + dataLen)
        ByteBuffer.wrap(out, 0, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(offset)
        data.copyInto(out, destinationOffset = 4, startIndex = dataOff, endIndex = dataOff + dataLen)
        return out
    }

    fun packModActivate(codeSize: Int, entryOff: Int, crc32: Int, initArg: Int = 0): ByteArray =
        ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(codeSize).putInt(entryOff).putInt(crc32).putInt(initArg).array()

    fun packModCallHeader(op: Int, arg: Int = 0): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(op).putInt(arg).array()

    fun packModCall(op: Int, arg: Int = 0, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(8 + payload.size)
        ByteBuffer.wrap(out, 0, 8).order(ByteOrder.LITTLE_ENDIAN).putInt(op).putInt(arg)
        if (payload.isNotEmpty()) payload.copyInto(out, destinationOffset = 8)
        return out
    }

    fun parseModInfo(payload: ByteArray): ModInfo? {
        if (payload.size < 28) return null
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        return ModInfo(
            abiVer = bb.int,
            loadAddr = bb.int,
            modSize = bb.int,
            rxAddr = bb.int,
            rxSize = bb.int,
            apiAddr = bb.int,
            freeHeap = bb.int.toLong() and 0xFFFFFFFFL,
        )
    }

    fun readFrame(input: DataInputStream): Frame {
        val hdr = ByteArray(HDR_SIZE)
        input.readFully(hdr)
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        val ver = bb.get().toInt() and 0xFF
        val msgType = bb.get().toInt() and 0xFF
        val flags = bb.short.toInt() and 0xFFFF
        val seq = bb.int
        val payloadLen = bb.int
        if (magic != MAGIC || ver != VERSION) {
            throw EOFException("Invalid XG10 header magic=0x${magic.toString(16)} ver=$ver")
        }
        if (payloadLen < 0 || payloadLen > MAX_JPEG_BYTES + 4096) {
            throw EOFException("Payload too large: $payloadLen")
        }
        val payload = ByteArray(payloadLen)
        if (payloadLen > 0) {
            input.readFully(payload)
        }
        return Frame(msgType, flags, seq, payload)
    }

    fun parseTelemetry(payload: ByteArray): Telemetry? {
        if (payload.size < 56) return null
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val w = bb.short.toInt() and 0xFFFF
        val h = bb.short.toInt() and 0xFFFF
        val caps = bb.int
        val freeHeap = bb.int.toLong() and 0xFFFFFFFFL
        val minHeap = bb.int.toLong() and 0xFFFFFFFFL
        bb.int // allocCount
        bb.int // freeCount
        val uptimeMs = bb.int.toLong() and 0xFFFFFFFFL
        bb.int; bb.int; bb.int; bb.int // vbuf0/1
        val reconnects = bb.int.toLong() and 0xFFFFFFFFL
        val decodedFrames = bb.int.toLong() and 0xFFFFFFFFL
        val animDone = (bb.get().toInt() and 0xFF) != 0
        val activeMode = bb.get().toInt() and 0xFF
        val errFrames = bb.short.toInt() and 0xFFFF
        return Telemetry(
            screenW = w,
            screenH = h,
            caps = caps,
            freeHeap = freeHeap,
            minEverHeap = minHeap,
            uptimeMs = uptimeMs,
            reconnects = reconnects,
            decodedFrames = decodedFrames,
            animDone = animDone,
            videoState = activeMode and 0x03,
            curPage = (activeMode ushr 3) and 0x0F,
            allowDisp = ((activeMode ushr 7) and 0x01) != 0,
            errFrames = errFrames,
        )
    }

    fun parseAck(payload: ByteArray): Ack? {
        if (payload.size < 16) return null
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val reqType = bb.get().toInt() and 0xFF
        val errCode = bb.get().toInt() and 0xFF
        bb.short // reserved
        val freeHeap = bb.int.toLong() and 0xFFFFFFFFL
        bb.int // minHeap
        val uptimeMs = bb.int.toLong() and 0xFFFFFFFFL
        return Ack(reqType, errCode, freeHeap, uptimeMs)
    }

    @JvmOverloads
    fun decodeActiveLamps(
        word1: Long,
        word2: Long,
        adasCollisionState: Int = 0,
        hdcState: Int = ((word2 ushr 22) and 0x03L).toInt(),
    ): List<String> {
        val out = ArrayList<String>(8)
        if ((word2 and (1L shl HV_LAMP.bit)) != 0L) out.add(HV_LAMP.key)
        for (l in F510S_LAMP_TABLE) {
            val active =
                when (l.key) {
                    "brake_system" -> (word1 and BRAKE_ANY_MASK) != 0L
                    "hdc" -> hdcState in 1..3
                    "adas_collision" -> adasCollisionState in 1..6
                    "high_beam" -> ((word1 ushr 3) and 1L) != 0L
                    else -> {
                        val w = if (l.word == 1) word1 else word2
                        (w and (1L shl l.bit)) != 0L
                    }
                }
            if (active) out.add(l.key)
        }
        return out
    }

}
