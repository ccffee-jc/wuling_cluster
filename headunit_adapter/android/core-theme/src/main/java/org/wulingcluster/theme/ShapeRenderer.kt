package org.wulingcluster.theme

import android.graphics.Canvas
import org.wulingcluster.sdk.L31PaletteId
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Both the native track and its editable bars share the playback clock and phase.
internal fun playbackBarHalfHeight(positionMs: Long, index: Int): Float =
    3f + 9f * abs(sin(positionMs / 175.0 + index * 1.2)).toFloat()

private val defaultLine = listOf(0f, .5f, 1f, .5f)
private val defaultTriangle = listOf(0f, 1f, .5f, 0f, 1f, 1f)

/** The point editor and the renderer must agree on implicit vertices of newly inserted shapes. */
val ShapeStyle.vertices: List<Float>
    get() = points.ifEmpty { if (kind == EffectShape.LINE) defaultLine else defaultTriangle }

internal object ShapeGeometry {
    /** Full circles have no shared end point. Partial arcs include both ends, even when reversed. */
    inline fun ticks(
        style: ShapeStyle, width: Float, height: Float, start: Float, sweep: Float, stroke: Float,
        draw: (Float, Float, Float, Float, Float) -> Unit,
    ) {
        if (sweep == 0f) return
        val step = sweep / if (abs(sweep) == 360f) style.count else style.count - 1
        val cx = width * .5f
        val cy = height * .5f
        val weight = min(stroke, min(cx, cy))
        for (i in 0 until style.count) {
            val radians = Math.toRadians((start % 360f + step * i).toDouble())
            val dx = (cx - weight * .5f) * cos(radians).toFloat()
            val dy = (cy - weight * .5f) * sin(radians).toFloat()
            val factor = if (i % style.majorEvery == 0) 1f else .55f
            val radius = sqrt(dx * dx + dy * dy)
            val inner = (1f - style.length * factor / radius).coerceAtLeast(0f)
            draw(cx + dx * inner, cy + dy * inner, cx + dx, cy + dy, weight * factor)
        }
    }

    /** A large requested gap on a small widget must still leave room to paint every segment. */
    inline fun segments(style: ShapeStyle, width: Float, fraction: Float, draw: (Float, Float, Float) -> Unit) {
        val gap = min(style.gap, .9f * width / style.count)
        val pitch = (width + gap) / style.count
        val bar = pitch - gap
        val lit = fraction * style.count
        for (i in 0 until style.count) {
            val left = i * pitch
            draw(left, left + bar, left + bar * (lit - i).coerceIn(0f, 1f))
        }
    }
}

/** One instance per theme canvas. Coordinates are local and clipping follows the resolved bounds. */
internal class ShapeRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val bounds = RectF()
    private val colors = HashMap<String, Int>()

    private fun color(value: String, dark: Boolean): Int {
        colors[value]?.let { return it }
        val parsed = runCatching { Color.parseColor(value) }
            .getOrElse { return if (dark) Color.WHITE else Color.BLACK }
        if (colors.size >= 256) colors.clear()
        colors[value] = parsed
        return parsed
    }

    fun draw(canvas: Canvas, w: ThemeWidget, dst: RectF, dark: Boolean, accent: Int, numeric: Float?,
             fillColor: String = if (dark) w.colorDark else w.colorLight) {
        val shape = w.effects?.shape ?: return
        val save = canvas.save()
        try {
            if (!canvas.clipRect(dst)) return
            paint.strokeCap = if (shape.kind == EffectShape.PATH && w.paramsValue.bool("flatCaps", false))
                Paint.Cap.BUTT else Paint.Cap.ROUND
            canvas.translate(dst.left, dst.top)
            val width = dst.width()
            var height = dst.height()
            if (shape.kind == EffectShape.RECT && w.visual == BasicTemplates.BEAT_BAR &&
                w.binding == "media_position_ms" && numeric != null) {
                val index = w.paramsValue.int("barIndex", 0).coerceIn(0, 4)
                val extent = height * playbackBarHalfHeight(numeric.toLong(), index) / 12f
                canvas.translate(0f, (height - extent) / 2)
                height = extent
            }
            paint.color = if (w.modeTint) accent else color(fillColor, dark)
            // The native speed sign uses 95% and 77.5% of a 28px radius.
            // Keep fractional stroke edges inside the independently editable boxes.
            if (shape.kind == EffectShape.ELLIPSE && shape.filled && w.borderWidth == 0f &&
                (w.visual == BasicTemplates.LIMIT_RIM || w.visual == BasicTemplates.LIMIT_FACE)) {
                val fallback = if (w.visual == BasicTemplates.LIMIT_RIM) 26.6f / 54 else 21.7f / 44
                val radius = w.paramsValue.float("radius", fallback).coerceIn(0f, .5f)
                paint.style = Paint.Style.FILL
                canvas.drawOval(width * (.5f - radius), height * (.5f - radius),
                    width * (.5f + radius), height * (.5f + radius), paint)
                return
            }
            paint.style = Paint.Style.STROKE
            when (shape.kind) {
                EffectShape.TICKS -> ShapeGeometry.ticks(
                    shape, width, height, w.arcStart, w.arcSweep.coerceIn(-360f, 360f), w.stroke,
                ) { x, y, x2, y2, weight ->
                    paint.strokeWidth = weight
                    canvas.drawLine(x, y, x2, y2, paint)
                }
                EffectShape.SEGMENTS -> {
                    paint.style = Paint.Style.FILL
                    val fraction = when {
                        w.binding.isEmpty() -> 1f
                        numeric == null || !numeric.isFinite() -> return
                        else -> w.fraction(numeric)
                    }
                    val alpha = paint.alpha
                    val r = w.cornerRadius
                    if (w.visual == GaugeTemplates.SEGMENT_TRACK) {
                        val lit = fraction * shape.count
                        val pitch = width / shape.count
                        val inset = min(shape.gap / 2, pitch * .45f)
                        val fill = paint.color
                        val track = M5Tokens.forId(if (dark) L31PaletteId.NIGHT_BLUE else L31PaletteId.DAY_BLUE).empty
                        repeat(shape.count) { index ->
                            val left = index * pitch + inset
                            val right = (index + 1) * pitch - inset
                            paint.color = track
                            canvas.drawRoundRect(left, 0f, right, height, r, r, paint)
                            val level = (lit - index).coerceIn(0f, 1f)
                            if (level > 0f) {
                                paint.color = fill
                                canvas.drawRoundRect(left, 0f, left + (right - left) * level, height, r, r, paint)
                            }
                        }
                        return
                    }
                    ShapeGeometry.segments(shape, width, fraction) { left, right, fill ->
                        if (fill < right) {
                            paint.alpha = alpha / 5
                            canvas.drawRoundRect(left, 0f, right, height, r, r, paint)
                        }
                        if (fill > left) {
                            paint.alpha = alpha
                            canvas.drawRoundRect(left, 0f, fill, height, r, r, paint)
                        }
                    }
                }
                else -> drawOutline(canvas, w, shape, width, height, dark)
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun drawOutline(
        canvas: Canvas, w: ThemeWidget, shape: ShapeStyle, width: Float, height: Float, dark: Boolean,
    ) {
        val fill = shape.filled && shape.kind != EffectShape.LINE &&
            (shape.kind != EffectShape.PATH || shape.vertices.size >= 6)
        if (fill) {
            paint.style = Paint.Style.FILL
            outline(w, shape, width, height, 0f, true)
            canvas.drawPath(path, paint)
            if (w.borderWidth <= 0f || w.borderOpacity == 0) return
            paint.color = color(if (dark) w.borderColorDark else w.borderColorLight, dark)
            paint.alpha = (paint.alpha * w.borderOpacity + 50) / 100
        }
        // Inset the centreline of strokes. Leave at least half a pixel in very thin widgets.
        val stroke = if (fill) w.borderWidth else w.stroke
        val inset = min(stroke, min(width, height) - .5f) / 2
        paint.strokeWidth = stroke
        paint.style = Paint.Style.STROKE
        outline(w, shape, width, height, inset, fill)
        canvas.drawPath(path, paint)
    }

    private fun outline(
        w: ThemeWidget, shape: ShapeStyle, width: Float, height: Float, inset: Float, close: Boolean,
    ) {
        bounds.set(inset, inset, width - inset, height - inset)
        path.rewind()
        when (shape.kind) {
            EffectShape.RECT -> {
                val r = (w.cornerRadius - inset).coerceAtLeast(0f)
                path.addRoundRect(bounds, r, r, Path.Direction.CW)
            }
            EffectShape.ELLIPSE -> path.addOval(bounds, Path.Direction.CW)
            EffectShape.ARC -> {
                val sweep = w.arcSweep.coerceIn(-360f, 360f)
                if (abs(sweep) == 360f) path.addOval(bounds, Path.Direction.CW)
                else {
                    if (close) path.moveTo(bounds.centerX(), bounds.centerY())
                    path.arcTo(bounds, w.arcStart % 360f, sweep, !close)
                    if (close) path.close()
                }
            }
            EffectShape.LINE, EffectShape.PATH -> {
                val vertices = shape.vertices
                for (i in vertices.indices step 2) {
                    val x = inset + vertices[i] * bounds.width()
                    val y = inset + vertices[i + 1] * bounds.height()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                if (close) path.close()
            }
            else -> return
        }
    }
}
