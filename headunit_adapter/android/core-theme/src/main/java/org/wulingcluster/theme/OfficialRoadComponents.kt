package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.F510sAmapNavVectorLogic as Nav

/** 编辑器和运行时共用官方导航的原生坐标。每帧由主题传入同一份车况及时间。 */
internal class OfficialRoadComponents {
    private var navigation: F510sAmapNavVectorRenderer? = null
    private var vehicleRoad: F510sAmapNavVectorRenderer? = null
    private val symbols by lazy { NavAssistRoadCanvas() }
    private val takeover by lazy { NavTakeoverCanvas() }
    private val messages by lazy { NavRoadMessageCanvas() }
    private val messageLanes = NavLaneLayout()

    fun clear() {
        navigation?.clearCache()
        vehicleRoad?.clearCache()
        navigation = null
        vehicleRoad = null
    }

    fun draw(
        canvas: Canvas, kind: ClusterComponent, widget: ThemeWidget,
        state: StandardVehicleState, elapsedMs: Long, nav: ClusterNavSnapshot,
        prefs: L31VisualPrefs, roadAdvance: Boolean, allowSimSpeed: Boolean, allowOfflineFallback: Boolean,
        roadCar: Bitmap? = null,
    ) {
        // 保留独立高德车道控件的待机隐藏语义。常显道路由 ASSIST_ROAD 提供。
        if (kind == ClusterComponent.NAV_LANES && nav.mode == NavMode.STANDBY) return
        val day = if (prefs.followVehicleDayNight) !state.themeDark else prefs.manualDayMode
        val palette = L31AuroraWingPalette.resolve(prefs.colorTone, day)
        when (kind) {
            ClusterComponent.NAVIGATION, ClusterComponent.NAV_LANES, ClusterComponent.ASSIST_ROAD -> {
                val panorama = kind == ClusterComponent.NAVIGATION
                val carOnly = kind == ClusterComponent.ASSIST_ROAD
                if (!panorama && widget.visual == RoadTemplates.MESSAGES) {
                    // 独立提示沿用同一时刻车道有效性，即使道路本体未重绘也能独立刷新。
                    if (!carOnly && nav.mode == NavMode.NAVIGATING) messageLanes.update(nav.lanes, elapsedMs)
                    else messageLanes.reset()
                    drawMessages(canvas, widget, state, messageLanes.hasProtocolData, palette)
                    return
                }
                // 独立车况道路使用单独的时钟，避免与同一主题中的导航路线互相重置虚线相位。
                val renderer = if (carOnly) {
                    vehicleRoad ?: F510sAmapNavVectorRenderer(showRoadMessages = true).also { vehicleRoad = it }
                } else {
                    navigation ?: F510sAmapNavVectorRenderer(showRoadMessages = true).also { navigation = it }
                }
                val standby = carOnly && widget.visual == NavigationPart.STANDBY
                val layer = if (panorama) null else RoadLayer.of(widget.visual)
                val top = if (standby) Nav.STAGE_TOP + 44f else ROAD_TOP
                val bottom = if (standby) Nav.STAGE_TOP + 276f else ROAD_BOTTOM
                canvas.fit(
                    widget,
                    if (panorama) Nav.STAGE_WIDTH else ROAD_RIGHT - ROAD_LEFT,
                    if (panorama) Nav.STAGE_HEIGHT else bottom - top,
                ) {
                    val centerY = if (panorama) (Nav.STAGE_TOP + Nav.STAGE_BOTTOM) / 2f
                        else (top + bottom) / 2f
                    translate(-Nav.STAGE_CX, -centerY)
                    renderer.render(
                        this, if (carOnly) ClusterNavSnapshot.EMPTY else nav, palette,
                        state.driveModeDisplay.paletteKey, elapsedMs, state,
                        navRoadAdvance = roadAdvance, roadOnly = !panorama,
                        allowNavRoadSimSpeed = !carOnly && allowSimSpeed,
                        allowNavRoadOfflineFallback = !carOnly && allowOfflineFallback,
                        visualParams = widget.paramsValue,
                        inlineRoadMessages = layer == null && widget.visual != RoadTemplates.SURFACE,
                        standbySurface = standby,
                        roadLayer = layer,
                        roadCar = roadCar,
                    )
                }
            }
            ClusterComponent.ROAD_MESSAGES -> drawMessages(canvas, widget, state, false, palette)
            ClusterComponent.TAKEOVER -> {
                val level = NavAssistDisplay.takeoverFor(state)
                if (level !in 1..3) return
                canvas.fit(widget, 64f, 52f) {
                    takeover.draw(this, palette.m5, level, elapsedMs, cx = 0f, cy = 0f)
                }
            }
            ClusterComponent.FRONT_TARGET, ClusterComponent.REAR_WARNING,
            ClusterComponent.LANE_DEPARTURE, ClusterComponent.LANE_CHANGE -> {
                val assist = NavAssistDisplay.resolve(state)
                if (!assist.hasRoadGraphics) return
                val span = when (kind) {
                    ClusterComponent.FRONT_TARGET -> 64f
                    ClusterComponent.LANE_CHANGE -> 28f
                    else -> 40f
                }
                canvas.fit(widget, span, span * kind.height / kind.width) {
                    symbols.drawSymbol(this, palette.m5, kind, assist, elapsedMs)
                }
            }
            else -> Unit
        }
    }

    private fun drawMessages(
        canvas: Canvas, widget: ThemeWidget, state: StandardVehicleState, lanes: Boolean,
        palette: L31AuroraWingPalette,
    ) {
        if (messages.prepare(state, lanes) <= ROAD_TOP) return
        val h = RoadTemplates.MESSAGE_HEIGHT.toFloat()
        canvas.fit(widget, ROAD_RIGHT - ROAD_LEFT, h) {
            translate(-NavCarPose.CX, -ROAD_TOP - h / 2f)
            messages.draw(this, palette.m5)
        }
    }

    /** 组件内部原点居中，原生画幅外保持透明，不拉伸车模或图标。 */
    private inline fun Canvas.fit(widget: ThemeWidget, w: Float, h: Float, draw: Canvas.() -> Unit) {
        val saved = save()
        try {
            val ratio = minOf(widget.width / w, widget.height / h)
            translate(widget.width * .5f, widget.height * .5f)
            scale(ratio, ratio)
            if (clipRect(-w * .5f, -h * .5f, w * .5f, h * .5f)) draw()
        } finally {
            restoreToCount(saved)
        }
    }
}
