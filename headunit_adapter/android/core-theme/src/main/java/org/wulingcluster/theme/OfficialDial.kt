package org.wulingcluster.theme

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.wulingcluster.theme.L31AuroraWingLogic.WING_CX
import org.wulingcluster.theme.L31AuroraWingLogic.WING_CY

/** Each item has its own portable drawing node. The visual key retains the OEM typography,
 * optical alignment or shader for that leaf, independent of its editable name and node ID. */
internal object OfficialDial {
    const val PREFIX = "native.dial."
    const val HALO = PREFIX + "halo"
    const val MODE_HALO = PREFIX + "modeHalo"
    const val BASE_HALO = PREFIX + "baseHalo"
    const val BASE_LINE = PREFIX + "baseLine"
    const val SPEED = PREFIX + "speed"
    const val UNIT = PREFIX + "unit"
    const val KW = PREFIX + "kw"
    const val KW_UNIT = PREFIX + "kwUnit"
    const val PERCENT = PREFIX + "percent"
    const val RAIL = PREFIX + "rail"
    const val TRAIL_KEY = PREFIX + "trail"
    const val NEEDLE = PREFIX + "needle"
    const val TICKS = PREFIX + "ticks"
    const val CRUISE_VALUE = PREFIX + "cruiseValue"
    const val CRUISE_LABEL = PREFIX + "cruiseLabel"
    const val TOP = L31AuroraWingLogic.BODY_LOCKED_TOP_Y

    data class Arc(val name: String, val radius: Int, val width: Float, val alpha: Float)

    private val original by lazy { wingOriginals(ClusterComponent.NAV_LEFT_WING, PREFIX) }

    // The complete dial and its editable leaves use the same ordered rings.
    val arcByVisual by lazy {
        original.filterValues { it.effects?.shape?.kind == EffectShape.ARC }.mapValues { (_, node) ->
            val radius = node.paramsValue.int("radius", 0)
            val alpha = node.paramsValue.float("alpha", 1f)
            require(radius > 0 && alpha in 0f..1f) { "表盘圆弧参数无效 ${node.visual}" }
            Arc(node.label, radius, node.stroke, alpha)
        }
    }
    val arcs by lazy { arcByVisual.values.toList() }

    /** Integer edit boxes cannot represent the dial's exact subpixel centres. */
    class Mark(val speed: Int, radius: Float) {
        private val angle = L31AuroraWingLogic.speedAngle(speed) * L31AuroraWingRenderer.DEG_TO_RAD
        val x = WING_CX + radius * cos(angle).toFloat()
        val y = WING_CY + radius * sin(angle).toFloat()
    }

    val markByVisual by lazy {
        original.filterKeys { it.startsWith(PREFIX + "mark") }.mapValues { (_, node) ->
            val speed = node.paramsValue.int("speed", -1)
            val radius = node.paramsValue.float("radius", 0f)
            require(speed >= 0 && radius > 0f) { "表盘刻度参数无效 ${node.visual}" }
            Mark(speed, radius)
        }
    }

    /** Never let the OEM accent or optical alignment override a font, style or signal
     * deliberately chosen by the user. The regular V2 drawing path handles those edits. */
    fun originalStyle(w: ThemeWidget): ThemeWidget? {
        val base = original[w.visual] ?: return null
        if (base.type != w.type || base.component != w.component) return null
        if (w.type == WidgetType.INSTRUMENT) return base
        if (w.visual == HALO || w.visual == MODE_HALO || w.visual == BASE_HALO || w.visual == BASE_LINE) {
            return base.takeIf { w.effects?.shape?.kind == base.effects?.shape?.kind &&
                w.effects?.shape?.filled == true && w.borderWidth == 0f }
        }
        if (base.binding != w.binding || w.modeTint != base.modeTint || w.precision != base.precision ||
            w.fontPath.isNotEmpty() || w.format != base.format || w.bold != base.bold ||
            w.align != base.align || w.overflow != base.overflow || w.dynamic.isNotEmpty() ||
            w.colorDark != base.colorDark || w.colorLight != base.colorLight ||
            w.accentColor != base.accentColor || w.effects?.shadow != null ||
            w.effects?.motions?.any { it.kind == EffectKind.SCROLL } == true ||
            w.effects?.shape?.kind != base.effects?.shape?.kind || w.borderWidth != 0f ||
            w.effects?.shape?.filled != base.effects?.shape?.filled) return null
        val scale = minOf(w.width.toFloat() / base.width, w.height.toFloat() / base.height)
        if (w.type == WidgetType.TEXT && abs(w.fontSize - base.fontSize * scale) > .6f) return null
        if (w.visual == TICKS) {
            val ticks = w.effects?.shape ?: return null
            val source = base.effects?.shape ?: return null
            if (ticks.count != source.count || ticks.majorEvery != source.majorEvery ||
                abs(ticks.length - source.length * scale) > .1f || abs(w.stroke - base.stroke * scale) > .1f ||
                w.arcStart != base.arcStart || w.arcSweep != base.arcSweep) return null
        }
        return base
    }

    fun percentage(kw: Int, pct: Int): String =
        if (pct == 0 || L31AuroraWingLogic.isPowerDirectionMismatch(kw, pct)) ""
        else if (pct < 0) "回收 ${-pct}%" else "输出 $pct%"
}

internal val ThemeWidget.isDialPower: Boolean get() =
    visual == OfficialDial.KW || visual == OfficialDial.KW_UNIT || visual == OfficialDial.PERCENT
