package org.wulingcluster.sdk

import android.os.Parcel
import android.os.Parcelable
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

object ClusterHubConstants {
    const val HUB_PACKAGE = "org.wulingcluster.hub"
    const val ACTION_DATA_SERVICE = "org.wulingcluster.action.DATA_SERVICE"
    const val ACTION_VIDEO_SERVICE = "org.wulingcluster.action.VIDEO_SERVICE"

    // 低频事件标准广播（第三方无需绑定服务即可监听）
    const val BROADCAST_PAGE_KEY = "org.wulingcluster.broadcast.PAGE_KEY"
    const val BROADCAST_THEME_CHANGED = "org.wulingcluster.broadcast.THEME_CHANGED"
    const val BROADCAST_FAULT_ALERT = "org.wulingcluster.broadcast.FAULT_ALERT"

    const val EXTRA_PREV_PAGE = "prev_page"
    const val EXTRA_NEW_PAGE = "new_page"
    const val EXTRA_DIRECTION = "direction"
    const val EXTRA_THEME_DARK = "theme_dark"
    const val EXTRA_LAMP_W1 = "lamp_w1"
    const val EXTRA_LAMP_W2 = "lamp_w2"
}

object ClusterTopics {
    const val DRIVING = 1 shl 0         // 车速/功率/挡位/SOC/续航/里程
    const val LAMPS = 1 shl 1           // 30+ 故障与指示灯、弹窗
    const val TPMS = 1 shl 2            // 四轮胎压与轮询胎温
    const val CLUSTER_EVENTS = 1 shl 3  // 分页键/主题/显示模式变化
    const val ALL = DRIVING or LAMPS or TPMS or CLUSTER_EVENTS
}

/** 外部视频合成层描述（跨进程 AIDL 传递） */
data class LayerSpec(
    val layerId: String,
    val clientPackage: String = "",
    val title: String = "",
    val x: Int = 320,
    val y: Int = 48,
    val width: Int = 640,
    val height: Int = 384,
    val zIndex: Int = 20,
    val alpha: Float = 1.0f,
    val cornerRadius: Float = 16f,
    val slotName: String = "", // 若非空且主题存在同名槽位，可自动贴合槽位坐标
    val visible: Boolean = true,
) : Parcelable {

    constructor(parcel: Parcel) : this(
        layerId = parcel.readString().orEmpty(),
        clientPackage = parcel.readString().orEmpty(),
        title = parcel.readString().orEmpty(),
        x = parcel.readInt(),
        y = parcel.readInt(),
        width = parcel.readInt(),
        height = parcel.readInt(),
        zIndex = parcel.readInt(),
        alpha = parcel.readFloat(),
        cornerRadius = parcel.readFloat(),
        slotName = parcel.readString().orEmpty(),
        visible = parcel.readByte() != 0.toByte(),
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(layerId)
        parcel.writeString(clientPackage)
        parcel.writeString(title)
        parcel.writeInt(x)
        parcel.writeInt(y)
        parcel.writeInt(width)
        parcel.writeInt(height)
        parcel.writeInt(zIndex)
        parcel.writeFloat(alpha)
        parcel.writeFloat(cornerRadius)
        parcel.writeString(slotName)
        parcel.writeByte(if (visible) 1 else 0)
    }

    override fun describeContents(): Int = 0

    fun toJson(): JSONObject = JSONObject().apply {
        put("layerId", layerId)
        put("clientPackage", clientPackage)
        put("title", title)
        put("x", x)
        put("y", y)
        put("width", width)
        put("height", height)
        put("zIndex", zIndex)
        put("alpha", alpha.toDouble())
        put("cornerRadius", cornerRadius.toDouble())
        put("slotName", slotName)
        put("visible", visible)
    }

    companion object CREATOR : Parcelable.Creator<LayerSpec> {
        override fun createFromParcel(parcel: Parcel): LayerSpec = LayerSpec(parcel)
        override fun newArray(size: Int): Array<LayerSpec?> = arrayOfNulls(size)
    }
}

/** F510S、F510C、F410S 共用单轮状态码和压力换算。云朵单独解码。 */
object F510Tpms {
    fun supports(modelId: String) = modelId == "F510S" || modelId == "F510C" || modelId == "F410S"
    fun isAlert(code: Int) = code == 1 || code == 4
    fun hasReading(code: Int) = code == 0 || isAlert(code)
}

/** 原厂近 50 km 能耗页。云朵的相同字节用于车身和电量。 */
object AverageConsumption {
    fun reportsCombinedFuel(modelId: String) = modelId == "F510S" || modelId == "F410S"
    fun supports(modelId: String) = modelId == "F510C" || reportsCombinedFuel(modelId)

    internal fun starlightCombined(fuelRaw: Int?, electricRaw: Int?): Double? {
        // 原厂允许一个字明确报 0xFFFF 时只计另一项。缺字段的旧快照不能按此规则补零。
        if (fuelRaw == null || electricRaw == null || fuelRaw !in 0..0xFFFF || electricRaw !in 0..0xFFFF) return null
        if (fuelRaw == 0xFFFF && electricRaw == 0xFFFF) return null
        val fuel = if (fuelRaw == 0xFFFF) 0f else fuelRaw / 10f
        // 保持原厂浮点运算次序，最后才按仪表精度保留一位小数。
        val electric = if (electricRaw == 0xFFFF) 0f else (electricRaw / 10f - 50f).coerceAtMost(52.3f)
        val factor = if (electric < 0f) 0.3215 else 0.2869
        val total = (fuel + (electric * factor).toFloat()).coerceAtLeast(0f)
        return (total.toDouble() * 10).roundToInt() / 10.0
    }
}

/** 车型无关的归一化标准车况模型（由各车型 Adapter 解码输出） */
data class StandardVehicleState(
    val modelId: String = "F510S",
    val screenWidth: Int = 1280,
    val screenHeight: Int = 480,
    val uptimeMs: Long = 0L,
    val powertrain: String = "PHEV", // EV / PHEV
    val themeDark: Boolean = true,
    val gear: String = "P",
    val driveMode: String = "N",
    val speedKmh: Int = 0,
    val powerKw: Int = 0,
    val powerPct: Int = 0,
    val soc: Int = 80,
    val evRangeKm: Int = 100,
    val fuelRangeKm: Int = 600,
    val fuelBars: Int = 68, // 兼容旧字段名，pkt10[0x3A] 原始油量值，默认值供预览使用
    val odoKm: Long = 0L,
    val tripKm: Double = 0.0,
    val hevOdoKm: Long = 0L,
    val curPage: Int = 0,
    val allowDisp: Boolean = false,
    val dispMode: Int = 0, // 0=OEM, 1=SPLASH, 2=FULL, 3=PIP, 4=HUD
    val animDone: Boolean = false,
    val faultPopupId: Int = 0,
    val adasPopupId: Int = 0,
    val tireKpa: IntArray = intArrayOf(240, 240, 240, 240),
    val tireTempC: IntArray = intArrayOf(25, 25, 25, 25),
    val tireAlert: IntArray = intArrayOf(0, 0, 0, 0),
    val lampWord1: Long = 0L,
    val lampWord2: Long = 0L,
    val activeLamps: List<String> = emptyList(),
    val swVersion: String = "",
    val clockText: String = "00:00",
    val autoHighBeamMode: Int = 0,       // (pkt10[+0x68] ushr 6) and 0x03; 2=蓝自动远近光 ADAS_AutoHighLowBeamB
    val hdcState: Int = 0,               // F510S ((lampWord2 ushr 22) and 0x03L).toInt(); 0灭/1绿/2绿1Hz/3红
    val adasCollisionState: Int = 0,     // pkt10[+0x60] and 0x07; 0灭/1黄/2黄4Hz/3黄2Hz/4黄1Hz/5灰OFF/6红4Hz/7未知
    val brakeRedActive: Boolean = false, // (lampWord1 and ((1L shl 17) or (1L shl 18) or (1L shl 19) or (1L shl 31))) != 0L
    val brakeYellowActive: Boolean = false, // !brakeRedActive && ((lampWord1 and (1L shl 30)) != 0L)
    val gearValid: Boolean = true,       // 仅当 pkt10[+0x3C] 为 'P'/'R'/'N'/'D' 时为 true，非法字节 gear="?" 且 gearValid=false
    val unknownLampState: Boolean = false, // adasCollisionState == 7 等未定义灯态时置 true
    val carBodyWord: Int = 0, // 归一化的原厂车模门灯状态。星光 0x10..11，云朵 0x2C..2E，与告警灯字独立
    val driverAssist: DriverAssistState? = null, // 无有效帧、旧版数据或不支持的车型时为空
    val powertrainCode: Int? = null, // pkt10[1]，仅 1 有混动模式图标
    val soundWord: Long? = null, // 首个声音请求字，云朵 0x48，其他车型 0x50
    val vehicleFresh: Boolean? = null, // null 表示旧快照或模拟数据，false 表示已失联
    val frameSequence: Long? = null, // 帧头累计变化计数，按 u32 回绕
    val frameFlags: Int? = null, // 帧头标志
    val powerRaw: Int? = null, // 原始功率字，星光 0x20，云朵 0x10
    val avgFuelRaw: Int? = null, // pkt10[0x2C]，近 50 km 平均油耗，保留原始无效码
    val avgElectricRaw: Int? = null, // pkt10[0x2E]，近 50 km 平均电耗，500 表示零
    val pageStatusWord: Long? = null, // 星光 0x40..43 仅诊断。云朵 0x36 低三位才是真实页码
    val soundWordHigh: Long? = null, // 第二个声音请求字，云朵 0x4C，其他车型 0x54
    val instrumentMonth: Int? = null, // 星光 pkt11[0x06]，云朵日期和时间来自 pkt10[0x25..2B]
    val instrumentDay: Int? = null, // pkt11[0x07]
    val instrumentSecond: Int? = null, // pkt11[0x0A]
    val mcuVersionMinor: Int? = null, // pkt11[0x0C]
    val mcuVersionMajor: Int? = null, // pkt11[0x0D]
    val tirePageUnavailable: Boolean = false, // 星光和云海 pkt10[0x4E] bit 2，云朵 [0x3E] bit 2，整页不显示数值
    val energyFlowRaw: Int? = null, // pkt10[0x3D]，仅原厂 PHEV 能量流页
    val cumulativeAvgFuelRaw: Int? = null, // 仅 F510C pkt10[0x32]
    // 仅允许明确标注单位的独立读数。已核实的 XG10 车况帧没有已知瞬时油耗来源。
    val reportedInstantFuelLPer100Km: Double? = null,
    val parkingRadar: ParkingRadar? = null,
    val motorSpeedRpm: Int? = null,
    val batteryVoltageV: Int? = null,
    val batteryCurrentA: Int? = null,
    val separateSpeedLimitKmh: Int? = null, // 云朵 ADAS_SpdLimit，独立于道路标志和 ACC
    val soundWordExtra: Long? = null, // 云朵第三个声音请求字 0x50
    val combinedFuelRaw: Int? = null, // 星光 S、云海混动 pkt10[0x30]。星光 F510C 没有此原值
    val chargeMinutesRemaining: Int? = null, // 云海充电中 pkt10[0x28]
    val soundProcessingSkipped: Boolean? = null, // 原厂跳过本帧音效处理，声音字仍保留供诊断
) {
    val hasHybridData: Boolean
        get() = vehicleFresh != false && powertrain == "PHEV" && powertrainCode == 1 &&
            (modelId == "F510C" || modelId == "F510S" || modelId == "F410S")

    val energyFlowCode: Int?
        get() = energyFlowRaw?.takeIf { hasHybridData && it in 0..13 }

    /** 与原厂 EngyFlwEngine_Work / NotWork 图一致，不能用于判断发动机转速或是否喷油。 */
    val energyFlowEngineActive: Boolean?
        get() = when (energyFlowCode) {
            null -> null
            0, 3, 11, 12 -> false
            else -> true
        }

    private fun fuelAverage(raw: Int?): Double? =
        raw?.takeIf { hasHybridData && it in 0..0xFFFE }?.div(10.0)

    val last50KmFuelLPer100Km: Double? get() = fuelAverage(avgFuelRaw)
    val combinedFuelLPer100Km: Double?
        get() = when {
            AverageConsumption.reportsCombinedFuel(modelId) -> fuelAverage(combinedFuelRaw)
            modelId == "F510C" && hasHybridData -> AverageConsumption.starlightCombined(avgFuelRaw, avgElectricRaw)
            else -> null
        }
    val last50KmElectricKwhPer100Km: Double?
        get() = avgElectricRaw?.takeIf { AverageConsumption.supports(modelId) && vehicleFresh != false && it in 0..0xfffe }
            ?.let { (it.coerceAtMost(1023) - 500) / 10.0 }
    private val yunhaiCharging: Boolean
        get() = modelId == "F410S" && vehicleFresh != false && driverAssist?.chargingPage == 3
    val chargingPowerKw: Double?
        get() = powerRaw?.takeIf { yunhaiCharging && it in 0..0x7fff && it - 1020 < 10000 }
            ?.let { (it - 1020) / 10.0 }
    val cumulativeFuelLPer100Km: Double?
        get() = if (modelId == "F510C") fuelAverage(cumulativeAvgFuelRaw) else null
    val instantFuelLPer100Km: Double?
        get() = reportedInstantFuelLPer100Km?.takeIf { hasHybridData && it >= 0.0 && it.toFloat().isFinite() }

    val rollingSwitch: Boolean? get() = pageStatusWord?.let {
        if (modelId == "EQ100") (it ushr 3) and 7L == 1L else it and 0x20L != 0L
    }
    val pageStatusNumber: Int? get() = pageStatusWord?.let {
        if (modelId == "EQ100") (it and 7L).toInt() else ((it ushr 1) and 0x0FL).toInt()
    }

    fun hasLamp(key: String): Boolean = activeLamps.contains(key)

    val usesOemTireAlerts: Boolean get() = F510Tpms.supports(modelId) || modelId == "EQ100"

    private fun tireReadingAvailable(index: Int): Boolean =
        vehicleFresh != false && !tirePageUnavailable && index in 0..3 &&
            (!usesOemTireAlerts || F510Tpms.hasReading(tireAlert.getOrElse(index) { -1 }))

    fun tirePressureKpa(index: Int): Int? =
        if (tireReadingAvailable(index)) tireKpa.getOrNull(index)?.takeIf { it > 0 } else null

    fun tireTemperatureC(index: Int): Int? =
        if (tireReadingAvailable(index)) tireTempC.getOrNull(index)?.takeIf { it in -40..126 } else null

    // 云海整页无读数时仍按单轮码 1/4 标警。车辆失联和整页缺数分开判断。
    private fun tireStatusAvailable(index: Int): Boolean =
        vehicleFresh != false && index in 0..3 && (!tirePageUnavailable || modelId == "F410S")

    fun isTireCodeAlert(index: Int): Boolean {
        if (!tireStatusAvailable(index)) return false
        val code = tireAlert.getOrNull(index) ?: return false
        return if (usesOemTireAlerts) F510Tpms.isAlert(code) else code > 0
    }

    /** 保留每个原车告警码的独立位，切换 1/4 时可识别新告警。数值阈值仅保留给旧规则车型。 */
    fun tireWarningFlags(index: Int): Int {
        if (!tireStatusAvailable(index)) return 0
        val codeFlag = if (isTireCodeAlert(index)) 1 shl (1 + tireAlert[index].coerceAtMost(7)) else 0
        if (usesOemTireAlerts) return codeFlag
        val kpa = tireKpa.getOrElse(index) { 0 }
        return codeFlag or when {
            kpa in 1..199 -> 1
            kpa > 295 -> 2
            else -> 0
        }
    }

    fun isTireAbnormal(index: Int): Boolean = tireWarningFlags(index) != 0

    val hybridMode: Int
        get() = if (powertrainCode == 1 && DriverAssistState.supports(modelId))
            ((lampWord2 ushr 17) and 7).toInt().takeIf { it in 1..3 } ?: 0 else 0
    val fuelIndicator: Int
        get() = if (DriverAssistState.supports(modelId))
            ((lampWord2 ushr 20) and 3).toInt().takeIf { it in 1..2 } ?: 0 else 0
    val rearSoundRequested: Boolean?
        get() {
            if (vehicleFresh == false) return null
            if ((modelId == "EQ100" || modelId == "F410S") && soundProcessingSkipped == true) return null
            // 原厂 Rear 音效文件的请求条件。不能据此推断扬声器发声或障碍物位置。
            if (modelId == "EQ100") {
                val a = soundWord ?: return null
                val b = soundWordHigh ?: return null
                val c = soundWordExtra ?: return null
                return (a ushr 6 and 3L) == 1L || (b ushr 4 and 7L) in 1L..4L ||
                    (c ushr 16 and 15L) in 6L..11L
            }
            val mask = when (modelId) {
                "F510C" -> 0x03FF_C003L
                "F510S" -> 0xF000_FFC1L
                "F410S" -> 0xF000_FFDFL
                else -> return null
            }
            return soundWord?.let { (it and mask) != 0L }
        }
    val faultPopupText: String? get() = InstrumentPopups.fault(modelId, faultPopupId)
    val adasPopupText: String? get() = InstrumentPopups.adas(modelId, adasPopupId)

    fun toJson(): JSONObject = JSONObject().apply {
        put("modelId", modelId)
        put("screenWidth", screenWidth)
        put("screenHeight", screenHeight)
        put("uptimeMs", uptimeMs)
        put("powertrain", powertrain)
        put("themeDark", themeDark)
        put("gear", gear)
        put("driveMode", driveMode)
        put("speedKmh", speedKmh)
        put("powerKw", powerKw)
        put("powerPct", powerPct)
        put("soc", soc)
        put("evRangeKm", evRangeKm)
        put("fuelRangeKm", fuelRangeKm)
        put("fuelBars", fuelBars)
        put("odoKm", odoKm)
        put("tripKm", tripKm)
        put("hevOdoKm", hevOdoKm)
        put("curPage", curPage)
        put("allowDisp", allowDisp)
        put("dispMode", dispMode)
        put("animDone", animDone)
        put("faultPopupId", faultPopupId)
        put("adasPopupId", adasPopupId)
        put("tireKpa", JSONArray(tireKpa.toList()))
        put("tireTempC", JSONArray(tireTempC.toList()))
        put("tireAlert", JSONArray(tireAlert.toList()))
        put("tirePageUnavailable", tirePageUnavailable)
        put("lampWord1", lampWord1)
        put("lampWord2", lampWord2)
        put("activeLamps", JSONArray(activeLamps))
        put("swVersion", swVersion)
        put("clockText", clockText)
        put("autoHighBeamMode", autoHighBeamMode)
        put("hdcState", hdcState)
        put("adasCollisionState", adasCollisionState)
        put("brakeRedActive", brakeRedActive)
        put("brakeYellowActive", brakeYellowActive)
        put("gearValid", gearValid)
        put("unknownLampState", unknownLampState)
        put("carBodyWord", carBodyWord)
        put("driverAssist", driverAssist?.toJson()?.apply {
            if (modelId == "EQ100") put("laneDeparture", JSONObject.NULL)
        } ?: JSONObject.NULL)
        put("parkingRadar", parkingRadar?.takeIf { vehicleFresh != false && ParkingRadar.supports(modelId) }?.toJson() ?: JSONObject.NULL)
        val eq = modelId == "EQ100" && vehicleFresh != false
        put("motorSpeedRpm", motorSpeedRpm?.takeIf { eq } ?: JSONObject.NULL)
        put("batteryVoltageV", batteryVoltageV?.takeIf { eq } ?: JSONObject.NULL)
        put("batteryCurrentA", batteryCurrentA?.takeIf { eq } ?: JSONObject.NULL)
        put("separateSpeedLimitKmh", separateSpeedLimitKmh?.takeIf { eq } ?: JSONObject.NULL)
        put("soundWordExtra", soundWordExtra?.takeIf { eq } ?: JSONObject.NULL)
        put("soundProcessingSkipped", soundProcessingSkipped?.takeIf {
            vehicleFresh != false && (modelId == "F410S" || modelId == "EQ100")
        } ?: JSONObject.NULL)
        put("powertrainCode", powertrainCode ?: JSONObject.NULL)
        put("hybridMode", hybridMode)
        put("fuelIndicator", fuelIndicator)
        put("soundWord", soundWord ?: JSONObject.NULL)
        put("vehicleFresh", vehicleFresh ?: JSONObject.NULL)
        put("frameSequence", frameSequence ?: JSONObject.NULL)
        put("frameFlags", frameFlags ?: JSONObject.NULL)
        put("powerRaw", powerRaw ?: JSONObject.NULL)
        put("energyFlowCode", energyFlowCode ?: JSONObject.NULL)
        put("energyFlowEngineActive", energyFlowEngineActive ?: JSONObject.NULL)
        put("last50KmFuelLPer100Km", last50KmFuelLPer100Km ?: JSONObject.NULL)
        put("last50KmElectricKwhPer100Km", last50KmElectricKwhPer100Km ?: JSONObject.NULL)
        put("combinedFuelRaw", combinedFuelRaw?.takeIf { AverageConsumption.reportsCombinedFuel(modelId) && hasHybridData } ?: JSONObject.NULL)
        put("combinedFuelLPer100Km", combinedFuelLPer100Km ?: JSONObject.NULL)
        put("chargeMinutesRemaining", chargeMinutesRemaining?.takeIf { yunhaiCharging && it in 0..59999 } ?: JSONObject.NULL)
        put("chargingPowerKw", chargingPowerKw ?: JSONObject.NULL)
        put("cumulativeAvgFuelRaw", cumulativeAvgFuelRaw ?: JSONObject.NULL)
        put("cumulativeFuelLPer100Km", cumulativeFuelLPer100Km ?: JSONObject.NULL)
        put("instantFuelLPer100Km", instantFuelLPer100Km ?: JSONObject.NULL)
        put("avgFuelRaw", avgFuelRaw ?: JSONObject.NULL)
        put("avgElectricRaw", avgElectricRaw ?: JSONObject.NULL)
        put("pageStatusWord", pageStatusWord ?: JSONObject.NULL)
        put("soundWordHigh", soundWordHigh ?: JSONObject.NULL)
        put("instrumentMonth", instrumentMonth ?: JSONObject.NULL)
        put("instrumentDay", instrumentDay ?: JSONObject.NULL)
        put("instrumentSecond", instrumentSecond ?: JSONObject.NULL)
        put("mcuVersionMinor", mcuVersionMinor ?: JSONObject.NULL)
        put("mcuVersionMajor", mcuVersionMajor ?: JSONObject.NULL)
        put("rollingSwitch", rollingSwitch ?: JSONObject.NULL)
        put("pageStatusNumber", pageStatusNumber ?: JSONObject.NULL)
        put("rearSoundRequested", rearSoundRequested ?: JSONObject.NULL)
        put("faultPopupText", faultPopupText ?: JSONObject.NULL)
        put("adasPopupText", adasPopupText ?: JSONObject.NULL)
    }

    companion object {
        /** 胎温原码 0..255 只能换算出 -40..126°C。未收到当前轮位前不得展示缓存默认值。 */
        const val NO_TIRE_TEMPERATURE = -127

        fun fromJson(raw: String): StandardVehicleState {
            val o = JSONObject(raw)
            fun intArr(name: String, def: Int): IntArray {
                val a = o.optJSONArray(name) ?: return intArrayOf(def, def, def, def)
                return IntArray(4) { i -> a.optInt(i, def) }
            }
            // 缺省与有效零值不同。避免将小数、字符串或越界数字截断为原车码。
            fun unsigned(key: String, max: Long): Long? {
                val value = o.opt(key)
                if (value !is Int && value !is Long) return null
                return (value as Number).toLong().takeIf { it in 0L..max }
            }
            val model = o.optString("modelId", "F510S")
            val live = o.opt("vehicleFresh") != false
            val assist = if (DriverAssistState.supports(o.optString("modelId", "")))
                DriverAssistState.fromJson(o.optJSONObject("driverAssist")) else null
            fun eqInt(key: String, range: IntRange): Int? {
                if (model != "EQ100" || !live) return null
                val value = o.opt(key)
                if (value !is Int && value !is Long) return null
                return (value as Number).toLong().takeIf { it in range.first.toLong()..range.last.toLong() }?.toInt()
            }
            val lamps = mutableListOf<String>()
            val la = o.optJSONArray("activeLamps")
            if (la != null) {
                for (i in 0 until la.length()) lamps.add(la.optString(i))
            }
            return StandardVehicleState(
                modelId = model,
                parkingRadar = if (live && ParkingRadar.supports(model))
                    ParkingRadar.fromJson(o.optJSONObject("parkingRadar")) else null,
                motorSpeedRpm = eqInt("motorSpeedRpm", -32700..32700)?.takeIf { it % 100 == 0 },
                batteryVoltageV = eqInt("batteryVoltageV", 0..65534),
                batteryCurrentA = eqInt("batteryCurrentA", -1000..1000),
                separateSpeedLimitKmh = eqInt("separateSpeedLimitKmh", 30..180)?.takeIf { it % 10 == 0 },
                soundWordExtra = if (live && model == "EQ100") unsigned("soundWordExtra", 0xFFFF_FFFFL) else null,
                soundProcessingSkipped = if (live && (model == "F410S" || model == "EQ100"))
                    o.opt("soundProcessingSkipped") as? Boolean else null,
                screenWidth = o.optInt("screenWidth", 1280),
                screenHeight = o.optInt("screenHeight", 480),
                uptimeMs = o.optLong("uptimeMs", 0L),
                powertrain = o.optString("powertrain", "PHEV"),
                themeDark = o.optBoolean("themeDark", true),
                gear = o.optString("gear", "P"),
                driveMode = o.optString("driveMode", "N"),
                speedKmh = o.optInt("speedKmh", 0),
                powerKw = o.optInt("powerKw", 0),
                powerPct = o.optInt("powerPct", 0),
                soc = o.optInt("soc", 80),
                evRangeKm = o.optInt("evRangeKm", 100),
                fuelRangeKm = o.optInt("fuelRangeKm", 600),
                fuelBars = o.optInt("fuelBars", -1),
                odoKm = o.optLong("odoKm", 0L),
                tripKm = o.optDouble("tripKm", 0.0),
                hevOdoKm = o.optLong("hevOdoKm", 0L),
                curPage = o.optInt("curPage", 0),
                allowDisp = o.optBoolean("allowDisp", false),
                dispMode = o.optInt("dispMode", 0),
                animDone = o.optBoolean("animDone", false),
                faultPopupId = o.optInt("faultPopupId", 0),
                adasPopupId = o.optInt("adasPopupId", 0),
                tireKpa = intArr("tireKpa", 0),
                tireTempC = intArr("tireTempC", NO_TIRE_TEMPERATURE),
                tireAlert = intArr("tireAlert", 0),
                tirePageUnavailable = o.opt("tirePageUnavailable") == true,
                lampWord1 = o.optLong("lampWord1", 0L),
                lampWord2 = o.optLong("lampWord2", 0L),
                activeLamps = lamps,
                swVersion = o.optString("swVersion", ""),
                clockText = o.optString("clockText", "00:00"),
                autoHighBeamMode = o.optInt("autoHighBeamMode", 0),
                hdcState = o.optInt("hdcState", 0),
                adasCollisionState = o.optInt("adasCollisionState", 0),
                brakeRedActive = o.optBoolean("brakeRedActive", false),
                brakeYellowActive = o.optBoolean("brakeYellowActive", false),
                gearValid = o.optBoolean("gearValid", true),
                unknownLampState = o.optBoolean("unknownLampState", false),
                carBodyWord = o.optInt("carBodyWord", 0).takeIf { it in 0..0xFFFF } ?: 0,
                powertrainCode = unsigned("powertrainCode", 255L)?.toInt(),
                soundWord = o.optLong("soundWord", -1L).takeIf { it in 0..0xFFFF_FFFFL },
                vehicleFresh = o.opt("vehicleFresh") as? Boolean,
                frameSequence = unsigned("frameSequence", 0xFFFF_FFFFL),
                frameFlags = unsigned("frameFlags", 255L)?.toInt(),
                powerRaw = unsigned("powerRaw", 65535L)?.toInt(),
                // 从有效工况重建发动机指示，忽略互相矛盾的派生字段。
                energyFlowRaw = unsigned("energyFlowCode", 13L)?.toInt(),
                cumulativeAvgFuelRaw = unsigned("cumulativeAvgFuelRaw", 65535L)?.toInt(),
                reportedInstantFuelLPer100Km = (o.opt("instantFuelLPer100Km") as? Number)?.toDouble()
                    ?.takeIf { it >= 0.0 && it.toFloat().isFinite() },
                avgFuelRaw = unsigned("avgFuelRaw", 65535L)?.toInt(),
                avgElectricRaw = unsigned("avgElectricRaw", 65535L)?.toInt(),
                combinedFuelRaw = if (live && AverageConsumption.reportsCombinedFuel(model) && unsigned("powertrainCode", 255) == 1L &&
                    o.optString("powertrain") == "PHEV") unsigned("combinedFuelRaw", 65535)?.toInt() else null,
                chargeMinutesRemaining = if (live && model == "F410S" && assist?.chargingPage == 3)
                    unsigned("chargeMinutesRemaining", 59999)?.toInt() else null,
                pageStatusWord = unsigned("pageStatusWord", 0xFFFF_FFFFL),
                soundWordHigh = unsigned("soundWordHigh", 0xFFFF_FFFFL),
                instrumentMonth = unsigned("instrumentMonth", 255L)?.toInt()?.takeIf { it in 1..12 },
                instrumentDay = unsigned("instrumentDay", 255L)?.toInt()?.takeIf { it in 1..31 },
                instrumentSecond = unsigned("instrumentSecond", 255L)?.toInt()?.takeIf { it in 0..59 },
                mcuVersionMinor = unsigned("mcuVersionMinor", 255L)?.toInt(),
                mcuVersionMajor = unsigned("mcuVersionMajor", 255L)?.toInt(),
                driverAssist = assist,
            )
        }
    }
}
