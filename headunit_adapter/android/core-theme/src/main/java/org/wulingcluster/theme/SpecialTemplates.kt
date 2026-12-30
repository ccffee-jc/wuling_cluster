package org.wulingcluster.theme

internal object SpecialTemplates {
    const val TOP_LAMPS = "native.top.lamps"
    const val TOP_CLOCK = "native.top.clock"
    const val TOP_MODE = "native.top.mode"
    const val SAFETY_CLOCK = "native.safety.clock"
    const val BAY_ALERTS = "native.bay.alerts"
    const val BAY_COVER = "native.bay.cover"
    const val BAY_SPECTRUM = "native.bay.spectrum"
    const val BAY_PROGRESS = "native.bay.progress"
    val spectrumBounds = L31Regions.Bounds(L31Regions.BAY, 1188, 265, 1240, 289)
    val progressBounds = L31Regions.Bounds(L31Regions.BAY, 1012, 318, 1240, 334)
    val kinds get() = RoadTemplates.kinds + ComponentAssets.kinds("special")
    fun children(kind: ClusterComponent) = ComponentAssets.children(kind)
}
