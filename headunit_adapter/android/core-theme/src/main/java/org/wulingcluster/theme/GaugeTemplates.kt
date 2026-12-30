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

internal object GaugeTemplates {
    val kinds get() = ComponentAssets.kinds("gauge")
    const val NATIVE_BLADE = "native.needle.blade"
    const val NATIVE_BAND = "native.trail.band"
    const val NATIVE_TIP = "native.trail.tip"
    const val NATIVE_RAIL = "native.power.rail"
    const val SEGMENT_TRACK = "native.gauge.segments"

    fun custom(node: ThemeWidget, base: ThemeWidget): Boolean =
        node.binding != base.binding || node.min != base.min || node.max != base.max ||
            node.stroke != base.stroke || node.arcStart != base.arcStart || node.arcSweep != base.arcSweep ||
            node.reverse != base.reverse || node.width != base.width || node.height != base.height ||
            node.accentColor != base.accentColor || node.modeTint != base.modeTint

    /** The JSON owns all layouts, paths, colours and state rules. Only adapt a customised
     * source instrument's inputs before the common component resizer places its children. */
    fun children(kind: ClusterComponent, original: ThemeWidget? = null): List<ThemeWidget> {
        require(kind in kinds && (original == null || original.component == kind)) { "请选择要转换的仪表" }
        val nodes = ComponentAssets.children(kind)
        val source = original ?: return nodes
        val base = kind.create("gauge", kind.width, kind.height)
        if (!custom(source, base)) return nodes
        if (kind.isMeter) {
            require(source.binding in Signals.numericKeys && source.min < source.max) { "请先设定有效的仪表数值和量程" }
        }
        // Width and height are applied later, so compensate for the upcoming stroke scale.
        val scale = min(source.width.toFloat() / kind.width, source.height.toFloat() / kind.height)
        val meter = base.copy(
            x = 0, y = 0, zIndex = 0, binding = source.binding, min = source.min, max = source.max,
            arcStart = source.arcStart, arcSweep = source.arcSweep, reverse = source.reverse,
            stroke = (source.stroke / scale).coerceIn(.1f, 512f), modeTint = source.modeTint,
            accentColor = source.accentColor,
            condition = "has:" + Signals.wire(source.binding),
        )
        val accents = ComponentAssets.accents(kind)
        return nodes.map { leaf ->
            val node = if (leaf.id in accents) leaf.tinted(meter, base) else leaf
            when (kind) {
                NEEDLE -> needle(node, meter, base, source.needsNativeBlade)
                TRAIL -> trail(node, meter, base)
                SEGMENTS -> if (node.visual == SEGMENT_TRACK) node.copy(
                    binding = meter.binding, min = meter.min, max = meter.max, reverse = meter.reverse,
                    condition = meter.condition, effects = node.forInput(meter),
                ) else node
                else -> node
            }
        }
    }

    private fun ThemeWidget.tinted(meter: ThemeWidget, base: ThemeWidget): ThemeWidget {
        val changed = meter.accentColor != base.accentColor
        val changeFill = changed && type != WidgetType.INSTRUMENT
        return copy(
            modeTint = if (meter.modeTint != base.modeTint) meter.modeTint else modeTint,
            accentColor = if (changed) meter.accentColor else accentColor,
            colorDark = if (changeFill) meter.accentColor else colorDark,
            colorLight = if (changeFill) meter.accentColor else colorLight,
        )
    }

    /** The template has a battery alert. Rebinding the meter must not let low battery
     * colour a speed or fuel reading. Keep other authored states, including their order. */
    private fun ThemeWidget.forInput(meter: ThemeWidget): WidgetEffects {
        val fx = requireNotNull(effects)
        if (binding == meter.binding) return fx
        val states = if (binding == "soc") fx.states.filterNot { state ->
            state.conditions.singleOrNull()?.startsWith("le:battery.soc:") == true
        } else fx.states
        return fx.copy(states = if (meter.binding == "fuel_bars") {
            listOf(StateStyle(listOf("lt:fuel.bars:15"), colorDark = "#EF4444", colorLight = "#EF4444")) + states
        } else states)
    }

    private fun needle(n: ThemeWidget, m: ThemeWidget, base: ThemeWidget, native: Boolean): ThemeWidget {
        val radius = m.width * .5f - m.arcStroke()
        val ratio = radius / (base.width * .5f - base.arcStroke())
        if (n.id == "blade") {
            // An ellipse or an OEM fuel scale needs the native angle/length projection.
            if (native) return m.copy(id = n.id, label = "指针 · 原生刻度", visual = NATIVE_BLADE)
            val fx = n.forInput(m)
            val tail = (fx.pivotX * n.width * ratio).roundToInt()
            val width = ((1f - fx.pivotX) * n.width * ratio).roundToInt() + tail
            val half = if (ratio == 1f) n.height / 2 else
                min(m.arcStroke() * .45f, radius * .045f).roundToInt().coerceAtLeast(1)
            val start = m.arcStart % 360f
            val end = start + m.arcSweep.coerceIn(-360f, 360f)
            val motion = fx.motions.map {
                if (it.kind != EffectKind.ROTATE) it else it.copy(
                    source = m.binding, inputMin = m.min, inputMax = m.max,
                    from = if (m.reverse) end else start, to = if (m.reverse) start else end,
                    smoothingMs = if (m.binding == "speed_kmh" || m.binding == "power_pct") it.smoothingMs else 0,
                )
            }
            return n.copy(
                x = n.x + (fx.pivotX * n.width).roundToInt() - tail, y = n.y + n.height / 2 - half,
                width = width, height = 2 * half, condition = m.condition,
                effects = fx.copy(pivotX = tail.toFloat() / width, motions = motion),
            )
        }
        if (n.id != "rim" && n.id != "hub" && n.id != "dot") return n
        val hub = if (n.id == "hub") n.copy(effects = n.forInput(m)) else n
        val size = (n.width * .5f * ratio).roundToInt().coerceAtLeast(1)
        return hub.copy(
            x = n.x + n.width / 2 - size, y = n.y + n.height / 2 - size,
            width = 2 * size, height = 2 * size, condition = m.condition,
        )
    }

    private fun trail(n: ThemeWidget, m: ThemeWidget, base: ThemeWidget): ThemeWidget {
        if (n.id == "track") {
            val delta = (m.arcStroke() / 2f).roundToInt() - (base.arcStroke() / 2f).roundToInt()
            return n.copy(
                x = n.x + delta, y = n.y + delta, width = n.width - 2 * delta, height = n.height - 2 * delta,
                condition = m.condition, arcStart = m.arcStart, arcSweep = m.arcSweep, stroke = m.arcStroke(),
            )
        }
        if (n.visual != NATIVE_BAND && n.visual != NATIVE_TIP) return n
        return n.copy(
            binding = m.binding, min = m.min, max = m.max, reverse = m.reverse, condition = m.condition,
            stroke = m.stroke, arcStart = m.arcStart, arcSweep = m.arcSweep,
        )
    }
}
