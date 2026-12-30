package org.wulingcluster.theme

import org.wulingcluster.theme.ClusterComponent.*

/** These leaves still need OEM bitmaps, the vehicle's flash phase or prioritised multi-line warnings. */
internal enum class SafetyPart(
    val key: String, val kind: ClusterComponent, val width: Int, val height: Int,
) {
    CRUISE_LIGHT("native.cruise.indicator", CRUISE, 62, 62),
    CRUISE_RING("native.cruise.ring", CRUISE, 62, 62),
    FUEL_ICON("native.fuel", ENERGY, 32, 25),
    VEHICLE_ALERT("native.alert.vehicle", ALERTS, 520, 60),
    ASSIST_ALERT("native.alert.assist", ALERTS, 520, 60);

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun of(w: ThemeWidget) = byKey[w.visual]?.takeIf { it.kind == w.component }
    }
}

internal object ComplexTemplates {
    val kinds get() = ComponentAssets.kinds("complex")
    fun children(kind: ClusterComponent) = ComponentAssets.children(kind)
}
