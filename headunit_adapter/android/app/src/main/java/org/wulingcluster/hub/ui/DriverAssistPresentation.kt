package org.wulingcluster.hub.ui

import org.wulingcluster.protocol.ClusterLinkSnapshot
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.InstrumentSignals
import org.wulingcluster.theme.L31AuroraWingLogic

internal fun ClusterLinkSnapshot.matches(state: StandardVehicleState) =
    vehicleFresh && state.vehicleFresh != false && deviceInfo.modelId == state.modelId

internal fun StandardVehicleState.driveModeReading(): String {
    val label = L31AuroraWingLogic.formatDriveMode(driveMode, modelId)
    return when {
        driveMode.isBlank() -> "—"
        label == "—" -> "原值 $driveMode"
        else -> "$label（$driveMode）"
    }
}

internal fun Int.displayModeName() = when (this) {
    0 -> "原车"
    1 -> "欢迎画面"
    2 -> "全屏"
    3 -> "局部开窗"
    4 -> "HUD"
    else -> "未知"
}

internal fun Int.lampCode(vararg values: String) = values.getOrNull(this) ?: "未知码 $this"

internal fun DriverAssistState.indicatorLabel() = InstrumentSignals.indicatorLabel(this)
internal fun DriverAssistState.speedLabel() = InstrumentSignals.speedLabel(this)
internal fun DriverAssistState.gapLabel() = InstrumentSignals.gapLabel(this)
internal fun DriverAssistState.speedSignLabel() = InstrumentSignals.speedSignLabel(this)
internal fun DriverAssistState.targetLabel() = InstrumentSignals.targetLabel(this)

internal fun popupLabel(id: Int, text: String?) = when {
    id == 0 -> "无"
    text == null -> "#$id  未收录"
    else -> "#$id  $text"
}

internal fun DriverAssistState.assistReadings() = InstrumentSignals.assistReadings(this)
internal fun StandardVehicleState.instrumentReadings() = InstrumentSignals.instrumentReadings(this)

// 未连接时保留所有项目的位置，但不用模拟车况填充数值。
internal fun emptyInstrumentReadings(modelId: String): List<Pair<String, String>> =
    (InstrumentSignals.assistReadings(DriverAssistState(0, 0), modelId) + StandardVehicleState().instrumentReadings())
        .map { it.first to "—" }

internal val bodyBits = InstrumentSignals.bodyBits
