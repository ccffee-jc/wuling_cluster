package org.wulingcluster.protocol

import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.wulingcluster.sdk.ClusterTopics
import org.wulingcluster.sdk.StandardVehicleState

/** A snapshot can be shared by AIDL and all WS peers. Serialization runs on a consumer. */
class VehicleSnapshot(val state: StandardVehicleState) {
    val json by lazy { state.toJson().toString() }
}

/** One serialized writer per client. Do not block either of the cluster's read loops. */
class ClientWriter(private val executor: Executor, private val disconnect: () -> Unit) {
    private class Task(val replaceable: Boolean, val write: () -> Unit)

    private val queue = ArrayDeque<Task>()
    private var draining = false
    private var closed = false

    fun post(snapshot: Boolean = false, write: () -> Unit) {
        val overflow: Boolean
        synchronized(queue) {
            if (closed) return
            // State can replace state, never an ordered key press or connection transition.
            if (snapshot && queue.peekLast()?.replaceable == true) queue.removeLast()
            overflow = queue.size >= 16
            if (overflow) {
                closed = true
                queue.clear()
            } else {
                queue.addLast(Task(snapshot, write))
                if (draining) return
                draining = true
            }
        }
        if (overflow) executor.execute(disconnect) else executor.execute(::drain)
    }

    private fun drain() {
        while (true) {
            val item =
                synchronized(queue) {
                    queue.pollFirst()
                        ?: run {
                            draining = false
                            return
                        }
                }
            try {
                item.write()
            } catch (_: Exception) {
                close()
                disconnect()
                return
            }
        }
    }

    fun close() =
        synchronized(queue) {
            closed = true
            queue.clear()
        }
}

class TopicFilter(private val mask: Int, maxHz: Int) {
    private val period = (1000L + maxHz.coerceIn(1, 20) - 1) / maxHz.coerceIn(1, 20)
    private var last: StandardVehicleState? = null
    private var lastTime = 0L

    // Compare against the most recently delivered snapshot, including after rate limiting.
    fun accepts(b: StandardVehicleState, now: Long): Boolean {
        val a = last
        if (a != null) {
            val elapsed = now - lastTime
            if (elapsed < period) return false
            if (!(mask == ClusterTopics.ALL && elapsed >= 1000) && !changed(a, b)) return false
        }
        last = b
        lastTime = now
        return true
    }

    fun reset() {
        last = null
    }

    private fun changed(a: StandardVehicleState, b: StandardVehicleState): Boolean {
        if (a.vehicleFresh != b.vehicleFresh) return true
        if (mask and (ClusterTopics.DRIVING or ClusterTopics.LAMPS) != 0 &&
            (a.driverAssist != b.driverAssist || a.modelId != b.modelId ||
                a.parkingRadar != b.parkingRadar || a.separateSpeedLimitKmh != b.separateSpeedLimitKmh)) return true
        if (
            mask and ClusterTopics.DRIVING != 0 &&
                (a.speedKmh != b.speedKmh ||
                    a.gear != b.gear ||
                    a.gearValid != b.gearValid ||
                    a.driveMode != b.driveMode ||
                    a.powertrain != b.powertrain ||
                    a.powertrainCode != b.powertrainCode ||
                    a.hybridMode != b.hybridMode || a.fuelIndicator != b.fuelIndicator ||
                    a.powerKw != b.powerKw || a.powerRaw != b.powerRaw ||
                    a.motorSpeedRpm != b.motorSpeedRpm || a.batteryVoltageV != b.batteryVoltageV ||
                    a.batteryCurrentA != b.batteryCurrentA ||
                    a.avgFuelRaw != b.avgFuelRaw || a.avgElectricRaw != b.avgElectricRaw ||
                    a.combinedFuelRaw != b.combinedFuelRaw || a.chargeMinutesRemaining != b.chargeMinutesRemaining ||
                    a.energyFlowCode != b.energyFlowCode || a.cumulativeAvgFuelRaw != b.cumulativeAvgFuelRaw ||
                    a.instantFuelLPer100Km != b.instantFuelLPer100Km ||
                    a.instrumentMonth != b.instrumentMonth || a.instrumentDay != b.instrumentDay ||
                    a.instrumentSecond != b.instrumentSecond ||
                    a.powerPct != b.powerPct ||
                    a.soc != b.soc ||
                    a.evRangeKm != b.evRangeKm ||
                    a.fuelRangeKm != b.fuelRangeKm ||
                    a.fuelBars != b.fuelBars ||
                    a.odoKm != b.odoKm ||
                    a.hevOdoKm != b.hevOdoKm ||
                    a.tripKm != b.tripKm ||
                    a.clockText != b.clockText)
        )
            return true
        if (
            mask and ClusterTopics.LAMPS != 0 &&
                (a.lampWord1 != b.lampWord1 ||
                    a.lampWord2 != b.lampWord2 ||
                    a.carBodyWord != b.carBodyWord ||
                    a.soundWord != b.soundWord || a.soundWordHigh != b.soundWordHigh ||
                    a.soundWordExtra != b.soundWordExtra || a.soundProcessingSkipped != b.soundProcessingSkipped ||
                    a.activeLamps != b.activeLamps ||
                    a.autoHighBeamMode != b.autoHighBeamMode ||
                    a.adasCollisionState != b.adasCollisionState ||
                    a.faultPopupId != b.faultPopupId ||
                    a.adasPopupId != b.adasPopupId)
        )
            return true
        if (
            mask and ClusterTopics.TPMS != 0 &&
                (a.modelId != b.modelId ||
                    a.tirePageUnavailable != b.tirePageUnavailable ||
                    a.hasLamp("tire_pressure") != b.hasLamp("tire_pressure") ||
                    !a.tireKpa.contentEquals(b.tireKpa) ||
                    !a.tireAlert.contentEquals(b.tireAlert) ||
                    !a.tireTempC.contentEquals(b.tireTempC))
        )
            return true
        return mask and ClusterTopics.CLUSTER_EVENTS != 0 &&
            (a.curPage != b.curPage || a.pageStatusWord != b.pageStatusWord ||
                a.mcuVersionMajor != b.mcuVersionMajor || a.mcuVersionMinor != b.mcuVersionMinor ||
                a.allowDisp != b.allowDisp ||
                a.dispMode != b.dispMode ||
                a.themeDark != b.themeDark ||
                a.animDone != b.animDone ||
                a.modelId != b.modelId ||
                a.swVersion != b.swVersion ||
                a.screenWidth != b.screenWidth ||
                a.screenHeight != b.screenHeight)
    }
}
