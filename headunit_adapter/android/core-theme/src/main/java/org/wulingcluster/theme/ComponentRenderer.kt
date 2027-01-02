package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31MusicDataSource
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/** Per-canvas resources. A live scene never falls back to a simulated value. */
internal class ComponentRenderer {
    private var safety: InstrumentSafety? = null
    private var extras: InstrumentExtras? = null
    private val extraRenderer get() = extras ?: InstrumentExtras().also { extras = it }
    val officialWing: L31AuroraWingRenderer get() = extraRenderer.officialWing
    fun holdVehicleRoad(nowMs: Long) = extras?.holdVehicleRoad(nowMs)
    private var previewTime = 0L
    private var previewNav = ClusterNavSnapshot.EMPTY
    private var previewMedia: L31MusicRenderState? = null
    private var previewDate: String? = null

    fun preview(now: Long, nav: ClusterNavSnapshot?, music: L31MusicDataSource?, date: String?) {
        previewTime = now
        previewNav = nav ?: ClusterNavSnapshot.EMPTY
        previewMedia = music?.snapshotMusic()
        previewDate = date
    }

    fun clear() {
        extras?.clear()
        extras = null
        safety?.clear()
        safety = null
        previewNav = ClusterNavSnapshot.EMPTY
        previewMedia = null
    }

    fun draw(
        canvas: Canvas, w: ThemeWidget, state: StandardVehicleState, live: LiveScene?,
        icons: ClusterIconProvider?, accent: Int, numeric: Float?, prefs: L31VisualPrefs,
        lampsOnly: Boolean = false,
        roadCar: Bitmap? = null,
        colorActive: Boolean = false,
    ) {
        val kind = w.component ?: return
        val saved = canvas.save()
        try {
            canvas.translate(w.x.toFloat(), w.y.toFloat())
            if (!canvas.clipRect(0, 0, w.width, w.height)) return
            val time = live?.frameTime ?: previewTime
            val music = if (live != null) live.media else previewMedia
            val date = if (kind == ClusterComponent.DATE || kind.isSafetyTopBar)
                live?.dateText ?: previewDate ?: instrumentDate() else ""
            if (kind == ClusterComponent.NAV_MAP ||
                (!kind.isOfficialRoad && !kind.isOfficialWing &&
                (kind.group == ComponentGroup.SAFETY || kind.group == ComponentGroup.VEHICLE))) {
                val renderer = safety ?: InstrumentSafety().also { safety = it }
                renderer.draw(canvas, kind, w, state, time, icons, isPreview = (live == null))
            } else {
                val renderer = extraRenderer
                renderer.draw(canvas, kind, w, state, time,
                    live?.navSnapshot ?: previewNav,
                    music, accent, date,
                    numeric, live?.roadAdvance == true,
                    allowSimSpeed = live?.allowNavRoadSimSpeed == true,
                    allowOfflineFallback = live?.allowNavRoadOfflineFallback == true,
                    prefs = prefs, icons = icons, lampsOnly = lampsOnly, roadCar = roadCar,
                    colorActive = colorActive,
                )
                if (kind == ClusterComponent.MUSIC || kind == ClusterComponent.LYRICS || kind == ClusterComponent.NAV_BAY)
                    live?.setScrolling(w.id, renderer.lyricsScrolling(kind))
            }
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}
