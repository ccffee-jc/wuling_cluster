package org.wulingcluster.theme

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import org.wulingcluster.sdk.StandardVehicleState

internal data class EffectFrame(
    val widget: ThemeWidget,
    val degrees: Float,
    val scale: Float,
    val tx: Float,
    val ty: Float,
    val scroll: Float?,
    val colorActive: Boolean = false,
)

/**
 * One clocked projection per node per renderer. The original node and scene stay immutable.
 * State and animation alpha multiply the inherited alpha, never bypass a hidden parent.
 */
internal class EffectPlayer {
    private var source: ThemeWidget? = null
    private var branch: StateStyle? = null
    private var night = false
    private var styled: ThemeWidget? = null
    private var projected: ThemeWidget? = null
    private var lastTime = -1L
    private var singleLine: String? = null
    private var singlePosition = 0L
    private val moving = BooleanArray(EffectKind.entries.size)
    private val values = FloatArray(EffectKind.entries.size) { Float.NaN }

    var needsMotion = false
        private set
    var blinkHalfMs: Long? = null
        private set

    fun clear() {
        source = null
        styled = null
        projected = null
        branch = null
        lastTime = -1L
        singleLine = null
        singlePosition = 0L
        values.fill(Float.NaN)
        moving.fill(false)
        needsMotion = false
        blinkHalfMs = null
    }

    private fun StateStyle.applyTo(w: ThemeWidget, night: Boolean): ThemeWidget {
        val hasImage = assetDark.isNotEmpty() || assetLight.isNotEmpty()
        val color = if (night) colorDark.ifEmpty { colorLight } else colorLight.ifEmpty { colorDark }
        return w.copy(
            x = w.x + dx, y = w.y + dy, width = width ?: w.width, height = height ?: w.height,
            fontSize = fontSize ?: w.fontSize, format = format ?: w.format,
            opacity = w.opacity * (opacity ?: 100) / 100,
            assetDark = if (hasImage) assetDark.ifEmpty { assetLight } else w.assetDark,
            assetLight = if (hasImage) assetLight.ifEmpty { assetDark } else w.assetLight,
            dynamic = if (hasImage) "" else w.dynamic,
            colorDark = color.ifEmpty { w.colorDark }, colorLight = color.ifEmpty { w.colorLight },
            accentColor = color.ifEmpty { w.accentColor }, modeTint = w.modeTint && color.isEmpty(),
        )
    }

    fun resolve(w: ThemeWidget, s: StandardVehicleState, now: Long): EffectFrame? {
        val effects = checkNotNull(w.effects)
        val style = effects.matching(s, w)
        if (style?.hidden == true || style == null && effects.hideDefault) {
            clear()
            return null
        }
        if (source !== w || now < lastTime) clear()
        if (styled == null || branch !== style || night != s.themeDark) {
            source = w
            branch = style
            night = s.themeDark
            styled = style?.applyTo(w, night) ?: w
            projected = styled
        }
        val base = checkNotNull(styled)
        val color = style != null && (style.colorDark.isNotEmpty() || style.colorLight.isNotEmpty())
        var rotation = 0f
        var tx = 0f
        var ty = 0f
        var scale = 1f
        var alpha = base.opacity
        var scroll: Float? = null
        needsMotion = false
        blinkHalfMs = style?.blinkMs?.takeIf { it > 0 }?.let { it / 2L }
        for (i in effects.motions.indices) {
            val m = effects.motions[i]
            when (m.kind) {
                EffectKind.BLINK -> blinkHalfMs = (m.durationMs.takeIf { it > 0 } ?: 1000) / 2L
                EffectKind.SCROLL -> {
                    val period = m.durationMs.takeIf { it > 0 } ?: 5000
                    scroll = if (w.visual == BasicTemplates.SYNCED_LYRIC && w.binding == "media_lyric_current")
                        lyricPhase(period) else (now % period).toFloat() / period
                }
                else -> {
                    val value = value(m, s, now) ?: continue
                    when (m.kind) {
                        EffectKind.ROTATE -> rotation = value
                        EffectKind.SCALE -> scale = value
                        EffectKind.TRANSLATE_X -> tx = value
                        EffectKind.TRANSLATE_Y -> ty = value
                        EffectKind.OPACITY -> alpha = (base.opacity * value / 100f).roundToInt()
                        else -> Unit
                    }
                }
            }
        }
        blinkHalfMs?.let { if ((now / it) % 2 != 0L) alpha = 0 }
        lastTime = now
        if (projected?.opacity != alpha) projected = if (alpha == base.opacity) base else base.copy(opacity = alpha)
        return EffectFrame(checkNotNull(projected), rotation, scale, tx, ty, scroll, color)
    }

    /** A lyric stops with playback, follows seeks and resets at each timestamp.
     * Single-line bridges publish a new current line at time zero. Their line elapsed
     * time starts at the first observation, not at the start of the song. */
    private fun lyricPhase(fallbackMs: Int): Float {
        val frame = BindingFrame.current
        val position = ThemeMediaState.positionMs
        val start = frame.number("media.lyric_start_ms")?.toLong() ?: return 0f
        val end = frame.number("media.lyric_end_ms")?.toLong()
        val single = start == 0L && frame.number("media.lyric_count") == 1f
        if (single) {
            val current = ThemeMediaState.lyricCurrent
            if (current != singleLine || position < singlePosition) {
                singlePosition = position
                singleLine = current
            }
        } else singleLine = null
        val elapsed = position - if (single) singlePosition else start
        val span = if (single || end == null || end <= start) fallbackMs.toLong()
            else minOf(12_000L, end - start)
        val hold = minOf(span / 6, 450L)
        val fraction = ((elapsed - hold).toFloat() / (span - 2 * hold)).coerceIn(0f, 1f)
        // Text painting leaves 10% of a normal scroll at each end. The native
        // lyric hold above is time-based, so use only the moving part of the range.
        return .1f + .8f * fraction
    }

    private fun value(m: WidgetMotion, state: StandardVehicleState, now: Long): Float? {
        val index = m.kind.ordinal
        val fraction = when {
            m.source.isNotEmpty() -> {
                val number = Signals.number(m.source, state)
                if (number == null || !number.isFinite() ||
                    (m.source.startsWith("media_") && !Signals.present(m.source, state))) {
                    // A missing value has no numeric meaning. Restore the untransformed node.
                    moving[index] = false
                    values[index] = Float.NaN
                    return null
                }
                ((number.toDouble() - m.inputMin) / (m.inputMax.toDouble() - m.inputMin)).coerceIn(0.0, 1.0).toFloat()
            }
            m.durationMs == 0 -> 0f
            else -> (now % m.durationMs).toFloat() / m.durationMs
        }
        val target = m.from + fraction * (m.to - m.from)
        val previous = values[index]
        if (m.smoothingMs == 0 || previous.isNaN() || lastTime < 0) {
            values[index] = target
            return target
        }
        // Frame-rate independent exponential interpolation. Snap near the target to stop invalidations.
        // An unscheduled idle interval preceded a just-arrived value, not a long animation frame.
        val elapsed = (now - lastTime).coerceAtMost(if (moving[index]) 250L else 33L)
        val factor = (1.0 - exp(-4.0 * elapsed / m.smoothingMs)).toFloat()
        val candidate = previous + factor * (target - previous)
        val delta = if (m.kind == EffectKind.SCALE) .0001f else .01f
        val result = if (abs(target - candidate) < delta || (candidate == previous && now > lastTime))
            target else candidate
        values[index] = result
        moving[index] = result != target
        if (moving[index]) needsMotion = true
        return result
    }
}
