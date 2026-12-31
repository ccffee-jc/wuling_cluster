package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

internal val EffectFrame.px get() = widget.x + widget.width * checkNotNull(widget.effects).pivotX
internal val EffectFrame.py get() = widget.y + widget.height * checkNotNull(widget.effects).pivotY

/**
 * Bound the four transformed corners in scene coordinates. This mirrors the Canvas transform
 * (uniform scale and rotation about the authored pivot, then translation in scene pixels).
 * Actual damage uses these tight bounds, even if a moving node can visit the entire paint grid.
 */
internal fun EffectFrame.paintArea(): PaintArea {
    val angle = Math.toRadians(degrees.toDouble())
    val c = cos(angle) * scale
    val s = sin(angle) * scale
    val dx = widget.x - px + widget.width * .5
    val dy = widget.y - py + widget.height * .5
    val cx = px + tx + dx * c - dy * s
    val cy = py + ty + dx * s + dy * c
    val w = (abs(c) * widget.width + abs(s) * widget.height) * .5
    val h = (abs(s) * widget.width + abs(c) * widget.height) * .5
    return PaintArea(floor(cx - w).toInt(), floor(cy - h).toInt(),
        ceil(cx + w).toInt(), ceil(cy + h).toInt())
}

internal fun EffectFrame.pickableAt(x: Float, y: Float): Boolean {
    if (widget.opacity == 0 || scale <= 0f) return false
    val angle = Math.toRadians(degrees.toDouble())
    val c = cos(angle) / scale
    val s = sin(angle) / scale
    val dx = x - tx - px
    val dy = y - ty - py
    return widget.pickableAt((px + dx * c + dy * s).toFloat(), (py - dx * s + dy * c).toFloat())
}

/**
 * The grid and the backdrop compiler need *possible* bounds, not this frame's pose.
 * Include default placement (missing signal), all state rectangles and mapped extremes.
 * For rotation, the furthest corner's circle covers all intermediate angles.
 */
internal fun ThemeWidget.effectCoverage(): PaintArea {
    val fx = checkNotNull(effects)
    var left = x.toFloat()
    var top = y.toFloat()
    var right = left + width
    var bottom = top + height
    var minX = 0f
    var maxX = 0f
    var minY = 0f
    var maxY = 0f
    var scale = 1f
    var rotate = false
    for (m in fx.motions) when (m.kind) {
        EffectKind.TRANSLATE_X -> {
            minX = minOf(0f, m.from, m.to)
            maxX = maxOf(0f, m.from, m.to)
        }
        EffectKind.TRANSLATE_Y -> {
            minY = minOf(0f, m.from, m.to)
            maxY = maxOf(0f, m.from, m.to)
        }
        EffectKind.SCALE -> scale = maxOf(1f, m.from, m.to)
        EffectKind.ROTATE -> rotate = true
        else -> Unit
    }
    fun include(l: Int, t: Int, w: Int, h: Int) {
        val px = w * fx.pivotX
        val py = h * fx.pivotY
        val radius = if (rotate) kotlin.math.hypot(maxOf(px, w - px), maxOf(py, h - py)) else 0f
        left = minOf(left, l + px - maxOf(px, radius) * scale)
        top = minOf(top, t + py - maxOf(py, radius) * scale)
        right = maxOf(right, l + px + maxOf(w - px, radius) * scale)
        bottom = maxOf(bottom, t + py + maxOf(h - py, radius) * scale)
    }
    include(x, y, width, height)
    for (style in fx.states) include(x + style.dx, y + style.dy, style.width ?: width, style.height ?: height)
    return PaintArea(floor(left + minX).toInt(), floor(top + minY).toInt(),
        ceil(right + maxX).toInt(), ceil(bottom + maxY).toInt())
}

/** Mutable only on the compositor worker. Each instance owns its smoothing and deadlines. */
internal class LiveEffect(val index: Int, private val source: ThemeWidget, private val screen: PaintArea) {
    private val player = EffectPlayer()
    private val motions = checkNotNull(source.effects).motions
    private val alphaLoop = motions.any {
        it.kind == EffectKind.OPACITY && it.source.isEmpty() && it.durationMs > 0 && it.from != it.to
    }
    private val loop = motions.any {
        it.kind != EffectKind.BLINK && it.kind != EffectKind.SCROLL &&
            it.source.isEmpty() && it.durationMs > 0 && it.from != it.to
    }
    // The renderer knows the measured glyph width. A short title should never keep a
    // static dashboard awake. A changed title is measured on its first normal paint.
    var scrolling = false
    private val syncedLyric = source.visual == BasicTemplates.SYNCED_LYRIC && source.binding == "media_lyric_current"
    private var lineMoving = false
    val needsLyricTick get() = syncedLyric && scrolling && lineMoving && area != null
    val needsTick get() = frame != null && (player.needsMotion || alphaLoop ||
        area != null && (loop || scrolling && (!syncedLyric || lineMoving)))
    var deadline = Long.MAX_VALUE
        private set
    var frame: EffectFrame? = null
        private set
    var area: PaintArea? = null
        private set
    var previous: PaintArea? = null
        private set

    fun beginFrame(reset: Boolean) {
        previous = area
        if (reset) {
            player.clear()
            frame = null
            area = null
            scrolling = false
            deadline = Long.MAX_VALUE
        }
    }

    fun update(visible: Boolean, s: StandardVehicleState, now: Long): Boolean {
        val before = frame
        val next = if (visible) player.resolve(source, s, now) else null
        if (next == null) {
            if (before != null) player.clear()
            scrolling = false
        }
        // Retain the width measurement while paused. A seek can move the same line back
        // from its final position, even when there was no reason to paint the pause itself.
        if (syncedLyric) {
            val phase = next?.scroll
            lineMoving = ThemeMediaState.playing && phase != null && phase > 0f && phase < .9f
        }
        val blink = player.blinkHalfMs
        deadline = if (next != null && blink != null) now + blink - now % blink else Long.MAX_VALUE
        if (before == next) return false
        frame = next
        if (before != null && next != null && before.widget === next.widget &&
            before.degrees == next.degrees && before.scale == next.scale &&
            before.tx == next.tx && before.ty == next.ty && before.colorActive == next.colorActive) {
            // A new media sample may only advance the scroll clock of a short line.
            return scrolling
        }
        area = when {
            next == null || next.widget.opacity == 0 -> null
            source.type == WidgetType.TEXT && source.overflow == "legacy" -> screen
            else -> next.paintArea()
        }
        return true
    }
}
