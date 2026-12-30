package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.RectF
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/** 在节点的局部坐标内直接绘制官方分区。所有节点共用一套表盘、封面与色板缓存。 */
internal class OfficialWingComponents {
    private val wing = L31AuroraWingRenderer.forComponents()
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
        // 原官方组件继续由 `params` 显式开启；三个独立增强组件则自带对应的固定样式。
        val requested = OfficialWingStyle.from(widget.paramsValue)
        val style = when (kind) {
            ClusterComponent.SAFETY_TOP_BAR_CUSTOM -> requested.copy(
                topBarGearUniform = true, topBarShowDriveMode = true, topBarDateLikeClock = true,
            )
            ClusterComponent.NAV_BAY_FIVE_LINE -> requested.copy(bayFiveLineLyrics = true)
            ClusterComponent.NAV_ODO_FOUR_ITEM -> requested.copy(odoShowEnergyRange = true)
            else -> requested
        }
        val compactMusic = kind.isNavBayNode && style.bayFiveLineLyrics && run {
            val stage = L31AuroraWingLogic.resolveStageMode(state, prefs, hasNavigation = true, music = music)
            L31AuroraWingLogic.displayedBay(state, stage, prefs, music, hasNavigation = true) == L31RightBayMode.MUSIC
        }
        val area = when (kind) {
            ClusterComponent.NAV_LEFT_WING -> L31Regions.leftWing
            ClusterComponent.NAV_RIGHT_WING -> L31Regions.energy
            ClusterComponent.NAV_ODO, ClusterComponent.NAV_ODO_FOUR_ITEM -> L31Regions.odometer
            ClusterComponent.NAV_BAY, ClusterComponent.NAV_BAY_FIVE_LINE ->
                if (compactMusic) L31Regions.compactMusicBay else L31Regions.bay
            ClusterComponent.NAV_TOP_BAR, ClusterComponent.SAFETY_TOP_BAR_CUSTOM -> L31Regions.topBar
            ClusterComponent.NAV_BACKDROP -> backdrop
            else -> return null
        }
        if (widget.width <= 0 || widget.height <= 0) return null
        val width = area.right - area.left
        val height = area.bottom - area.top
        val scale = minOf(widget.width.toFloat() / width, widget.height.toFloat() / height)
        val offsetX = (widget.width - width * scale) * .5f
        val offsetY = (widget.height - height * scale) * .5f
        val backgroundSrc = if (compactMusic) {
            // 展开视口只改绘制落点。这里按控件在整屏中的真实位置截取同尺寸底图，
            // 由渲染器铺回展开区域，保证延长出来的下方歌词区与周围背景无缝。
            val src = RectF(
                widget.x + offsetX, widget.y + offsetY,
                widget.x + offsetX + width * scale, widget.y + offsetY + height * scale,
            )
            src.takeIf {
                it.left >= 0f && it.top >= 0f &&
                    it.right <= L31AuroraWingLogic.CANVAS_W && it.bottom <= L31AuroraWingLogic.CANVAS_H
            }
        } else null
        val save = canvas.save()
        try {
            canvas.translate(offsetX, offsetY)
            canvas.scale(scale, scale)
            canvas.translate(-area.left.toFloat(), -area.top.toFloat())
            if (!canvas.clipRect(area.left, area.top, area.right, area.bottom)) return null
            when (kind) {
                ClusterComponent.NAV_BACKDROP -> wing.drawComponentBackdrop(canvas, state, prefs, elapsedMs, decorationsOnly)
                ClusterComponent.NAV_TOP_BAR, ClusterComponent.SAFETY_TOP_BAR_CUSTOM -> return wing.drawTopBar(
                    canvas, state, prefs, icons, elapsedMs,
                    drawOpaqueBackground = false, fixedDateText = dateText.takeIf { it.isNotBlank() },
                    lampsOnly = lampsOnly, style = style,
                )
                else -> wing.renderBody(
                    canvas, state, prefs, elapsedMs, musicSource = null,
                    // 左翼随当前样本一次到位。副舱独立跟随播放器时钟，保留歌词与频谱动画。
                    frozen = area.bit != L31Regions.BAY,
                    isNavVectorMode = true, regions = area.bit, frameMusic = music,
                    wingStyle = style,
                    bayArea = area, bayBackgroundSrc = backgroundSrc,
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
