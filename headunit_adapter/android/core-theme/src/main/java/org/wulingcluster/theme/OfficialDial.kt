package org.wulingcluster.theme

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt
import org.wulingcluster.theme.ClusterComponent.POWER_RAIL
import org.wulingcluster.theme.ClusterComponent.TRAIL
import org.wulingcluster.theme.L31AuroraWingLogic.SPEED_ARC_START_DEG
import org.wulingcluster.theme.L31AuroraWingLogic.SPEED_ARC_SWEEP_DEG
import org.wulingcluster.theme.L31AuroraWingLogic.WING_CX
import org.wulingcluster.theme.L31AuroraWingLogic.WING_CY
import org.wulingcluster.theme.L31AuroraWingRenderer.Companion.SPEED_MARK_VALUES

/** Each item has its own portable drawing node. The visual key retains the OEM typography,
 * optical alignment or shader for that leaf, independent of its editable name and node ID. */
internal object OfficialDial : TemplateBuilders() {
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

    val arcs = listOf(
        Arc("车速轨道", 151, 1.25f, 1f),
        Arc("外侧光圈", 153, .50f, .20f),
        Arc("内圈一", 137, .75f, .39f),
        Arc("内圈二", 132, .50f, .26f),
        Arc("内圈三", 125, .80f, .11f),
    )

    /** A mark's integer box is only its edit handle. Preserve the subpixel centre used by
     * bakeDial(), which matters at the upper left of the arc. */
    class Mark(val speed: Int) {
        private val angle = L31AuroraWingLogic.speedAngle(speed) * L31AuroraWingRenderer.DEG_TO_RAD
        val x = WING_CX + 165f * cos(angle).toFloat()
        val y = WING_CY + 165f * sin(angle).toFloat()
    }
    val marks = SPEED_MARK_VALUES.map(::Mark)

    val items: List<ThemeWidget> = buildList {
        fun glow(id: String, visual: String, title: String, x: Int, y: Int, width: Int, height: Int) =
            add(box(id, title, x, y, width, height, ice).copy(
                visual = visual, modeTint = visual == MODE_HALO,
                effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE)),
            ))
        glow("halo", HALO, "表盘环境光", 0, 32, 288, 300)
        glow("mode_light", MODE_HALO, "驾驶模式氛围光", 13, 34, 362, 320)
        glow("power_light", BASE_HALO, "功率底部光晕", 78, 316, 236, 36)
        add(box("base_line", "功率底部光线", 92, 343, 208, 1, ice).copy(
            visual = BASE_LINE, effects = WidgetEffects(shape = ShapeStyle(EffectShape.RECT)),
        ))
        for ((i, ring) in arcs.withIndex()) {
            val r = ring.radius + 2
            val color = if (i == 0) palette { it.track } else palette { it.tick }
            val alpha = (255 * ring.alpha).roundToInt().toString(16).padStart(2, '0')
            val rgba = Colors("#" + alpha + color.dark.drop(1), "#" + alpha + color.light.drop(1))
            add(box("arc$i", ring.name, 196 - r, 174 - r, 2 * r, 2 * r, rgba).copy(
                arcStart = SPEED_ARC_START_DEG, arcSweep = SPEED_ARC_SWEEP_DEG, stroke = ring.width,
                effects = WidgetEffects(shape = ShapeStyle(EffectShape.ARC, filled = false)),
                visual = PREFIX + "arc$i",
            ))
        }
        add(box("ticks", "车速刻度", 43, 21, 306, 306, palette { it.tick }).copy(
            stroke = 1.8f, arcStart = SPEED_ARC_START_DEG, arcSweep = SPEED_ARC_SWEEP_DEG,
            effects = WidgetEffects(shape = ShapeStyle(EffectShape.TICKS, count = 37, majorEvery = 8, length = 11f)),
            visual = TICKS,
        ))
        for (mark in marks) {
            val value = mark.speed.toString()
            add(text("mark_$value", "刻度 $value", mark.x.roundToInt() - 15,
                mark.y.roundToInt() - TOP - 9, 30, 18, 13, color = sub, format = value)
                .copy(visual = PREFIX + "mark$value"))
        }
        val motion = TRAIL.create("trail", 380, 376).copy(
            x = 22, y = 0, width = 348, height = 348, zIndex = 0, stroke = 2.5f,
            arcStart = SPEED_ARC_START_DEG, arcSweep = SPEED_ARC_SWEEP_DEG, visual = TRAIL_KEY,
        )
        add(motion.copy(label = "弧形拖尾与流光"))
        add(motion.copy(id = "needle", label = "车速指针与光晕", visual = NEEDLE, stroke = 2.6f))
        add(text("speed", "车速数字", 72, 82, 240, 130, 118, "speed_kmh", bold = true)
            .copy(topSafety = true, visual = SPEED))
        add(text("unit", "车速单位", 146, 202, 100, 30, 19, color = sub, format = "km/h")
            .copy(topSafety = true, visual = UNIT))
        add(text("power", "功率数字", 116, 245, 142, 41, 29, "power_kw", bold = true)
            .copy(visual = KW))
        add(text("power_unit", "功率单位", 162, 255, 100, 32, 17, "power_kw", color = sub, format = " kW")
            .copy(visual = KW_UNIT))
        add(text("power_percent", "输出与回收百分比", 110, 288, 172, 28, 16, "power_pct", color = sub)
            .copy(visual = PERCENT, condition = "ne:vehicle.power_pct:0"))
        add(POWER_RAIL.create("rail", 380, 376).copy(
            x = 112, y = 312, width = 168, height = 24, zIndex = 0, visual = RAIL,
        ))
    }

    /** These keys are available after export even when the receiver lacks the author's library. */
    private val original = (items + listOf(
        text("speed", "巡航设定速度", 9, 80, 44, 36, 23, "cruise_speed", bold = true).copy(visual = CRUISE_VALUE),
        text("label", "设定速度说明", 0, 131, 62, 24, 15, color = sub, format = "设定").copy(visual = CRUISE_LABEL),
    )).associateBy { it.visual }
    val arcByVisual = arcs.mapIndexed { i, arc -> PREFIX + "arc$i" to arc }.toMap()
    val markByVisual = marks.associateBy { PREFIX + "mark" + it.speed }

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
        if (w.type == WidgetType.TEXT && kotlin.math.abs(w.fontSize - base.fontSize * scale) > .6f) return null
        if (w.visual == TICKS && (w.effects?.shape?.count != 37 || w.effects.shape.majorEvery != 8 ||
                kotlin.math.abs(w.effects.shape.length - 11f * scale) > .1f ||
                kotlin.math.abs(w.stroke - 1.8f * scale) > .1f ||
                w.arcStart != base.arcStart || w.arcSweep != base.arcSweep)) return null
        return base
    }

    fun percentage(kw: Int, pct: Int): String =
        if (pct == 0 || L31AuroraWingLogic.isPowerDirectionMismatch(kw, pct)) ""
        else if (pct < 0) "回收 ${-pct}%" else "输出 $pct%"
}

internal val ThemeWidget.isDialPower: Boolean get() =
    visual == OfficialDial.KW || visual == OfficialDial.KW_UNIT || visual == OfficialDial.PERCENT
