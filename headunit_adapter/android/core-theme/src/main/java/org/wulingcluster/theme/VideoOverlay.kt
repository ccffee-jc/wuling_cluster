package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode

/** WallpaperLayers blits the live frame into the whole rectangle. Crop, colour and fit
 * have already been applied. A glass border never clips the video. */
internal fun LiveScene.opaqueMovie(width: Int, height: Int): ThemeWidget? {
    val w = normal.firstOrNull() ?: return null
    if (w.type != WidgetType.BACKGROUND || w.effects != null || w.opacity != 100 ||
        w.x != 0 || w.y != 0 || w.width != width || w.height != height || w.component != null ||
        w.visual.isNotEmpty() || w.wallpaper == null) return null
    val style = wallpapers[w.id] ?: return null
    if (style.kind != "video" || style.opacity != 100) return null
    if (gpuVideoFrames.containsKey(w.id)) return w
    val pixels = videoFrames[w.id]?.pixels ?: return null
    return w.takeIf {
        !pixels.isRecycled && !pixels.hasAlpha() && pixels.width == w.width && pixels.height == w.height
    }
}

/** Additional restrictions for retaining the entire HUD. External layers are checked
 * by the compositor against the exact snapshot that will be drawn. */
fun LiveScene.videoBackdrop(): ThemeWidget? {
    val activeVideoCount = videoFrames.size + gpuVideoFrames.size
    if (activeVideoCount != 1 || ambientVisible || theme.manifest.id == NAV_WIDE_THEME_ID ||
        theme.manifest.width != 1280 || theme.manifest.height != 480) return null
    val movie = opaqueMovie(1280, 480) ?: return null
    if (wallpapers.size > 1 && wallpapers.any { (id, style) -> id != movie.id && style.kind == "video" }) return null
    return movie
}

/** True when the active fullscreen video backdrop is being decoded directly to a GPU Surface. */
fun LiveScene.isGpuVideoBackdrop(): Boolean {
    val movie = videoBackdrop() ?: return false
    return gpuVideoFrames.containsKey(movie.id)
}

/** True when the scene has a single fullscreen opaque video wallpaper eligible for GPU direct decode. */
fun LiveScene.gpuWallpaperEligibleId(): String? {
    if (ambientVisible || theme.manifest.id == NAV_WIDE_THEME_ID ||
        theme.manifest.width != 1280 || theme.manifest.height != 480) return null
    val w = normal.firstOrNull() ?: return null
    if (w.type != WidgetType.BACKGROUND || w.effects != null || w.opacity != 100 ||
        w.x != 0 || w.y != 0 || w.width != 1280 || w.height != 480 || w.component != null ||
        w.visual.isNotEmpty() || w.wallpaper == null) return null
    val style = wallpapers[w.id] ?: return null
    if (style.kind != "video" || style.opacity != 100) return null
    if (wallpapers.size > 1 && wallpapers.any { (id, s) -> id != w.id && s.kind == "video" }) return null
    return w.id
}

/** Private to one software compositor. The bitmap and the JPEG protection map always
 * describe the same pixels, including during incremental lamp and text updates. */
internal class VideoOverlay(val background: ThemeWidget) {
    val damage = DirtyRects(background.width, background.height)
    private val priority = PriorityRegions()
    private val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    val bitmap: Bitmap = Bitmap.createBitmap(background.width, background.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    fun update(target: Canvas, scratch: Bitmap?, draw: (Canvas) -> Unit) {
        // Erase old ink, including pixels that have become fully transparent. Paint
        // crossing nodes unclipped on the reusable staging canvas, then copy only the patch.
        priority.recordOverlay(damage) {
            damage.clipped(target) { target.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR) }
            draw(target)
            if (target !== canvas) damage.clipped(canvas) {
                canvas.drawBitmap(checkNotNull(scratch), 0f, 0f, replace)
            }
        }
    }

    fun composite(output: Canvas, changed: DirtyRects, drawVideo: () -> Unit) {
        changed.clipped(output) {
            drawVideo()
            output.drawBitmap(bitmap, 0f, 0f, null)
        }
        priority.replayOverlay()
    }

    private inline fun DirtyRects.clipped(target: Canvas, draw: () -> Unit) {
        if (full) return draw()
        val a = coordinates
        for (i in 0 until count * 4 step 4) {
            val checkpoint = target.save()
            try {
                target.clipRect(a[i], a[i + 1], a[i + 2], a[i + 3])
                draw()
            } finally {
                target.restoreToCount(checkpoint)
            }
        }
    }

    fun release() {
        canvas.setBitmap(null)
        bitmap.recycle()
    }
}
