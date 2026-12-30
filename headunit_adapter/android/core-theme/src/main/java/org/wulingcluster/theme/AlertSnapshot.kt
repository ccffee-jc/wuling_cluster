package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** Signal values are derived from the same critical mask and per-wheel checks as
 * the native alert page. Keeping the selected page separate preserves reminders
 * when the driver has acknowledged an existing fault by switching panels. */
internal class AlertSnapshot private constructor(
    val criticalMask: Long,
    val tireWarning: Boolean,
    private val wheels: Int,
) {
    private val critical get() = criticalMask != 0L
    private val active get() = critical || tireWarning
    val count = criticalMask.countOneBits() + if (tireWarning) 1 else 0
    val items: List<String> = if (!active) emptyList() else buildList {
        addAll(VehicleAlerts.criticalNames(criticalMask))
        if (tireWarning) {
            // The OEM detail view uses two columns above four rows.
            val compact = count > 4 && wheels.countOneBits() > 1
            val positions = wheelNames.filterIndexed { index, _ -> (wheels and (1 shl index)) != 0 }
            add(if (compact || positions.isEmpty()) "胎压异常" else "胎压异常 " + positions.joinToString(" "))
        }
    }
    private val summary = if (active) VehicleAlerts.summary(criticalMask) else null
    private val message = if (active) items.joinToString("、") else null

    fun matches(rule: String, bay: L31RightBayMode?): Boolean = when (rule) {
        "media:bay.faults" -> bay == L31RightBayMode.ALERT_S5 && critical
        "media:bay.tires" -> bay == L31RightBayMode.TPMS ||
            (bay == L31RightBayMode.ALERT_S5 && tireWarning && !critical)
        "media:bay.reminder" -> when (bay) {
            L31RightBayMode.TPMS -> critical
            L31RightBayMode.MUSIC, L31RightBayMode.TRIP -> active
            else -> false
        }
        else -> false
    }

    fun value(key: String, bay: L31RightBayMode?): Any? {
        if (key == "bay.currentPage") return when (bay) {
            L31RightBayMode.MUSIC -> "music"
            L31RightBayMode.TRIP -> "trip"
            L31RightBayMode.TPMS -> "tires"
            L31RightBayMode.ALERT_S5 -> if (critical) "faults" else "tires"
            null -> null
        }
        if (this === unavailable) return null
        return when (key) {
            "alert.active" -> active
            "alert.takeover" -> bay?.let { it == L31RightBayMode.ALERT_S5 }
            "alert.count" -> count
            "alert.level" -> if (critical) 2 else if (tireWarning) 1 else 0
            "alert.type" -> if (critical) "critical" else if (tireWarning) "tire" else "none"
            "alert.title" -> if (critical) "车辆警报" else if (tireWarning) "胎压异常" else null
            "alert.summary" -> summary
            "alert.message" -> message
            else -> if (key.length == "alert.item.0".length && key.startsWith("alert.item."))
                key.last().digitToIntOrNull()?.let(items::getOrNull) else null
        }
    }

    companion object {
        private val wheelNames = listOf("左前", "右前", "左后", "右后")
        val unavailable = AlertSnapshot(0L, false, 0)
        private val clear = AlertSnapshot(0L, false, 0)

        /** Reuse an unchanged snapshot even while unrelated telemetry fields keep advancing. */
        fun read(state: StandardVehicleState?, previous: AlertSnapshot = unavailable): AlertSnapshot {
            if (state == null || state.vehicleFresh == false) return unavailable
            val mask = VehicleAlerts.criticalMask(state)
            val tires = VehicleAlerts.tireWarning(state)
            if (mask == 0L && !tires) return clear
            var wheels = 0
            if (tires) for (i in 0..3) {
                if (state.isTireAbnormal(i)) wheels = wheels or (1 shl i)
            }
            return if (previous.criticalMask == mask && previous.tireWarning == tires && previous.wheels == wheels)
                previous else AlertSnapshot(mask, tires, wheels)
        }
    }
}
