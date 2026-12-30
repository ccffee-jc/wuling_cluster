package org.wulingcluster.hub

import org.wulingcluster.sdk.StandardVehicleState

/** 清空失效的显示信号，不产生一次虚假的灯位变化广播。 */
internal fun StandardVehicleState.withoutInstrumentSignals() = copy(
    vehicleFresh = false, frameSequence = null, frameFlags = null, powerRaw = null,
    energyFlowRaw = null, cumulativeAvgFuelRaw = null, reportedInstantFuelLPer100Km = null,
    avgFuelRaw = null, avgElectricRaw = null, pageStatusWord = null, soundWordHigh = null,
    parkingRadar = null, motorSpeedRpm = null, batteryVoltageV = null, batteryCurrentA = null,
    separateSpeedLimitKmh = null, soundWordExtra = null, soundProcessingSkipped = null,
    combinedFuelRaw = null, chargeMinutesRemaining = null,
    instrumentMonth = null, instrumentDay = null, instrumentSecond = null,
    mcuVersionMinor = null, mcuVersionMajor = null,
    driverAssist = null, soundWord = null, powertrainCode = null,
    faultPopupId = 0, adasPopupId = 0, carBodyWord = 0,
    lampWord1 = 0, lampWord2 = 0, activeLamps = emptyList(),
    autoHighBeamMode = 0, hdcState = 0, adasCollisionState = 0,
    brakeRedActive = false, brakeYellowActive = false, unknownLampState = false,
)
