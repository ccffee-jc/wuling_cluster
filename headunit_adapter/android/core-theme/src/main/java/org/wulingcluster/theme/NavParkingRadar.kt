package org.wulingcluster.theme

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.ParkingRadar
import org.wulingcluster.sdk.StandardVehicleState

/** 整图、拆分道路和合成器必须在同一帧为车道、目标、接管和原车弹窗让位。 */
object NavParkingRadar {
    internal fun visible(
        state: StandardVehicleState, lanes: Boolean, assist: NavAssistDisplay,
    ): ParkingRadar? = state.parkingRadar?.takeIf {
        !lanes && state.vehicleFresh == true && ParkingRadar.supports(state.modelId) &&
            state.gearValid && it.pageRequested && it.pageGear == state.gear &&
            (state.gear != "D" || state.speedKmh in 0..2) &&
            state.faultPopupId <= 0 && state.adasPopupId <= 0 &&
            !assist.hasWarning && !assist.hasRoadGraphics && assist.memoryDriving != 2
    }

    // 仅比较实际可见的 12 个分区（4 表示不可用）和两个厘米数。保留独立显示位，
    // 确保全灭且无距离的雷达面板与完全隐藏不同。隐藏时原始报文的变化不触发绘制。
    internal fun word(radar: ParkingRadar?): Long {
        radar ?: return 0L
        var result = (1L shl 50) or ((radar.frontCm ?: 0).toLong() shl 36) or
            ((radar.rearCm ?: 0).toLong() shl 43)
        for (i in 0..11) result = result or ((radar.zone(i) ?: 4).toLong() shl (3 * i))
        return result
    }

    fun visibleWord(
        state: StandardVehicleState, nav: ClusterNavSnapshot, nowMs: Long, assist: NavAssistDisplay,
    ): Long = if (state.parkingRadar == null) 0L else word(visible(state, nav.activeLanes(nowMs) != null, assist))

    internal fun changed(a: StandardVehicleState, b: StandardVehicleState): Boolean {
        if (a.parkingRadar == b.parkingRadar && a.vehicleFresh == b.vehicleFresh) return false
        return word(visible(a, false, NavAssistDisplay.resolve(a))) !=
            word(visible(b, false, NavAssistDisplay.resolve(b)))
    }

    internal fun usesLayer(widget: ThemeWidget, nav: ClusterNavSnapshot, nowMs: Long): Boolean {
        val kind = widget.component
        if (kind == ClusterComponent.NAV_LANES && nav.mode == NavMode.STANDBY) return false
        if (kind != ClusterComponent.ASSIST_ROAD && nav.activeLanes(nowMs) != null) return false
        // 雷达只在没有车道和辅助图形时出现，分层后不会改变路面、虚线或车模的位置。
        return kind == ClusterComponent.NAVIGATION ||
            (widget.visual != RoadTemplates.SURFACE && RoadLayer.of(widget.visual) == null)
    }
}
