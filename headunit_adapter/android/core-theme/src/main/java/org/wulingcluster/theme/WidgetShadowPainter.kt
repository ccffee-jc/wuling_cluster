package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

/** Cache the alpha contour, including transparent margins, crop and rounded corners.
 * A moving node reuses the same mask. Neither the source bitmap nor its RGB content is retained. */
internal class WidgetShadowPainter {
    private data class Key(
        val directory: String, val node: ThemeWidget, val dark: Boolean, val coverId: Int, val accent: Int,
    )
    private class Mask(val alpha: Bitmap, val x: Int, val y: Int, val scale: Float)
    private val masks = object : LruCache<Key, Mask>(2 shl 20) {
        override fun sizeOf(key: Key, value: Mask) = maxOf(8192, value.alpha.allocationByteCount)
    }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val position = RectF()

    fun clear() = masks.evictAll()

    private fun extract(w: ThemeWidget, blur: Float, draw: (Canvas) -> Unit): Mask {
        // Limit temporary raster size even for a zoomed or oversized user asset.
        val k = min(1f, 512f / maxOf(w.width, w.height))
        val surface = Bitmap.createBitmap(
            ceil(w.width * k).toInt(), ceil(w.height * k).toInt(), Bitmap.Config.ARGB_8888,
        )
        try {
            val canvas = Canvas(surface)
            canvas.scale(k, k)
            canvas.translate(-w.x.toFloat(), -w.y.toFloat())
            draw(canvas)
            val filter = Paint().apply { maskFilter = BlurMaskFilter(blur * k, BlurMaskFilter.Blur.NORMAL) }
            val offset = IntArray(2)
            return Mask(surface.extractAlpha(filter, offset), offset[0], offset[1], k)
        } finally {
            surface.recycle()
        }
    }

    /** Draw within the node's existing clip. The caller paints the foreground using this same inset. */
    fun draw(
        canvas: Canvas, directory: String, w: ThemeWidget, dark: Boolean,
        shadow: WidgetShadow, color: Int, accent: Int, foreground: (Canvas) -> Unit,
    ) {
        // Leave space for the drop shadow inside the authored bounds so partial redraw stays exact.
        val sx = 1f - min(.4f, 2f * (abs(shadow.dx) + shadow.blur) / w.width)
        val sy = 1f - min(.4f, 2f * (abs(shadow.dy) + shadow.blur) / w.height)
        val uniform = w.type == WidgetType.IMAGE && w.imageFit != "stretch"
        canvas.scale(if (uniform) min(sx, sy) else sx, if (uniform) min(sx, sy) else sy,
            w.x + w.width * .5f, w.y + w.height * .5f)
        if (color ushr 24 == 0) return
        val cover = if (w.dynamic == DYNAMIC_COVER)
            ThemeMediaState.coverBitmap?.takeIf { !it.isRecycled && ThemeMediaState.hasTrack }?.generationId else null
        // Alpha is applied only once by the outer layer, independent of the cached mask.
        val key = Key(directory, if (w.opacity == 100) w else w.copy(opacity = 100), dark, cover ?: 0, accent)
        val mask = masks.get(key) ?: extract(w, shadow.blur, foreground).also { masks.put(key, it) }
        val x = w.x + shadow.dx + mask.x / mask.scale
        val y = w.y + shadow.dy + mask.y / mask.scale
        position.set(x, y, x + mask.alpha.width / mask.scale, y + mask.alpha.height / mask.scale)
        tint.color = color
        canvas.drawBitmap(mask.alpha, null, position, tint)
    }
}
