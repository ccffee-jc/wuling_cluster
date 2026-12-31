package org.wulingcluster.theme

import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

/** 与合成器共用同一判定，原车弹窗无需满足驻车条件。 */
object NavRoadMessages {
    /** 仅把明确要求当前接管的原车弹窗用于红色方向盘。历史未接管、轻转方向盘不在此列。 */
    fun requiresTakeover(state: StandardVehicleState): Boolean = state.vehicleFresh != false && when (state.adasPopupId) {
        5, 6, 14 -> DriverAssistState.supports(state.modelId)
        in 56..58, 66 -> state.modelId == "F510S"
        in 60..62 -> state.modelId == "F410S"
        else -> false
    }

    internal fun chargingId(modelId: String) = if (modelId == "EQ100") 48 else 62

    fun chargingFallbackId(state: StandardVehicleState): Int {
        if (state.vehicleFresh == false || state.faultPopupId > 0 || !state.gearValid || state.gear != "P" || state.speedKmh != 0 ||
            !DriverAssistState.supports(state.modelId)
        ) return 0
        // 上电时下电页编号可为 0，充电灯和插枪灯仍然有效。
        val charging = chargingId(state.modelId)
        return when (state.driverAssist?.chargingPage) {
            4 -> charging + 1
            3 -> charging
            2 -> charging - 1
            else -> when {
                state.hasLamp("charging_status") -> charging
                state.hasLamp("charging_line") -> charging - 1
                else -> 0
            }
        }
    }
}

internal enum class RoadMessageTone { VEHICLE, ASSIST, CHARGE, WARNING, URGENT }

/** 只保留当前帧的两路消息。路面动画不重新查表、拼接字符串或启动独立计时器。 */
internal class RoadMessageState {
    private var model = ""
    private var vehicleId = 0
    private var assistId = 0
    private var signals = NavAssistDisplay.NONE
    var vehicle = ""
        private set
    var assist = ""
        private set
    var vehicleTone = RoadMessageTone.VEHICLE
        private set
    var assistTone = RoadMessageTone.ASSIST
        private set
    // 原车两路弹窗并发时，独立告警与较短的弹窗同排，避免覆盖任何原文。
    var extra = ""
        private set
    var extraTone = RoadMessageTone.ASSIST
        private set

    fun update(state: StandardVehicleState, display: NavAssistDisplay = NavAssistDisplay.resolve(state)): Boolean {
        // 外部快照可能只置失联标志，仍保留上一帧的编号和驾驶辅助字。
        val live = state.vehicleFresh != false
        val id = if (!live) 0 else if (state.faultPopupId > 0) state.faultPopupId else NavRoadMessages.chargingFallbackId(state)
        val adasId = if (live) state.adasPopupId else 0
        if (model == state.modelId && vehicleId == id && assistId == adasId &&
            signals.takeover == display.takeover && signals.laneDeparture == display.laneDeparture &&
            signals.rearCollision == display.rearCollision && signals.memoryDriving == display.memoryDriving
        ) return false
        signals = display
        model = state.modelId
        vehicleId = id
        assistId = adasId
        val charging = NavRoadMessages.chargingId(model)
        val text = when (id) {
            0 -> null
            state.faultPopupId -> state.faultPopupText
            charging - 1 -> "充电线已连接"
            charging -> "正在充电中"
            charging + 1 -> "充电已完成"
            else -> null
        }
        vehicle = if (id == 0) "" else text ?: "未收录的车辆提示 #$id"
        val adas = state.adasPopupText
        assist = if (assistId <= 0) "" else adas ?: "未收录的驾驶辅助提示 #$assistId"
        // 颜色只强调原文里明确的停车、危险和接管指令，未知编号不套用其他车型的语义。
        vehicleTone = when {
            text == null -> RoadMessageTone.VEHICLE
            id in (charging - 1)..(charging + 1) -> RoadMessageTone.CHARGE
            id == 1 || id == 44 || (id == 5 && model != "EQ100") ||
                ((id == 11 || id == 86) && model == "F510S") ||
                ((id == 11 || id == 85 || id == 87) && model == "F410S") ->
                RoadMessageTone.URGENT
            else -> RoadMessageTone.VEHICLE
        }
        val known = if (adas == null) 0 else assistId
        val takeoverPopup = NavRoadMessages.requiresTakeover(state)
        val departurePopup = known == 40 || (model == "F510S" && known == 66) ||
            (model == "F410S" && known == 60)
        val rearPopup = known == 4 || known in 41..44 || (model == "F410S" && known in 67..69)
        assistTone = when {
            known in 1..4 || takeoverPopup || (departurePopup && display.laneDeparture == 1) -> RoadMessageTone.URGENT
            departurePopup || rearPopup -> RoadMessageTone.WARNING
            else -> RoadMessageTone.ASSIST
        }

        // 弹窗和工作位可各自出现。按含义去重，保留如施工、急弯等原车给出的接管原因。
        val red = display.takeover in 2..3 && !takeoverPopup
        val blue = display.takeover == 1 && !takeoverPopup && known != 7 && known != 51
        val departure = display.laneDeparture != 0 && !departurePopup
        val rear = display.rearCollision && !rearPopup
        extra = if (red || blue || departure || rear) buildString {
            if (red) append("请立即接管") else if (blue) append("接管提醒")
            if (departure) {
                if (isNotEmpty()) append('·')
                append("车道偏离")
            }
            if (rear) {
                if (isNotEmpty()) append('·')
                append("小心后车")
            }
        } else ""
        extraTone = when {
            red || (departure && display.laneDeparture == 1) -> RoadMessageTone.URGENT
            departure || rear -> RoadMessageTone.WARNING
            else -> RoadMessageTone.ASSIST
        }
        if (assist.isEmpty()) {
            // 12/13 激活、退出及各类异常由原车弹窗给出。蓝色状态仅作补充，灰灯或缺帧不推断退出。
            assist = when {
                extra.isNotEmpty() -> extra
                display.memoryDriving == 2 && vehicle.isEmpty() -> InstrumentSignals.pilotTitle(model)
                else -> ""
            }
            assistTone = extraTone
            extra = ""
        }
        return true
    }
}
