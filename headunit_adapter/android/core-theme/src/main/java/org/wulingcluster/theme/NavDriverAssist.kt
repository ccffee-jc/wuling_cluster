package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

/** 车辆巡航独立于高德道路巡航。合成器和画布共用同一组可见性条件和单调时钟。 */
object NavDriverAssist {
    private const val HALF_PERIOD_MS = 500L

    internal fun forVehicle(state: StandardVehicleState): DriverAssistState? =
        if (state.vehicleFresh != false && DriverAssistState.supports(state.modelId)) state.driverAssist else null

    /** 真实指示灯即使处于闪烁的灭相也要保留空位，未知状态和无效设定值也不能被样例覆盖。 */
    fun canShowLocalExample(state: StandardVehicleState): Boolean {
        if (!DriverAssistState.supports(state.modelId)) return false
        val assist = state.driverAssist ?: return true
        return assist.workingIndicator == 0 && assist.setSpeedStyle == 0
    }

    fun visibleIndicator(state: DriverAssistState?): Int =
        state?.workingIndicator?.takeIf { it in 1..5 } ?: 0

    fun visibleStyle(state: DriverAssistState?): Int {
        if (state == null || (state.setSpeedKmh ?: 0) !in 1..254) return 0
        return state.setSpeedStyle.takeIf { it in 1..3 } ?: 0
    }

    fun nextBlinkDeadlineMs(state: DriverAssistState?, elapsedMs: Long): Long? {
        if (visibleIndicator(state) != 1) return null
        val now = elapsedMs.coerceAtLeast(0L)
        val remaining = HALF_PERIOD_MS - now % HALF_PERIOD_MS
        return if (now <= Long.MAX_VALUE - remaining) now + remaining else null
    }

    internal fun indicatorArtwork(state: DriverAssistState?, elapsedMs: Long): AssistArtwork? =
        when (visibleIndicator(state)) {
            1 -> if ((elapsedMs.coerceAtLeast(0L) / HALF_PERIOD_MS) % 2L == 0L) AssistArtwork.CRUISE else null
            2 -> AssistArtwork.CRUISE
            3 -> AssistArtwork.WHEEL_P
            4 -> AssistArtwork.WHEEL_B
            5 -> AssistArtwork.WHEEL_G
            else -> null
        }

    internal fun speedArtwork(state: DriverAssistState?): AssistArtwork? = when (visibleStyle(state)) {
        1 -> AssistArtwork.SET_BLUE
        2 -> AssistArtwork.SET_GRAY
        3 -> AssistArtwork.SET_LV01
        else -> null
    }

    // 主车速读数右侧、中央导航左侧的空白带。固定两行，闪烁时设定值不移动。
    internal const val LEFT = 311f
    internal const val RIGHT = 373f
    internal const val CX = (LEFT + RIGHT) * .5f
    internal const val SIZE = RIGHT - LEFT
    internal const val INDICATOR_Y = 213f
    internal const val SPEED_Y = 280f
    internal const val LABEL_BASELINE = 328f
}

/** 两款仪表共用原厂 PNG，逐张按需解码，与普通 45 灯分开。 */
internal enum class AssistArtwork(nameInRom: String) {
    CRUISE("ADAS_ADASWkIndLtLV01"),
    WHEEL_P("ADAS_ADASWkIndLtP"),
    WHEEL_B("ADAS_ADASWkIndLtB"),
    WHEEL_G("ADAS_ADASWkIndLtG"),
    SET_BLUE("ADAS_ACCSetB"),
    SET_GRAY("ADAS_ACCSetG"),
    SET_LV01("ADAS_ACCSetLv01");

    private val icon = AssistIcon(nameInRom)
    val path get() = icon.path
    val bitmap get() = icon.bitmap
}

/** 同一张原厂图只解码一次。巡航灯和目标图共用资源目录。 */
internal class AssistIcon(nameInRom: String) {
    val path = "/org/wulingcluster/theme/navassist/$nameInRom.png"
    val bitmap: Bitmap? by lazy {
        try {
            AssistIcon::class.java.getResourceAsStream(path)?.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }
    }
}
