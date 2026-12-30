package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** The two captions, two readings and two unit labels remain editable after export. */
internal object OfficialOdometer : TemplateBuilders() {
    const val PREFIX = "native.odo."
    const val TOTAL_CAPTION = PREFIX + "totalCaption"
    const val TOTAL = PREFIX + "total"
    const val TOTAL_UNIT = PREFIX + "totalUnit"
    const val TRIP_CAPTION = PREFIX + "tripCaption"
    const val TRIP = PREFIX + "trip"
    const val TRIP_UNIT = PREFIX + "tripUnit"

    // The unit following the odometer and the caption preceding the trip readout
    // move with the digit widths. Reserve their full travel to erase the previous
    // position even after a reset to zero. Keep both numeric hit targets on top.
    val items = listOf(
        text("odo_label", "总里程", 10, 1, 68, 31, 18, color = sub, align = "left")
            .copy(visual = TOTAL_CAPTION),
        text("odo_unit", "总里程单位", 82, 1, 150, 31, 16, color = sub, align = "center", format = "km")
            .copy(visual = TOTAL_UNIT),
        text("trip_label", "小计", 306, 1, 165, 31, 18, color = sub)
            .copy(visual = TRIP_CAPTION),
        text("trip_unit", "小计里程单位", 478, 1, 32, 31, 16, color = sub, align = "right", format = "km")
            .copy(visual = TRIP_UNIT),
        text("odo", "总里程数值", 78, 0, 120, 32, 23, "odo_km", sub, true, align = "left")
            .copy(visual = TOTAL),
        text("trip", "小计里程数值", 359, 0, 125, 32, 23, "trip_km", sub, true, align = "right")
            .copy(visual = TRIP),
    )

    private val byVisual = items.associateBy { it.visual }
    fun originalStyle(w: ThemeWidget) = originalWingStyle(w, byVisual[w.visual])

    fun hasTotal(car: StandardVehicleState) = car.vehicleFresh != false && car.odoKm >= 0L
    fun hasTrip(car: StandardVehicleState) =
        car.vehicleFresh != false && car.tripKm.isFinite() && car.tripKm >= 0.0
}
