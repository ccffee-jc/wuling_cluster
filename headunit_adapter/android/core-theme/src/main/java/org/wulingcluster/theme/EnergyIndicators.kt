package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.roundToInt
import org.wulingcluster.sdk.StandardVehicleState

/** 云海低电量由独立灯位给出，不能用 SOC 百分比推断。 */
internal val StandardVehicleState.lowBattery: Boolean
    get() = if (modelId == "F410S") vehicleFresh != false && hasLamp("soc_low") else soc in 0..20

/** 原车 1% 仍有 2% 的可见条宽，仅用于绘制，不改读数、绑定或自定义量程。 */
internal val StandardVehicleState.batteryBarPercent: Int
    get() = if (modelId == "F410S" && soc == 1) 2 else soc

internal fun ThemeWidget.barValue(s: StandardVehicleState, raw: Float): Float =
    if (binding == "soc" && min == 0f && max == 100f && !reverse && raw == 1f && s.soc == 1)
        s.batteryBarPercent.toFloat() else raw

internal fun StandardVehicleState.socStyleChanged(other: StandardVehicleState): Boolean =
    (modelId == "F410S" || other.modelId == "F410S") &&
        (modelId != other.modelId || lowBattery != other.lowBattery)

/** 兼容已导出的能源卡、分段条。仅替换内置红色状态的首个条件，保留作者的比较式。 */
internal fun ThemeWidget.isDefaultBatteryAlert(style: StateStyle): Boolean {
    if (style.conditions.firstOrNull() != "le:battery.soc:20" ||
        style.colorDark != "#ff626b" || style.colorLight != "#ad1936" ||
        style.conditions.size != 1 && !(style.conditions.size == 2 && style.conditions[1] == "powertrain:EV")
    ) return false
    return when {
        visual == GaugeTemplates.SEGMENT_TRACK || visual == BasicTemplates.PROGRESS_FILL -> binding == "soc"
        colorDark != "#68d9ba" || colorLight != "#006757" -> false
        type == WidgetType.TEXT -> binding == "soc"
        type == WidgetType.BACKGROUND -> binding.isEmpty() && effects?.shape?.kind == EffectShape.RECT
        else -> false
    }
}

/**
 * F510C / F510S 原厂 FuelOil_bar 的刻度。pkt10[0x3A] 是原始值，
 * 油表指示比例不能用于反推油箱升数。加油机图标另外读取灯字。
 */
internal object FuelGauge {
    fun valid(raw: Int) = raw in 0..100

    fun low(raw: Int) = raw in 0..14

    fun fraction(raw: Int): Float = when (raw) {
        in 8..50 -> raw / 100f
        in 51..90 -> raw / 91f
        in 91..100 -> 1f
        else -> 0f
    }

    fun reading(raw: Int): String =
        if (valid(raw)) "${(fraction(raw) * 100).roundToInt()}%" else "—"
}

/** 行驶动力指示独立于经济/标准/运动模式，未知值不画。 */
internal enum class HybridIndicator(val label: String, private val night: Int, private val day: Int) {
    EV("EV", 0xFF46E47A.toInt(), 0xFF007638.toInt()),
    HEV("HEV", 0xFF46E47A.toInt(), 0xFF007638.toInt()),
    EV_BLUE("EV", 0xFF5CA7FF.toInt(), 0xFF075EBE.toInt());

    fun color(isDay: Boolean): Int = if (isDay) day else night

    companion object {
        fun resolve(mode: Int): HybridIndicator? = when (mode) {
            1 -> EV
            2 -> HEV
            3 -> EV_BLUE
            else -> null
        }
    }
}

/** F510S 和 F510C 的四张共用原图，1 是夜间浅图，2 是日间深图。 */
internal enum class FuelArtwork(name: String) {
    NORMAL_NIGHT("FuelOil_ICON1"),
    NORMAL_DAY("FuelOil_ICON2"),
    AMBER_NIGHT("FuelOil_ICONy1"),
    AMBER_DAY("FuelOil_ICONy2");

    val path = "/org/wulingcluster/theme/navenergy/$name.png"
    val bitmap: Bitmap? by lazy {
        try {
            FuelArtwork::class.java.getResourceAsStream(path)?.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        fun resolve(signal: Int, isDay: Boolean): FuelArtwork? = when (signal) {
            1 -> if (isDay) NORMAL_DAY else NORMAL_NIGHT
            2 -> if (isDay) AMBER_DAY else AMBER_NIGHT
            else -> null
        }
    }
}
