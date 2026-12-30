package org.wulingcluster.protocol

import java.nio.ByteBuffer
import kotlin.math.abs
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

internal val StandardVehicleState.eq100TwoPages: Boolean
    get() = modelId == "EQ100" && ((pageStatusWord ?: 0L) and 0x40L) != 0L

/** 云朵 LV2 v1.11 的 0x10 布局与星光不同。只把已核对的字段交给共用显示层。 */
internal object Eq100Decoder {
    const val PART_NUMBER = "Q10000600HA0140006"

    // 0x11 的有效区只有 20 字节。这里是原厂版本页使用的件号，不是星光的时钟或 MCU 版本。
    fun hasPartNumber(p11: ByteBuffer): Boolean {
        for (i in PART_NUMBER.indices) {
            if (p11.get(2 + i).toInt() != PART_NUMBER[i].code) return false
        }
        return true
    }

    /** LV01 的 0、2 交替无法还原按键方向，每次有效变化只推进一页。 */
    fun direction(from: Int, to: Int, twoPages: Boolean): Int? {
        if (twoPages) return if ((from == 0 && to == 2) || (from == 2 && to == 0)) 1 else null
        return TargetRegistry.pageDirection(from, to, threePages = true)
    }

    private fun ByteBuffer.u8(i: Int) = get(i).toInt() and 0xff
    private fun ByteBuffer.u16(i: Int) = getShort(i).toInt() and 0xffff
    private fun ByteBuffer.u32(i: Int) = getInt(i).toLong() and 0xffff_ffffL
    private fun Long.field(start: Int, bits: Int, dest: Int) =
        ((this ushr start) and ((1L shl bits) - 1)) shl dest

    // 转换到 SDK 的标准位序，EQ100 的目标类型与目标颜色和 ACC 共用第一个字。
    private fun assist(frame: ByteBuffer, plugged: Boolean): DriverAssistState {
        val a = frame.u32(0x64)
        val b = frame.u32(0x68)
        val u = a.field(0, 3, 0) or b.field(6, 1, 3) or b.field(5, 1, 4) or
            a.field(3, 2, 5) or frame.u8(0x6c).toLong().field(6, 1, 7) or
            a.field(5, 8, 8) or a.field(13, 3, 16) or a.field(16, 3, 19) or
            a.field(19, 2, 22) or b.field(0, 5, 24) or b.field(11, 3, 29)
        val v = b.field(7, 2, 0) or b.field(14, 12, 2) or b.field(9, 2, 14) or
            a.field(21, 4, 16) or a.field(25, 3, 20)
        return DriverAssistState(u, v, if (plugged) frame.u8(0x33) else 0)
    }

    private fun body(frame: ByteBuffer): Int {
        val raw = frame.u16(0x2c)
        val tail = frame.u8(0x2e)
        // 制动是两位枚举，倒车和贯穿灯在第三个字节，不能直接套用星光的位序。
        var word = raw and 0x17ef
        if ((raw ushr 13) and 3 == 2) word = word or 0x2000
        if (tail and 1 != 0) word = word or 0x8000
        if (tail and 2 != 0) word = word or 0x4000
        return word
    }

    fun decode(
        data: ByteBuffer, device: AdapterDeviceInfo, previous: StandardVehicleState?,
        uptimeMs: Long, sequence: Long, flags: Int, allow: Boolean, displayMode: Int,
        animDone: Boolean, software: String, powerFilter: InstrumentPowerFilter = InstrumentPowerFilter(4100),
    ): StandardVehicleState {
        val car = body(data)
        val first = (data.u32(4) and (1L shl 10).inv()) or (if (car and 32 != 0) 1L shl 10 else 0L)
        val rawLamps2 = data.u32(8)
        // LAM、ESC 和 HV 比星光偏一位。不能将纯电车的 HV 灯解释为发动机故障。
        val lamps2 = (rawLamps2 and 0x7fL) or ((rawLamps2 ushr 1) and 0xf00L)
        val assist = assist(data, first and (1L shl 11) != 0L)
        val red = first and Xg10Protocol.BRAKE_RED_MASK != 0L
        val status = data.u8(0x36)
        val page = (status and 7).takeIf { it <= 2 && (it != 1 || status and 0x40 == 0) } ?: -1
        val gear = data.u8(0x22).toChar()
        val gearValid = gear in "PRND"
        val raw = data.u16(0x10)
        val deciKw = powerFilter.sample(raw, previous == null)
        val kw = ((abs(deciKw) + 5) / 10) * (if (deciKw < 0) -1 else 1)
        val mux = data.u8(0x3e)
        val unavailable = mux and 4 != 0
        val packed = data.u16(0x38)
        val alerts = IntArray(4) { (packed ushr ((it / 2) * 8 + (it % 2) * 3)) and 7 }
        val kpa = IntArray(4)
        val temps = IntArray(4) { StandardVehicleState.NO_TIRE_TEMPERATURE }
        for (i in 0..3) {
            if (unavailable || !org.wulingcluster.sdk.F510Tpms.hasReading(alerts[i])) continue
            kpa[i] = data.u8(0x3a + i) * 138 / 100
            if (i == (mux and 3)) temps[i] = data.u8(0x3f) * 65 / 100 - 40
            else if (previous != null) temps[i] = previous.tireTempC[i]
        }
        // pkt11 是件号。原车日志与仪表共用 pkt10 的年月日和小端秒数。
        val year = 2010 + data.u8(0x25)
        val month = data.u8(0x26)
        val day = data.u8(0x27)
        val hour = data.u8(0x28)
        val minute = data.u8(0x29)
        val second = data.u16(0x2a)
        val lastDay = when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            in 1..12 -> 31
            else -> 0
        }
        val dated = year <= 2200 && day in 1..lastDay
        val timed = dated && hour < 24 && minute < 60 && second < 60
        val clock = if (timed) hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0') else "--:--"
        val volts = data.u16(0x1c)
        val amps = data.u16(0x1e)
        // 全零初始化帧还没有电池读数，不能换算成 -1000 A。
        val hasBattery = volts != 0 || amps != 0
        val motor = data.u16(0x0e)
        val limit = data.u32(0x68)
        return StandardVehicleState(
            modelId = device.modelId, screenWidth = device.screenWidth, screenHeight = device.screenHeight,
            uptimeMs = uptimeMs, powertrain = "EV", powertrainCode = 0, themeDark = data.u8(0x6c) and 63 == 1,
            gear = if (gearValid) gear.toString() else "?", gearValid = gearValid,
            driveMode = data.u8(0x23).toChar().takeIf { it in "NEeS" }?.toString() ?: "?",
            speedKmh = data.u16(0x0c), powerRaw = raw, powerKw = kw.coerceAtMost(100),
            powerPct = if (kw < 0) kw.coerceAtLeast(-50) * 2 else kw.coerceAtMost(100),
            soc = data.u8(0x30).coerceAtMost(100), evRangeKm = data.u16(0x20).coerceAtMost(1023),
            fuelRangeKm = 0, fuelBars = 0, odoKm = data.u32(0x14), tripKm = data.u32(0x18) / 10.0,
            curPage = page, pageStatusWord = status.toLong(), allowDisp = allow, dispMode = displayMode,
            animDone = animDone, faultPopupId = data.u8(0x32), adasPopupId = data.u8(0x60),
            driverAssist = assist, vehicleFresh = true, frameSequence = sequence, frameFlags = flags,
            parkingRadar = ParkingRadarDecoder.decode(device.modelId, data, previous?.parkingRadar),
            motorSpeedRpm = if (data.u8(3) and 1 != 0 && motor != 0xffff)
                (motor - 32768) / 100 * 100 else null,
            batteryVoltageV = volts.takeIf { hasBattery && it != 0xffff },
            batteryCurrentA = if (hasBattery && amps != 0xffff) (amps - 1000).coerceAtMost(1000) else null,
            separateSpeedLimitKmh = if (limit and (1L shl 30) != 0L)
                30 + ((limit ushr 26).toInt() and 15) * 10 else null,
            soundWord = data.u32(0x48), soundWordHigh = data.u32(0x4c), soundWordExtra = data.u32(0x50),
            soundProcessingSkipped = data.u8(3) and 0x40 != 0,
            tireKpa = kpa, tireTempC = temps, tirePageUnavailable = unavailable, tireAlert = alerts,
            lampWord1 = first, lampWord2 = lamps2, carBodyWord = car,
            activeLamps = Xg10Protocol.decodeActiveLamps(first, lamps2, assist.frontCollision, 0),
            swVersion = software, clockText = clock, adasCollisionState = assist.frontCollision,
            instrumentMonth = month.takeIf { dated }, instrumentDay = day.takeIf { dated },
            instrumentSecond = second.takeIf { timed },
            brakeRedActive = red, brakeYellowActive = !red && first and Xg10Protocol.BRAKE_YELLOW_MASK != 0L,
            unknownLampState = assist.frontCollision == 7,
        )
    }
}
