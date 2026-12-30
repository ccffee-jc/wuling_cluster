package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** The two captions, two readings and two unit labels remain editable after export. */
internal object OfficialOdometer {
    const val PREFIX = "native.odo."
    const val TOTAL_CAPTION = PREFIX + "totalCaption"
    const val TOTAL = PREFIX + "total"
    const val TOTAL_UNIT = PREFIX + "totalUnit"
    const val TRIP_CAPTION = PREFIX + "tripCaption"
    const val TRIP = PREFIX + "trip"
    const val TRIP_UNIT = PREFIX + "tripUnit"

    private val byVisual by lazy { wingOriginals(ClusterComponent.NAV_ODO, PREFIX) }
    fun originalStyle(w: ThemeWidget) = originalWingStyle(w, byVisual[w.visual])

    fun hasTotal(car: StandardVehicleState) = car.vehicleFresh != false && car.odoKm >= 0L
    fun hasTrip(car: StandardVehicleState) =
        car.vehicleFresh != false && car.tripKm.isFinite() && car.tripKm >= 0.0
}
