package org.wulingcluster.renderer

import org.wulingcluster.renderer.ClusterCompositorEngine.VisibleFingerprint
import org.wulingcluster.theme.L31Regions

/** Only listed changes have a bounded repaint. Any other field, including future keys, repaints all. */
internal fun partialRegion(
    previous: VisibleFingerprint?, current: VisibleFingerprint, navigation: Boolean,
    road: Boolean, blink: Boolean, motion: Boolean, musicTick: Boolean,
    motionRegion: Int = L31Regions.LEFT,
): Int = with(L31Regions) {
    val a = previous ?: return ALL
    val b = current
    var mask = 0
    if (road) mask = mask or CENTER
    if (blink) {
        mask = mask or TOP or LEFT
        if (b.navAssistDisplay.laneChange != 0) mask = mask or CENTER
    }
    if (motion) mask = mask or motionRegion
    if (musicTick && b.musicStateVersion != Long.MIN_VALUE) mask = mask or (if (navigation) BAY else CENTER)
    if (a != b) {
        // 原车提示、驻车充电和泊车雷达都在道路内，清空时也要还原道路。
        if (a.faultPopupId != b.faultPopupId || a.adasPopupId != b.adasPopupId ||
            a.navChargingFallbackId != b.navChargingFallbackId || a.navParkingRadarWord != b.navParkingRadarWord
        ) {
            if (!navigation) return ALL
            mask = mask or CENTER
        }
        // 接管图标和路面提示不在同一个区域，进入和解除都必须刷新两处。
        if (a.navAssistDisplay != b.navAssistDisplay) {
            mask = mask or CENTER
            if (a.navAssistDisplay.takeover != b.navAssistDisplay.takeover) mask = mask or LEFT
        }
        // Layout, palette, mode and any unclassified dependency must restore the full background.
        val known = a.copy(
            speedKmh = b.speedKmh, powerKw = b.powerKw, powerPct = b.powerPct,
            soc = b.soc, evRangeKm = b.evRangeKm, fuelRangeKm = b.fuelRangeKm, fuelBars = b.fuelBars,
            yunhaiBatteryLow = b.yunhaiBatteryLow,
            hybridMode = b.hybridMode, fuelIndicator = b.fuelIndicator, odoKm = b.odoKm,
            tripTenths = b.tripTenths, hevOdoKm = b.hevOdoKm, clockText = b.clockText,
            faultPopupId = b.faultPopupId, adasPopupId = b.adasPopupId,
            navChargingFallbackId = b.navChargingFallbackId, navAssistDisplay = b.navAssistDisplay,
            navParkingRadarWord = b.navParkingRadarWord,
            lampWord1 = b.lampWord1, lampWord2 = b.lampWord2, activeLamps = b.activeLamps,
            autoHighBeamMode = b.autoHighBeamMode, hdcState = b.hdcState,
            adasCollisionState = b.adasCollisionState, brakeRedActive = b.brakeRedActive,
            brakeYellowActive = b.brakeYellowActive, unknownLampState = b.unknownLampState,
            tireKpaValues = b.tireKpaValues, tireTempValues = b.tireTempValues, tireAlertValues = b.tireAlertValues,
            panelAlerts = b.panelAlerts, tireReadingsUnavailable = b.tireReadingsUnavailable,
            navVisibleVersion = b.navVisibleVersion, navLightRemainingSec = b.navLightRemainingSec,
            navSafetyAlertHash = b.navSafetyAlertHash, navTrafficLightItemsHash = b.navTrafficLightItemsHash,
            navCarBodyWord = b.navCarBodyWord, navWorkingIndicator = b.navWorkingIndicator,
            navSetSpeedStyle = b.navSetSpeedStyle, navSetSpeedKmh = b.navSetSpeedKmh,
            musicStateVersion = b.musicStateVersion,
        )
        if (known != b) return ALL
        if (a.speedKmh != b.speedKmh ||
            a.navWorkingIndicator != b.navWorkingIndicator || a.navSetSpeedKmh != b.navSetSpeedKmh ||
            a.navSetSpeedStyle != b.navSetSpeedStyle
        ) mask = mask or LEFT
        if (a.powerKw != b.powerKw || a.powerPct != b.powerPct) mask = mask or POWER
        if (a.soc != b.soc || a.yunhaiBatteryLow != b.yunhaiBatteryLow ||
            a.evRangeKm != b.evRangeKm || a.fuelRangeKm != b.fuelRangeKm ||
            a.fuelBars != b.fuelBars || a.hybridMode != b.hybridMode || a.fuelIndicator != b.fuelIndicator
        ) mask = mask or ENERGY
        if (a.odoKm != b.odoKm || a.tripTenths != b.tripTenths || a.hevOdoKm != b.hevOdoKm)
            mask = mask or ODO or BAY
        if (a.clockText != b.clockText) mask = mask or TOP
        if (a.navVisibleVersion != b.navVisibleVersion || a.navLightRemainingSec != b.navLightRemainingSec ||
            a.navSafetyAlertHash != b.navSafetyAlertHash || a.navTrafficLightItemsHash != b.navTrafficLightItemsHash ||
            a.navCarBodyWord != b.navCarBodyWord || navigation && (a.speedKmh <= 0) != (b.speedKmh <= 0)
        ) mask = mask or CENTER
        if (a.musicStateVersion != b.musicStateVersion) {
            // A disappearing track can also change the automatic panel.
            mask = mask or BAY
            if (!navigation) mask = mask or CENTER
        }
        val lamps = a.lampWord1 != b.lampWord1 || a.lampWord2 != b.lampWord2 ||
            a.activeLamps != b.activeLamps || a.autoHighBeamMode != b.autoHighBeamMode ||
            a.hdcState != b.hdcState || a.adasCollisionState != b.adasCollisionState ||
            a.brakeRedActive != b.brakeRedActive || a.brakeYellowActive != b.brakeYellowActive ||
            a.unknownLampState != b.unknownLampState
        if (lamps) mask = mask or TOP
        // The two arrows live in TOP. The car's independent turn lights are keyed by
        // navCarBodyWord above. All other lamp transitions may switch to a warning panel.
        val panelLampChange = lamps && !onlyTurnChange(a, b)
        if (panelLampChange || a.tireKpaValues != b.tireKpaValues || a.tireTempValues != b.tireTempValues ||
            a.tireAlertValues != b.tireAlertValues || a.panelAlerts != b.panelAlerts ||
            a.tireReadingsUnavailable != b.tireReadingsUnavailable
        ) mask = mask or BAY or CENTER
    }
    // LEFT 已包含功率区，混合变化只恢复和绘制一次。
    if (mask and LEFT != 0) mask = mask and POWER.inv()
    if (mask == 0) ALL else mask
}

private fun onlyTurnChange(a: VisibleFingerprint, b: VisibleFingerprint): Boolean {
    if ((a.lampWord1 xor b.lampWord1) and 0xc0L.inv() != 0L ||
        a.lampWord2 != b.lampWord2 || a.autoHighBeamMode != b.autoHighBeamMode ||
        a.hdcState != b.hdcState || a.adasCollisionState != b.adasCollisionState ||
        a.brakeRedActive != b.brakeRedActive || a.brakeYellowActive != b.brakeYellowActive ||
        a.unknownLampState != b.unknownLampState
    ) return false
    fun String.isTurn() = this == "turn_left" || this == "turn_right"
    var j = 0
    for (lamp in a.activeLamps) {
        if (lamp.isTurn()) continue
        while (j < b.activeLamps.size && b.activeLamps[j].isTurn()) j++
        if (b.activeLamps.getOrNull(j++) != lamp) return false
    }
    while (j < b.activeLamps.size && b.activeLamps[j].isTurn()) j++
    return j == b.activeLamps.size
}

/** A merged damage list can expand beyond half the screen. Rebuild the same pixels
 * whose Q100 bits will be cleared, including the top bar on a full repaint. */
internal fun paintRegions(request: Int, damage: org.wulingcluster.theme.DirtyRects, navigation: Boolean): Int {
    L31Regions.addDamage(request, damage, officialNavigation = navigation)
    return if (damage.full) L31Regions.ALL else request
}
