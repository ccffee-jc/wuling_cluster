package org.wulingcluster.theme

import android.graphics.Canvas
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/** 在节点的局部坐标内直接绘制官方分区。所有节点共用一套表盘、封面与色板缓存。 */
internal class OfficialWingComponents {
    val wing = L31AuroraWingRenderer.forComponents()
    val lyricsScrolling: Boolean get() = wing.navLyricsScrolling

    fun clear() = wing.clearCache()

    fun draw(
        canvas: Canvas,
        kind: ClusterComponent,
        widget: ThemeWidget,
        state: StandardVehicleState,
        elapsedMs: Long,
        prefs: L31VisualPrefs,
        music: L31MusicRenderState?,
        dateText: String,
        icons: ClusterIconProvider?,
        lampsOnly: Boolean = false,
        decorationsOnly: Boolean = false,
    ): SafetyRenderResult? {
        val area = when (kind) {
            ClusterComponent.NAV_LEFT_WING -> L31Regions.leftWing
            ClusterComponent.NAV_RIGHT_WING -> L31Regions.energy
            ClusterComponent.NAV_ODO -> L31Regions.odometer
            ClusterComponent.NAV_BAY -> when (widget.visual) {
                SpecialTemplates.BAY_SPECTRUM -> SpecialTemplates.spectrumBounds
                SpecialTemplates.BAY_PROGRESS -> SpecialTemplates.progressBounds
                else -> L31Regions.bay
            }
            ClusterComponent.SAFETY_BAR, ClusterComponent.NAV_TOP_BAR -> L31Regions.topBar
            ClusterComponent.NAV_BACKDROP -> backdrop
            else -> return null
        }
        if (widget.width <= 0 || widget.height <= 0) return null
        val width = area.right - area.left
        val height = area.bottom - area.top
        val scale = minOf(widget.width.toFloat() / width, widget.height.toFloat() / height)
        val save = canvas.save()
        try {
            // 保留旧安全顶栏在自定义高度内的顶部锚点。
            val y = if (kind == ClusterComponent.SAFETY_BAR) 0f else (widget.height - height * scale) * .5f
            canvas.translate((widget.width - width * scale) * .5f, y)
            canvas.scale(scale, scale)
            canvas.translate(-area.left.toFloat(), -area.top.toFloat())
            if (!canvas.clipRect(area.left, area.top, area.right, area.bottom)) return null
            when (kind) {
                ClusterComponent.NAV_BACKDROP -> wing.drawComponentBackdrop(canvas, state, prefs, elapsedMs, decorationsOnly)
                ClusterComponent.SAFETY_BAR, ClusterComponent.NAV_TOP_BAR -> return wing.drawTopBar(
                    canvas, state, prefs, icons, elapsedMs,
                    drawOpaqueBackground = false, fixedDateText = dateText.takeIf { it.isNotBlank() },
                    lampsOnly = lampsOnly,
                    detachedLabels = widget.visual == SpecialTemplates.TOP_LAMPS,
                    detachedClock = widget.visual == SpecialTemplates.TOP_LAMPS ||
                        widget.visual == SpecialTemplates.SAFETY_LAMPS,
                )
                else -> if (kind == ClusterComponent.NAV_BAY && widget.visual == SpecialTemplates.BAY_ALERTS) {
                    wing.drawComponentBayAlerts(canvas, state, prefs, elapsedMs, music)
                } else if (kind == ClusterComponent.NAV_BAY && area !== L31Regions.bay) {
                    wing.drawComponentBayMusicPart(canvas, state, prefs, elapsedMs, music, widget.visual)
                } else wing.renderBody(
                    canvas, state, prefs, elapsedMs, musicSource = null,
                    // 左翼随当前样本一次到位。副舱独立跟随播放器时钟，保留歌词与频谱动画。
                    frozen = area.bit != L31Regions.BAY,
                    isNavVectorMode = true, regions = area.bit, frameMusic = music,
                )
            }
            return null
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private companion object {
        val backdrop = L31Regions.Bounds(0, 0, 0, L31AuroraWingLogic.CANVAS_W, L31AuroraWingLogic.CANVAS_H)
    }
}
