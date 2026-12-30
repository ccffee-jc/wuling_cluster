package org.wulingcluster.theme

import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

/** 失联时三个字段都被清空。有效的全零帧与缺失信号必须区分。 */
internal fun StandardVehicleState.validBodyWord(): Int? {
    if (!DriverAssistState.supports(modelId)) return null
    if (carBodyWord == 0 && driverAssist == null && powertrainCode == null) return null
    return NavCarSignals.visibleWord(modelId, carBodyWord)
}

/** 10011 的 pkt10[0x10..0x11]。灯位是当前相位，不能从挡位、告警灯或本地时钟推算。 */
object NavCarSignals {
    internal const val LEFT_FRONT = 0x0001
    internal const val RIGHT_FRONT = 0x0002
    internal const val LEFT_REAR = 0x0004
    internal const val RIGHT_REAR = 0x0008
    internal const val TAIL = 0x0020
    internal const val LOW_BEAM = 0x0040
    internal const val HIGH_BEAM = 0x0080
    internal const val TURN_LEFT = 0x0100
    internal const val TURN_RIGHT = 0x0200
    internal const val POSITION = 0x0400
    internal const val REAR_FOG = 0x1000
    internal const val BRAKE = 0x2000
    internal const val REVERSE = 0x8000
    const val MASK = LEFT_FRONT or RIGHT_FRONT or LEFT_REAR or RIGHT_REAR or TAIL or
        LOW_BEAM or HIGH_BEAM or TURN_LEFT or TURN_RIGHT or POSITION or REAR_FOG or BRAKE or REVERSE

    fun visibleWord(modelId: String?, raw: Int): Int = when (modelId) {
        "F510C", "F510S", "F410S" -> raw and MASK
        else -> 0
    }
}

/** 固件控件相对 NomCar 的原始偏移，按数组顺序叠加。车门和前照灯光束可延伸到底图之外。 */
internal class NavCarLayer(
    val name: String,
    val x: Int,
    val y: Int,
    val mask: Int = 0,
    val expected: Int = mask,
) {
    val beamReach = if (mask == NavCarSignals.LOW_BEAM || mask == NavCarSignals.HIGH_BEAM) -y else 0

    fun topFromNose(scale: Float, beamScale: Float) = y * if (beamReach > 0) beamScale else scale

    fun visible(word: Int): Boolean = word and mask == expected

    fun resource(modelId: String): String =
        if (this === NavCarLayout.originalS) F510sNavVectorAssets.OEM_CAR_RESOURCE
        else "/org/wulingcluster/theme/navcar/$modelId/$name.png"
}

internal object NavCarLayout {
    val f510c = with(NavCarSignals) {
        arrayOf(
            NavCarLayer("NomCar", 0, 0),
            NavCarLayer("NomCarDoorTailC", 36, 12, TAIL, 0),
            NavCarLayer("NomCarDoorTailO", 36, 12, TAIL),
            NavCarLayer("NomCarDoorLeftFC", -2, -1, LEFT_FRONT, 0),
            NavCarLayer("NomCarDoorLeftFO", -2, -1, LEFT_FRONT),
            NavCarLayer("NomCarDoorLeftRC", -5, 6, LEFT_REAR, 0),
            NavCarLayer("NomCarDoorLeftRO", -5, 6, LEFT_REAR),
            NavCarLayer("NomCarDoorRightFC", 88, -2, RIGHT_FRONT, 0),
            NavCarLayer("NomCarDoorRightFO", 88, -2, RIGHT_FRONT),
            NavCarLayer("NomCarDoorRightRC", 88, 6, RIGHT_REAR, 0),
            NavCarLayer("NomCarDoorRightRO", 88, 6, RIGHT_REAR),
            NavCarLayer("NomCarTurnLeft", 23, 7, TURN_LEFT or LEFT_FRONT, TURN_LEFT),
            NavCarLayer("NomCarTurnLeft_DoorOpen", 20, 4, TURN_LEFT or LEFT_FRONT),
            NavCarLayer("NomCarTurnRight", 87, 7, TURN_RIGHT or RIGHT_FRONT, TURN_RIGHT),
            NavCarLayer("NomCarTurnRight_DoorOpen", 87, 3, TURN_RIGHT or RIGHT_FRONT),
            NavCarLayer("NomCarPosition_DoorClose", 21, 41, POSITION or TAIL, POSITION),
            NavCarLayer("NomCarPositionL_DoorOpen", 21, 35, POSITION or TAIL),
            NavCarLayer("NomCarPositionM_DoorOpen", 38, 9, POSITION or TAIL),
            NavCarLayer("NomCarPositionR_DoorOpen", 91, 38, POSITION or TAIL),
            NavCarLayer("NomCarReversingLight", 52, 72, REVERSE),
            NavCarLayer("NomCarRearFog", 50, 70, REAR_FOG),
            NavCarLayer("NomCarBrakeL", 21, 34, BRAKE),
            NavCarLayer("NomCarBrakeR", 91, 41, BRAKE),
            NavCarLayer("NomCarBrakeH", 56, 31, BRAKE or TAIL, BRAKE),
            NavCarLayer("NomCarHighBeam", 30, -27, HIGH_BEAM),
            NavCarLayer("NomCarLowBeam", 22, -15, LOW_BEAM),
        )
    }

    // 原车底图已含闭合尾门。侧门仍需独立叠加，后视镜在前门图中。
    val originalS = NavCarLayer("f510s_oem_ego_car_rear", 0, 0, NavCarSignals.TAIL, 0)

    val f510s = with(NavCarSignals) {
        val left = TURN_LEFT or LEFT_FRONT or TAIL
        val right = TURN_RIGHT or RIGHT_FRONT or TAIL
        arrayOf(
            originalS,
            NavCarLayer("NomCar", 0, 0, TAIL),
            NavCarLayer("NomCarDoorTailO", 31, 1, TAIL),
            NavCarLayer("NomCarDoorLeftFC", 1, 0, LEFT_FRONT, 0),
            NavCarLayer("NomCarDoorLeftFO", 1, 0, LEFT_FRONT),
            NavCarLayer("NomCarDoorLeftRC", -6, 6, LEFT_REAR, 0),
            NavCarLayer("NomCarDoorLeftRO", -6, 6, LEFT_REAR),
            NavCarLayer("NomCarDoorRightFC", 86, 0, RIGHT_FRONT, 0),
            NavCarLayer("NomCarDoorRightFO", 86, 0, RIGHT_FRONT),
            NavCarLayer("NomCarDoorRightRC", 86, 6, RIGHT_REAR, 0),
            NavCarLayer("NomCarDoorRightRO", 86, 6, RIGHT_REAR),
            NavCarLayer("NomCarReversingLight", 50, 64, REVERSE),
            NavCarLayer("NomCarRearFog", 50, 64, REAR_FOG),
            NavCarLayer("NomCarBrakeL", 27, 35, BRAKE or TAIL, BRAKE),
            NavCarLayer("NomCarBrakeL_RO", 26, 3, BRAKE or TAIL),
            NavCarLayer("NomCarBrakeR", 72, 35, BRAKE or TAIL, BRAKE),
            NavCarLayer("NomCarBrakeR_RO", 74, 3, BRAKE or TAIL),
            NavCarLayer("NomCarBrakeH", 48, 15, BRAKE or TAIL, BRAKE),
            NavCarLayer("NomCarPosition_DoorClose", 19, 32, POSITION or TAIL, POSITION),
            NavCarLayer("NomCarPositionL_DoorOpen", 19, 33, POSITION or TAIL),
            NavCarLayer("NomCarPositionH_DoorOpen", 27, 0, POSITION or TAIL),
            // F 表示同侧前门，R 表示尾门。后排侧门不改变转向灯位置。
            NavCarLayer("NomCarTurnLeft_FCRC", 21, 2, left, TURN_LEFT),
            NavCarLayer("NomCarTurnLeft_FCRO", 21, 2, left, TURN_LEFT or TAIL),
            NavCarLayer("NomCarTurnLeft_FORC", 19, 2, left, TURN_LEFT or LEFT_FRONT),
            NavCarLayer("NomCarTurnLeft_FORO", 19, 2, left),
            NavCarLayer("NomCarTurnRight_FCRC", 75, 7, right, TURN_RIGHT),
            NavCarLayer("NomCarTurnRight_FCRO", 75, 2, right, TURN_RIGHT or TAIL),
            NavCarLayer("NomCarTurnRight_FORC", 75, 5, right, TURN_RIGHT or RIGHT_FRONT),
            NavCarLayer("NomCarTurnRight_FORO", 75, 2, right),
            NavCarLayer("NomCarLowBeam", -4, -94, LOW_BEAM),
            NavCarLayer("NomCarHighBeam", -6, -85, HIGH_BEAM),
        )
    }
}
