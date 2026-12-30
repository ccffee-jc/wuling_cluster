package org.wulingcluster.theme

import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

internal object SpecialTemplates {
    const val TOP_LAMPS = "native.top.lamps"
    const val TOP_CLOCK = "native.top.clock"
    const val TOP_MODE = "native.top.mode"
    // 旧版拆分的安全顶栏只把时钟独立出来。保留原键，以便加载已编辑的布局。
    const val SAFETY_LAMPS = "native.safety.lamps"
    const val SAFETY_CLOCK = "native.safety.clock"
    const val BAY_ALERTS = "native.bay.alerts"
    const val BAY_COVER = "native.bay.cover"
    const val BAY_SPECTRUM = "native.bay.spectrum"
    const val BAY_PROGRESS = "native.bay.progress"
    val spectrumBounds = L31Regions.Bounds(L31Regions.BAY, 1188, 265, 1240, 289)
    val progressBounds = L31Regions.Bounds(L31Regions.BAY, 1012, 318, 1240, 334)
    val kinds get() = RoadTemplates.kinds + ComponentAssets.kinds("special")
    fun children(kind: ClusterComponent) = ComponentAssets.children(kind)

    /** 旧布局未记录色板角色。仅原色的顶栏文字沿用当前色板，保留作者的自选字色。 */
    fun topLabelColor(w: ThemeWidget, state: StandardVehicleState, prefs: L31VisualPrefs): Int? {
        if (w.visual != TOP_CLOCK && w.visual != TOP_MODE) return null
        if (w.colorRole != null || w.colorDark != TemplateColor.INK.dark || w.colorLight != TemplateColor.INK.light) return null
        val day = if (prefs.followVehicleDayNight) !state.themeDark else prefs.manualDayMode
        return L31AuroraWingPalette.resolve(prefs.colorTone, day).m5.ink
    }
}
