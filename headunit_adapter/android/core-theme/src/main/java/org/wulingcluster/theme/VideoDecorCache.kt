package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Picture
import android.graphics.Rect
import java.util.IdentityHashMap
import org.wulingcluster.sdk.StandardVehicleState

/** Software projection only. Preserve z order and never retain video or warning pixels. */
internal class VideoDecorCache {
    private val matrix = Matrix()
    private val clip = Rect()
    private val pictures = IdentityHashMap<ThemeWidget, Picture>()
    private class Tile(val bitmap: Bitmap, var state: StandardVehicleState? = null)
    private val tiles = IdentityHashMap<ThemeWidget, Tile>()
    private var pixels = 0
    private var dark = false
    private var disabled = false

    fun invalidate() {
        pictures.clear()
        for (tile in tiles.values) tile.bitmap.recycle()
        tiles.clear()
        pixels = 0
    }

    fun clear() {
        invalidate()
        disabled = false
    }

    @Suppress("DEPRECATION")
    fun coversCanvas(canvas: Canvas, scene: LiveScene, night: Boolean): Boolean {
        if (disabled || canvas.isHardwareAccelerated) return false
        val w = scene.normal.firstOrNull() ?: return false
        if (w.type != WidgetType.BACKGROUND || w.wallpaper == null || w.opacity != 100 ||
            w.effects != null || w.visual.isNotEmpty() || w.component != null ||
            w.x != 0 || w.y != 0 || w.width != canvas.width || w.height != canvas.height) return false
        // WallpaperLayers blits the live frame into the whole rectangle. Source crop,
        // colour and fit have already been applied. A glass border never clips the video.
        val style = scene.wallpapers[w.id] ?: return false
        if (style.kind != "video" || style.opacity != 100) return false
        val bitmap = scene.videoFrames[w.id]?.pixels ?: return false
        if (bitmap.isRecycled || bitmap.hasAlpha() || bitmap.width != w.width || bitmap.height != w.height)
            return false
        canvas.getMatrix(matrix)
        if (!matrix.isIdentity || !canvas.getClipBounds(clip) || !clip.contains(0, 0, w.width, w.height))
            return false
        if (night != dark) invalidate()
        dark = night
        return true
    }

    // Recheck the actual signals, even after a partial frame, hidden page or GL fallback.
    // Warnings go straight to the real canvas, including every PriorityRegions.mark().
    inline fun drawCard(canvas: Canvas, w: ThemeWidget, state: StandardVehicleState, draw: (Canvas) -> Unit): Boolean {
        val kind = w.component
        if (disabled || (kind != ClusterComponent.TIRE_STATUS && kind != ClusterComponent.ENERGY) ||
            w.type != WidgetType.INSTRUMENT || w.effects != null || w.visual.isNotEmpty() ||
            w.wallpaper != null || w.carSkin != null || w.opacity != 100 || w.blinkMs != 0 ||
            state.vehicleFresh == false) return false
        if (kind == ClusterComponent.TIRE_STATUS) {
            if (VehicleAlerts.tireWarning(state)) return false
        } else if (state.fuelIndicator == 2 || state.lowBattery ||
            state.powertrain == "PHEV" && FuelGauge.low(state.fuelBars)) return false
        return blit(canvas, w, state, draw)
    }

    // Ticks are clipped to the authored bounds. For non-warning cards, cache the final
    // glyphs at native size. No per-frame bitmap allocation, at most 2 MiB per scene.
    private inline fun blit(canvas: Canvas, w: ThemeWidget, state: StandardVehicleState?, draw: (Canvas) -> Unit): Boolean {
        var tile = tiles[w]
        val old = tile?.state
        if (tile == null || state != null && (old == null || old.themeDark != state.themeDark ||
                checkNotNull(w.component).changed(old, state))) {
            try {
                if (tile == null) {
                    if (w.width <= 0 || w.height <= 0 || tiles.size >= 8 ||
                        w.width.toLong() * w.height > 512 * 1024 - pixels) return false
                    val layer = Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888)
                    layer.density = Bitmap.DENSITY_NONE
                    tile = Tile(layer)
                    tiles[w] = tile
                    pixels += w.width * w.height
                } else tile.bitmap.eraseColor(0)
                val target = Canvas(tile.bitmap)
                try {
                    target.translate(-w.x.toFloat(), -w.y.toFloat())
                    draw(target)
                } finally {
                    target.setBitmap(null)
                }
                // Tire channels are arrays. Snapshot them only when repainting the card.
                tile.state = if (state != null && w.component == ClusterComponent.TIRE_STATUS)
                    state.copy(tireKpa = state.tireKpa.copyOf(), tireTempC = state.tireTempC.copyOf(),
                        tireAlert = state.tireAlert.copyOf()) else state
            } catch (_: OutOfMemoryError) {
                return disable()
            } catch (_: RuntimeException) {
                return disable()
            }
        }
        canvas.drawBitmap(tile.bitmap, w.x.toFloat(), w.y.toFloat(), null)
        return true
    }

    inline fun draw(canvas: Canvas, w: ThemeWidget, record: (Canvas) -> Unit): Boolean {
        if (disabled) return false
        if (w.effects?.shape?.kind == EffectShape.TICKS && staticVideoShape(w)) {
            return blit(canvas, w, null, record)
        }
        var picture = pictures[w]
        if (picture == null) {
            // Bound native command storage even for imported themes with thousands of nodes.
            if (pictures.size >= 12 || !staticVideoShape(w)) return false
            try {
                val next = Picture()
                val layer = next.beginRecording(canvas.width, canvas.height)
                try {
                    record(layer)
                } finally {
                    next.endRecording()
                }
                pictures[w] = next
                picture = next
            } catch (_: OutOfMemoryError) {
                return disable()
            } catch (_: RuntimeException) {
                // The real canvas has not been touched. Retry the widget normally.
                return disable()
            }
        }
        canvas.drawPicture(picture)
        return true
    }

    private fun disable(): Boolean {
        invalidate()
        disabled = true
        return false
    }
}

internal fun staticVideoShape(w: ThemeWidget): Boolean {
    if (w.type != WidgetType.BACKGROUND || w.topSafety || w.opacity != 100 ||
        w.component != null || w.visual.isNotEmpty() || w.binding.isNotEmpty() || w.modeTint ||
        w.dynamic.isNotEmpty() || w.wallpaper != null || w.lampKey.isNotEmpty() ||
        w.blinkMs != 0 || w.condition.isNotEmpty() || w.assetDark.isNotEmpty() ||
        w.assetLight.isNotEmpty() || w.colorRole != null) return false

    // A plain BACKGROUND with no assets draws only a day/night gradient and glass border.
    val fx = w.effects ?: return true
    val shape = fx.shape ?: return false
    return !fx.hideDefault && !fx.mirrorX && !fx.mirrorY && fx.shadow == null &&
        fx.states.isEmpty() && fx.motions.isEmpty() &&
        (shape.kind == EffectShape.RECT || shape.kind == EffectShape.TICKS && shape.count in 2..120)
}
