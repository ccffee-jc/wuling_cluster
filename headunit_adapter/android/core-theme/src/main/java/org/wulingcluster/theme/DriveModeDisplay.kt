package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** pkt10[0x3B] 原字符区分大小写。仅配色可共用，模式名称始终取当前帧。 */
internal enum class DriveModeDisplay(val label: String, val english: String, val paletteKey: String) {
    STANDARD("标准", "STANDARD", "N"),
    ECO("经济", "ECO", "E"),
    ECO_PLUS("经济+", "ECO+", "E"),
    SPORT("运动", "SPORT", "S"),
    PERSONAL("个性化", "PERSONAL", "N"),
    UNKNOWN("—", "—", "N");

    companion object {
        fun resolve(raw: String, modelId: String?): DriveModeDisplay = when (raw) {
            "E" -> ECO
            "e" -> ECO_PLUS
            "N", "n", "" -> STANDARD
            "S", "s" -> SPORT
            "P" -> if (modelId == "F510S" || modelId == "F410S") PERSONAL else UNKNOWN
            else -> UNKNOWN
        }
    }
}

internal val StandardVehicleState.driveModeDisplay: DriveModeDisplay
    get() = DriveModeDisplay.resolve(driveMode, modelId)
