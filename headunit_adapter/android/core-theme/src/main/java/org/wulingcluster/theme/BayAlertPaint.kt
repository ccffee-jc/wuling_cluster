package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/**
 * Leaf paints only. The asset specifies geometry, colour, visibility, text and
 * conditions. VehicleAlerts and the selected bay remain the sole arbitrators.
 */
internal object BayAlertPaint {
    const val PREFIX = "native.bay.alert."

    private class Tools {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        val path = Path()
    }
    private val brushes = object : ThreadLocal<Tools>() {
        override fun initialValue() = Tools()
    }

    fun draw(
        canvas: Canvas, w: ThemeWidget, dst: RectF, state: StandardVehicleState,
        prefs: L31VisualPrefs, colorActive: Boolean,
    ): Boolean {
        // Priority coverage follows the edited bounds, even if a custom font or shadow
        // sends a label through the general-purpose text renderer.
        PriorityRegions.mark(canvas, dst.left, dst.top, dst.right, dst.bottom)
        if (w.modeTint) return false
        val dark = state.themeDark
        val color = runCatching { Color.parseColor(w.paintColor(dark, prefs, colorActive)) }.getOrNull()
            ?: return false
        val t = brushes.get()!!
        if (w.type == WidgetType.TEXT) {
            if (w.fontPath.isNotEmpty() || w.overflow != "fit" || w.effects?.shadow != null ||
                w.effects?.motions?.any { it.kind == EffectKind.SCROLL } == true) return false
            val y = when (w.visual) {
                PREFIX + "item" -> dst.centerY() + w.fontSize * .34f
                PREFIX + "text" -> {
                    val h = w.paramsValue.int("lineHeight", 0)
                    val base = w.paramsValue.int("baseline", -1)
                    if (h !in 1..8192 || base !in 0..h) return false
                    dst.top + dst.height() * base / h
                }
                else -> return false
            }
            val text = resolveBindingText(w, state)
            val p = t.text
            p.color = color
            p.typeface = if (w.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            p.textSize = w.fontSize
            p.textAlign = when (w.align) {
                "left" -> Paint.Align.LEFT
                "right" -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            val x = when (p.textAlign) {
                Paint.Align.LEFT -> dst.left
                Paint.Align.RIGHT -> dst.right
                else -> dst.centerX()
            }
            // The dashboard compresses long names horizontally to preserve their baseline.
            p.textScaleX = 1f
            val advance = p.measureText(text)
            if (advance > dst.width()) p.textScaleX = dst.width() / advance
            val save = canvas.save()
            try {
                if (canvas.clipRect(dst)) canvas.drawText(text, x, y, p)
            } finally {
                canvas.restoreToCount(save)
            }
            return true
        }
        if (w.type != WidgetType.BACKGROUND || w.borderWidth > 0f) return false
        val shape = w.effects?.shape
        if (w.visual == PREFIX + "edge") {
            // The original 1px stroke lies exactly on the box edge. An extra shape
            // clip rounds the four antialiased corners differently on Android 9.
            if (shape != null) return false
        } else if (shape?.kind != EffectShape.RECT || !shape.filled) return false
        t.fill.color = color
        val radius = w.cornerRadius
        when (w.visual) {
            PREFIX + "panel" -> if (radius == 0f) canvas.drawRect(dst, t.fill)
                else canvas.drawRoundRect(dst, radius, radius, t.fill)
            PREFIX + "tile", PREFIX + "edge" -> {
                val edge = w.visual == PREFIX + "edge"
                val inset = if (edge) w.stroke / 2f else .5f
                if (dst.width() <= 2 * inset || dst.height() <= 2 * inset) return false
                val paint = if (!edge) t.fill else t.outline.apply { this.color = color; strokeWidth = w.stroke }
                canvas.drawRoundRect(dst.left + inset, dst.top + inset, dst.right - inset, dst.bottom - inset,
                    radius, radius, paint)
            }
            PREFIX + "sign" -> {
                val day = if (prefs.followVehicleDayNight) !dark else prefs.manualDayMode
                val save = canvas.save()
                try {
                    canvas.translate(dst.centerX(), dst.centerY())
                    canvas.scale(dst.width() / 26f, dst.height() / 26f)
                    warning(canvas, t.path, t.fill, 0f, 0f, color, day)
                } finally {
                    canvas.restoreToCount(save)
                }
            }
            else -> return false
        }
        return true
    }

    /** Shared with the built-in dashboard, including its two-stroke exclamation mark. */
    fun warning(canvas: Canvas, path: Path, paint: Paint, x: Float, y: Float, color: Int, day: Boolean) {
        path.rewind()
        path.moveTo(x, y - 12f)
        path.lineTo(x + 12f, y + 10f)
        path.lineTo(x - 12f, y + 10f)
        path.close()
        paint.shader = null
        paint.color = color
        canvas.drawPath(path, paint)
        paint.color = if (day) Color.WHITE else 0xFF17191C.toInt()
        canvas.drawRoundRect(x - 1.5f, y - 5f, x + 1.5f, y + 2f, 1f, 1f, paint)
        canvas.drawCircle(x, y + 6f, 1.8f, paint)
    }
}
