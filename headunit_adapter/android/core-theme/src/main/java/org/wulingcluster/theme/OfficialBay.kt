package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.RectF
import android.graphics.Shader

/** Small layout hints on ordinary text nodes. No dependency on the source group or its ID. */
internal object OfficialBay {
    private const val TEXT = "native.bay.text"
    const val SHAPE = "native.bay.shape."
    const val RULE = SHAPE + "rule"
    const val SLOT = SHAPE + "slot"
    const val RING = SHAPE + "ring"
    const val EDGE = SHAPE + "edge"
    const val CENTER = SHAPE + "center"

    /** The OEM uses a fixed baseline inside each box, independent of the device's font metrics. */
    class Label(val offset: Float, val lyric: Boolean, val unitSize: Float, private val scroll: Boolean) {
        fun fit(p: Paint, text: String, width: Int): String {
            if (scroll || p.measureText(text) <= width) return text
            val available = width - p.measureText("…")
            if (available <= 0f) return ""
            var n = p.breakText(text, true, available, null)
            if (n > 0 && text[n - 1].isHighSurrogate()) n--
            return text.substring(0, n) + "…"
        }

        // The number and its km suffix are separate editable nodes. Measure the default
        // unit on the actual device, since even the same font size varies across head units.
        fun right(w: ThemeWidget, p: Paint): Float {
            val face = p.typeface
            val size = p.textSize
            p.typeface = Typeface.DEFAULT
            p.textSize = unitSize
            val width = p.measureText("km")
            p.typeface = face
            p.textSize = size
            return w.x + w.width - width - 4f
        }
    }

    fun label(w: ThemeWidget): Label? {
        if (w.visual != TEXT && w.visual != BasicTemplates.SYNCED_LYRIC) return null
        if (w.fontPath.isNotEmpty() || w.overflow != "fit") return null
        val data = w.paramsValue
        if (w.height != data.int("lineHeight", 0) || w.fontSize != data.float("textSize", 0f)) return null
        val baseline = data.int("baseline", -1)
        if (baseline !in 0..w.height) return null
        val unit = if (w.align == "right") data.int("unitSize", 0) else 0
        if (unit !in 0..48 || unit > 0 && w.width < 3 * unit) return null
        return Label(baseline - w.height / 2f, data.bool("lyric", false), unit.toFloat(),
            w.effects?.motions?.any { it.kind == EffectKind.SCROLL } == true)
    }

    // One paint per rendering thread, shared by the small independent cover shapes.
    private class Brushes {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val corners = Path()
        var ruleColor = 0
        var rule: LinearGradient? = null
    }
    private val brushes = ThreadLocal.withInitial { Brushes() }

    /** Native circles have integer radii inside integer node bounds and a 1.6 px stroke.
     * Changing the shape or ratio returns it to the generic editable shape renderer. */
    fun drawShape(canvas: Canvas, w: ThemeWidget, dst: RectF, fill: String): Boolean {
        val shape = w.effects?.shape ?: return false
        if (w.type != WidgetType.BACKGROUND || w.modeTint || w.borderWidth > 0f) return false
        val color = runCatching { Color.parseColor(fill) }.getOrNull() ?: return false
        val tools = brushes.get()!!
        val paint = tools.paint
        paint.style = if (shape.filled) Paint.Style.FILL else Paint.Style.STROKE
        paint.color = color
        paint.isDither = w.visual == RULE
        paint.strokeWidth = w.stroke
        when (w.visual) {
            RING, CENTER -> {
                if (shape.kind != EffectShape.ELLIPSE || shape.filled != (w.visual == CENTER) ||
                    w.width != w.height || w.stroke != 1.6f || w.width < 3) return false
                val radius = dst.width() / 2f - if (shape.filled) 0f else 1f
                canvas.drawCircle(dst.centerX(), dst.centerY(), radius, paint)
            }
            SLOT -> {
                if (shape.kind != EffectShape.RECT || !shape.filled) return false
                tools.corners.rewind()
                tools.corners.addRoundRect(dst, w.cornerRadius, w.cornerRadius, Path.Direction.CW)
                val save = canvas.save()
                try {
                    canvas.clipPath(tools.corners)
                    canvas.drawRect(dst, paint)
                } finally { canvas.restoreToCount(save) }
            }
            EDGE -> {
                if (shape.kind != EffectShape.RECT || shape.filled || w.stroke != 1f || w.cornerRadius < .5f) return false
                val r = w.cornerRadius - .5f
                canvas.drawRoundRect(dst.left + .5f, dst.top + .5f, dst.right - .5f, dst.bottom - .5f, r, r, paint)
            }
            RULE -> {
                if (shape.kind != EffectShape.RECT || !shape.filled || w.cornerRadius != 0f) return false
                if (tools.rule == null || tools.ruleColor != color) {
                    val clear = color and 0x00ffffff
                    tools.rule = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(clear, color, clear), null, Shader.TileMode.CLAMP)
                    tools.ruleColor = color
                }
                val save = canvas.save()
                try {
                    canvas.translate(dst.left, dst.top)
                    canvas.scale(dst.width(), 1f)
                    paint.shader = tools.rule
                    canvas.drawRect(0f, 0f, 1f, dst.height(), paint)
                } finally {
                    paint.shader = null
                    canvas.restoreToCount(save)
                }
            }
            else -> return false
        }
        return true
    }
}
