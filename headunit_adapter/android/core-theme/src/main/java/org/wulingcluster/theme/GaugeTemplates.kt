package org.wulingcluster.theme

import kotlin.math.min
import kotlin.math.roundToInt
import org.wulingcluster.theme.ClusterComponent.*

private val ThemeWidget.needsNativeBlade: Boolean
    get() = width != height || binding == "fuel_bars" && min == 0f && max == 100f

/** Describe the retained safety or geometry logic before replacing an existing gauge. */
fun ThemeWidget.gaugeConversionNote(): String? = when (component) {
    NEEDLE -> if (needsNativeBlade)
        "保留原生指针以匹配椭圆表盘或原车油表刻度。轴心可单独编辑。"
    else "指针转换为带旋转行为的路径。轴心分层编辑，缩放时建议保持正方形。"
    TRAIL -> "轨道、拖尾和端点可分别编辑。拖尾和端点使用原生绘制，更换数值时请保持两者量程一致。"
    SEGMENTS -> "分段条可单独设置段数、间距和颜色。保留原生未点亮轨道。"
    POWER_RAIL -> "功率数字和两侧文字可单独编辑。功率条保留驱动与回收方向校验。"
    else -> null
}

internal object GaugeTemplates : TemplateBuilders() {
    val kinds = setOf(NEEDLE, TRAIL, SEGMENTS, POWER_RAIL)
    const val NATIVE_BLADE = "native.needle.blade"
    const val NATIVE_BAND = "native.trail.band"
    const val NATIVE_TIP = "native.trail.tip"
    const val NATIVE_RAIL = "native.power.rail"
    const val SEGMENT_TRACK = "native.gauge.segments"

    /**
     * Work in the same design rectangle as the other official templates. The caller
     * resizes the subtree once, so undo the original size's stroke scale here.
     */
    fun children(kind: ClusterComponent, original: ThemeWidget? = null): List<ThemeWidget> {
        val frame = kind.create("gauge", kind.width, kind.height)
        val src = original ?: frame
        require(kind in kinds && src.component == kind) { "请选择要转换的仪表" }
        if (kind.isMeter) {
            require(src.binding in Signals.numeric && src.min < src.max) { "请先设定有效的仪表数值和量程" }
        }
        val scale = min(src.width.toFloat() / kind.width, src.height.toFloat() / kind.height)
        val meter = frame.copy(
            x = 0, y = 0, zIndex = 0, binding = src.binding, min = src.min, max = src.max,
            arcStart = src.arcStart, arcSweep = src.arcSweep, reverse = src.reverse,
            stroke = (src.stroke / scale).coerceIn(.1f, 512f), modeTint = src.modeTint,
            accentColor = src.accentColor,
            condition = if (kind == POWER_RAIL) "has:vehicle.power_pct" else "has:" + Signals.wire(src.binding),
        )
        return when (kind) {
            NEEDLE -> needle(meter, src.needsNativeBlade)
            TRAIL -> trail(meter)
            SEGMENTS -> segments(meter)
            POWER_RAIL -> rail(meter)
            else -> error("不支持的仪表")
        }
    }

    private fun ThemeWidget.colorPair() = Colors(accentColor, accentColor)

    private fun ThemeWidget.lowColor() = when (binding) {
        "fuel_bars" -> listOf(state("lt:fuel.bars:15", Colors("#EF4444", "#EF4444")))
        "soc" -> if (component == SEGMENTS) listOf(state("le:battery.soc:20", red)) else emptyList()
        else -> emptyList()
    }

    private fun needle(m: ThemeWidget, nativeBlade: Boolean): List<ThemeWidget> {
        val r = m.width / 2f - m.arcStroke()
        val blade = if (nativeBlade) {
            // A rotated path cannot reproduce an elliptical tip locus or the OEM nonlinear fuel scale.
            m.copy(id = "blade", label = "指针 · 原生刻度", visual = NATIVE_BLADE)
        } else {
            val half = min(m.arcStroke() * .45f, r * .045f)
            val h = half.roundToInt().coerceAtLeast(1)
            val tail = (.15f * r).roundToInt()
            val width = r.roundToInt() + tail
            val radius = m.width / 2
            val sweep = m.arcSweep.coerceIn(-360f, 360f)
            val start = m.arcStart % 360f
            val end = start + sweep
            val rotation = WidgetMotion(
                EffectKind.ROTATE, m.binding, m.min, m.max,
                from = if (m.reverse) end else start, to = if (m.reverse) start else end,
                // Mirror the live gauge's 0.72 retention per 33 ms for the two interpolated inputs.
                smoothingMs = if (m.binding == "speed_kmh" || m.binding == "power_pct") 406 else 0,
            )
            box("blade", "指针路径", radius - tail, radius - h, width, 2 * h, m.colorPair()).copy(
                condition = m.condition, modeTint = m.modeTint, accentColor = m.accentColor,
                effects = WidgetEffects(
                    shape = ShapeStyle(EffectShape.PATH, listOf(0f, 0f, 1f, .42f, 1f, .58f, 0f, 1f)),
                    pivotX = tail.toFloat() / width, pivotY = .5f,
                    motions = listOf(rotation), states = m.lowColor(),
                ),
            )
        }
        fun hub(id: String, label: String, factor: Float, color: Colors, active: Boolean = false): ThemeWidget {
            val radius = (r * factor).roundToInt().coerceAtLeast(1)
            return box(id, label, m.width / 2 - radius, m.height / 2 - radius, 2 * radius, 2 * radius, color)
                .copy(
                    condition = m.condition, modeTint = active && m.modeTint, accentColor = m.accentColor,
                    effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE),
                        states = if (active) m.lowColor() else emptyList()),
                )
        }
        return listOf(
            blade, hub("rim", "轴心外环", .084f, divider),
            hub("hub", "轴心内环", .058f, m.colorPair(), true),
            hub("dot", "轴心圆点", .024f, ink),
        )
    }

    private fun trail(m: ThemeWidget): List<ThemeWidget> {
        val weight = m.arcStroke()
        val inset = (weight / 2f).roundToInt()
        val tip = palette { it.tip }
        return listOf(
            box("track", "拖尾轨道", inset, inset, m.width - 2 * inset, m.height - 2 * inset, palette { it.track })
                .copy(
                    condition = m.condition, arcStart = m.arcStart, arcSweep = m.arcSweep, stroke = weight,
                    opacity = 65, effects = WidgetEffects(shape = ShapeStyle(EffectShape.ARC, filled = false)),
                ),
            m.copy(id = "band", label = "动态拖尾", visual = NATIVE_BAND),
            m.copy(id = "tip", label = "拖尾端点", visual = NATIVE_TIP,
                accentColor = tip.dark, modeTint = false).styles(state("day", tip)),
        )
    }

    private fun segments(m: ThemeWidget): List<ThemeWidget> {
        val pitch = m.width / 20f
        val gap = 2 * min(pitch * .09f, m.height * .06f)
        return listOf(
            box("segments", "分段条", 0, 0, m.width, m.height, m.colorPair()).copy(
                visual = SEGMENT_TRACK,
                binding = m.binding, min = m.min, max = m.max, reverse = m.reverse,
                condition = m.condition, accentColor = m.accentColor, modeTint = m.modeTint,
                cornerRadius = min(pitch * .18f, m.height * .25f),
                effects = WidgetEffects(
                    shape = ShapeStyle(EffectShape.SEGMENTS, count = 20, gap = gap), states = m.lowColor(),
                ),
            ),
        )
    }

    private fun rail(m: ThemeWidget): List<ThemeWidget> {
        val negative = "lt:vehicle.power_pct:0"
        val positive = "gt:vehicle.power_pct:0"
        val charging = "lt:vehicle.power:0"
        val driving = "gt:vehicle.power:0"
        // Keep the numeric readout unavailable on a direction mismatch, just like the native rail.
        val unavailable = StateStyle(format = "—")
        return listOf(
            m.copy(id = "rail", label = "双向功率条", y = 32, height = 16, visual = NATIVE_RAIL),
            text("regeneration", "回收", 4, 2, 56, 27, 15, color = sub, align = "left")
                .styles(state(negative, green).copy(conditions = listOf(negative, "le:vehicle.power:0"))),
            text("power", "当前功率", 65, 0, 150, 32, 22, "power_kw", bold = true, format = "%s kW")
                .copy(precision = 0)
                .styles(
                    unavailable.copy(conditions = listOf(negative, driving)),
                    unavailable.copy(conditions = listOf(positive, charging)),
                    state("missing:vehicle.power_pct", format = "—"),
                ),
            text("drive", "驱动", 220, 2, 56, 27, 15, color = m.colorPair(), align = "right")
                .copy(modeTint = m.modeTint, accentColor = m.accentColor)
                .styles(
                    state("missing:vehicle.power_pct", sub), state("le:vehicle.power_pct:0", sub),
                    state(charging, sub), state("ge:vehicle.power_pct:70", palette { it.hot }),
                ),
        )
    }
}
