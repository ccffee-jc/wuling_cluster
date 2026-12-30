package org.wulingcluster.hub.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlin.math.roundToInt
import org.wulingcluster.theme.*

internal val shapeChoices: Map<String, String> = linkedMapOf(
    "shape.rect" to "矩形",
    "shape.ellipse" to "圆形 / 椭圆",
    "shape.line" to "线条",
    "shape.path" to "自定义路径",
    "shape.arc" to "圆弧 / 扇形",
    "shape.ticks" to "仪表刻度",
    "shape.segments" to "可调分段条",
)

internal val ThemeWidget.isShapeNode: Boolean get() = effects?.shape != null

internal fun createShape(id: String, width: Int, height: Int): ThemeWidget {
    val kind = EffectShape.valueOf(id.removePrefix("shape.").uppercase())
    val (designW, designH) = when (kind) {
        EffectShape.RECT -> 240 to 128
        EffectShape.ELLIPSE -> 148 to 148
        EffectShape.LINE -> 220 to 16
        EffectShape.PATH -> 150 to 114
        EffectShape.SEGMENTS -> 240 to 24
        EffectShape.ARC, EffectShape.TICKS -> 240 to 240
    }
    val scale = minOf(1f, width.toFloat() / designW, height.toFloat() / designH)
    val w = (designW * scale).roundToInt().coerceAtLeast(1)
    val h = (designH * scale).roundToInt().coerceAtLeast(1)
    val radius = when (kind) {
        EffectShape.RECT -> 14f
        EffectShape.SEGMENTS -> 4f
        else -> 0f
    }
    val shape = ShapeStyle(
        kind = kind,
        filled = kind !in listOf(EffectShape.LINE, EffectShape.TICKS, EffectShape.ARC),
        count = if (kind == EffectShape.TICKS) 41 else 16,
        length = (16f * scale).coerceAtLeast(.1f),
        gap = 3f * scale,
    )
    return ThemeWidget(
        UUID.randomUUID().toString(), shapeChoices.getValue(id), WidgetType.BACKGROUND,
        (width - w) / 2, (height - h) / 2, w, h,
        binding = if (kind == EffectShape.SEGMENTS) "soc" else "",
        locked = false, colorDark = "#71E1CC", colorLight = "#137566",
        cornerRadius = radius * scale, borderOpacity = 100,
        stroke = ((if (kind == EffectShape.ARC) 8f else 3f) * scale).coerceAtLeast(.1f),
        effects = WidgetEffects(shape = shape),
    )
}

@Composable
internal fun ShapeInspector(s: StudioState, n: ThemeWidget) {
    val shape = n.effects?.shape ?: return
    val kind = shape.kind
    fun change(transform: (ShapeStyle) -> ShapeStyle) = s.edit(n.id) {
        val effects = it.effects ?: return@edit it
        val original = effects.shape ?: return@edit it
        it.copy(effects = effects.copy(shape = transform(original)))
    }
    Title(shapeChoices.getValue("shape.${kind.name.lowercase()}"))
    if (kind == EffectShape.PATH || kind == EffectShape.LINE) {
        var open by remember(n.id, kind) { mutableStateOf(false) }
        Action("编辑顶点 · ${shape.vertices.size / 2} 个", Modifier.fillMaxWidth(), selected = true) {
            open = true
        }
        if (open) PointEditor(shape, { open = false }) { points ->
            change { it.copy(points = points) }
            open = false
        }
    }
    if (kind == EffectShape.ARC || kind == EffectShape.TICKS) {
        Num("起始角度", n.arcStart, Modifier.fillMaxWidth()) { angle ->
            s.edit { it.copy(arcStart = angle % 360f) }
        }
        Num("弧长角度", n.arcSweep, Modifier.fillMaxWidth()) { sweep ->
            s.edit { it.copy(arcSweep = sweep.coerceIn(-360f, 360f)) }
        }
    }
    if (kind == EffectShape.TICKS || kind == EffectShape.SEGMENTS) {
        Num(if (kind == EffectShape.TICKS) "刻度数" else "分段数", shape.count, Modifier.fillMaxWidth()) { count ->
            change { it.copy(count = count.toInt().coerceIn(2, 360)) }
        }
    }
    if (kind == EffectShape.TICKS) {
        Num("主刻度间隔", shape.majorEvery, Modifier.fillMaxWidth()) { count ->
            change { it.copy(majorEvery = count.toInt().coerceIn(1, 360)) }
        }
        Num("主刻度长度", shape.length, Modifier.fillMaxWidth()) { length ->
            change { it.copy(length = length.coerceIn(.1f, 2048f)) }
        }
    }
    if (kind == EffectShape.SEGMENTS) {
        Num("分段间距", shape.gap, Modifier.fillMaxWidth()) { gap ->
            change { it.copy(gap = gap.coerceIn(0f, 1024f)) }
        }
        val numeric = remember { mapOf("" to "全部点亮") + Signals.names.filterKeys { it in Signals.numeric } }
        Pick("数值", n.binding, numeric) { key ->
            s.edit {
                when (key) {
                    "fuel_bars", "soc" -> it.copy(binding = key, min = 0f, max = 100f)
                    "speed_kmh" -> it.copy(binding = key, min = 0f, max = 180f)
                    "power_pct" -> it.copy(binding = key, min = -100f, max = 100f)
                    else -> it.copy(binding = key)
                }
            }
        }
        if (n.binding.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Num("最小", n.min, Modifier.weight(1f)) { v -> s.edit { it.copy(min = v) } }
                Num("最大", n.max, Modifier.weight(1f)) { v -> s.edit { it.copy(max = v) } }
            }
            Toggle("反向", n.reverse) { v -> s.edit { it.copy(reverse = v) } }
        }
    }
    if (kind == EffectShape.RECT || kind == EffectShape.SEGMENTS) {
        Num("圆角", n.cornerRadius, Modifier.fillMaxWidth()) { v ->
            s.edit { it.copy(cornerRadius = v.coerceIn(0f, 4096f)) }
        }
    }
    val fillable = when (kind) {
        EffectShape.RECT, EffectShape.ELLIPSE, EffectShape.ARC -> true
        EffectShape.PATH -> shape.vertices.size >= 6
        else -> false
    }
    if (fillable) {
        val label = when (kind) {
            EffectShape.PATH -> "闭合并填充"
            EffectShape.ARC -> "填充为扇形"
            else -> "填充图形"
        }
        Toggle(label, shape.filled) { value -> change { it.copy(filled = value) } }
    }
    if (kind != EffectShape.SEGMENTS && (!fillable || !shape.filled)) {
        Num("线宽", n.stroke, Modifier.fillMaxWidth()) { v ->
            s.edit { it.copy(stroke = v.coerceIn(.1f, 512f)) }
        }
    }
    Toggle("配色跟随驾驶模式", n.modeTint) { tint -> s.edit { it.copy(modeTint = tint) } }
    if (n.modeTint) {
        PaintField("强调色", n.accentColor) { c -> s.edit { it.copy(accentColor = c) } }
    } else {
        PaintField("夜间色", n.colorDark) { c -> s.edit { it.copy(colorDark = c) } }
        PaintField("日间色", n.colorLight) { c -> s.edit { it.copy(colorLight = c) } }
    }
    if (fillable && shape.filled) {
        Num("描边宽度", n.borderWidth, Modifier.fillMaxWidth()) { v ->
            s.edit { it.copy(borderWidth = v.coerceIn(0f, 64f)) }
        }
        if (n.borderWidth > 0f) {
            Num("描边不透明度", n.borderOpacity, Modifier.fillMaxWidth()) { v ->
                s.edit { it.copy(borderOpacity = v.toInt().coerceIn(0, 100)) }
            }
            PaintField("夜间描边", n.borderColorDark) { c -> s.edit { it.copy(borderColorDark = c) } }
            PaintField("日间描边", n.borderColorLight) { c -> s.edit { it.copy(borderColorLight = c) } }
        }
    }
}

/** Work on a private point list so a drag can be cancelled, and confirmation creates a single undo step. */
@Composable
private fun PointEditor(shape: ShapeStyle, close: () -> Unit, apply: (List<Float>) -> Unit) {
    val line = shape.kind == EffectShape.LINE
    var points by remember { mutableStateOf(shape.vertices) }
    var selected by remember { mutableIntStateOf(0) }
    val count = points.size / 2
    fun setPoint(x: Float, y: Float) {
        points = points.toMutableList().apply {
            this[selected * 2] = x.coerceIn(0f, 1f)
            this[selected * 2 + 1] = y.coerceIn(0f, 1f)
        }
    }
    StudioDialog(if (line) "编辑线条端点" else "编辑路径顶点", close) {
        Bar {
            val presets = if (line) {
                listOf(
                    "水平" to listOf(0f, .5f, 1f, .5f), "垂直" to listOf(.5f, 0f, .5f, 1f),
                    "上斜" to listOf(0f, 1f, 1f, 0f), "下斜" to listOf(0f, 0f, 1f, 1f),
                )
            } else {
                listOf(
                    "三角形" to listOf(0f, 1f, .5f, 0f, 1f, 1f),
                    "梯形" to listOf(0f, 1f, .2f, 0f, .8f, 0f, 1f, 1f),
                    "箭头" to listOf(0f, .35f, .6f, .35f, .6f, 0f, 1f, .5f, .6f, 1f, .6f, .65f, 0f, .65f),
                    "六边形" to listOf(.25f, 0f, .75f, 0f, 1f, .5f, .75f, 1f, .25f, 1f, 0f, .5f),
                )
            }
            for ((label, preset) in presets) {
                CompactChip(label) { selected = 0; points = preset }
            }
            CompactChip("恢复") { selected = 0; points = shape.vertices }
            if (!line) {
                CompactChip("插入顶点", enabled = count < 128) {
                    val a = selected * 2
                    val b = (a + 2) % points.size
                    points = points.toMutableList().apply {
                        val x = (this[a] + this[b]) * .5f
                        val y = (this[a + 1] + this[b + 1]) * .5f
                        add(a + 2, x)
                        add(a + 3, y)
                    }
                    selected++
                }
                CompactChip("删除顶点", enabled = count > 2) {
                    points = points.toMutableList().apply {
                        removeAt(selected * 2)
                        removeAt(selected * 2)
                    }
                    selected = selected.coerceAtMost(count - 2)
                }
            }
        }
        Text("拖动顶点，或轻触空白处移动选中的点。坐标以组件宽高的百分比表示。", color = BizColors.TextSecondary, fontSize = 14.sp)
        val colors = BizColors
        Canvas(
            Modifier.fillMaxWidth().weight(1f).background(colors.Bg)
                .pointerInput(Unit) {
                    val inset = 20.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val width = size.width - 2 * inset
                        val height = size.height - 2 * inset
                        if (width <= 0 || height <= 0) return@awaitEachGesture
                        fun move(p: Offset) = setPoint((p.x - inset) / width, (p.y - inset) / height)
                        var distance = 22.dp.toPx()
                        var nearest = -1
                        for (i in points.indices step 2) {
                            val dot = Offset(inset + points[i] * width, inset + points[i + 1] * height)
                            val d = (down.position - dot).getDistance()
                            if (d < distance) { nearest = i / 2; distance = d }
                        }
                        down.consume()
                        if (nearest >= 0) selected = nearest else move(down.position)
                        while (true) {
                            val drag = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!drag.pressed) break
                            if (drag.position != drag.previousPosition) move(drag.position)
                            drag.consume()
                        }
                    }
                }
        ) {
            val inset = 20.dp.toPx()
            val width = size.width - 2 * inset
            val height = size.height - 2 * inset
            if (height <= 0 || width <= 0) return@Canvas
            for (i in 0..10) {
                val x = inset + width * i / 10
                val y = inset + height * i / 10
                drawLine(colors.Border, Offset(x, inset), Offset(x, inset + height))
                drawLine(colors.Border, Offset(inset, y), Offset(inset + width, y))
            }
            fun dot(i: Int) = Offset(inset + points[i * 2] * width, inset + points[i * 2 + 1] * height)
            val outline = Path()
            val sizeNow = points.size / 2
            for (i in 0 until sizeNow) {
                val p = dot(i)
                if (i == 0) outline.moveTo(p.x, p.y) else outline.lineTo(p.x, p.y)
            }
            if (!line && shape.filled && sizeNow >= 3) {
                outline.close()
                drawPath(outline, colors.AccentSoft)
            }
            drawPath(outline, colors.Accent, style = Stroke(2.dp.toPx()))
            for (i in 0 until sizeNow) drawCircle(colors.TextPrimary, 5.dp.toPx(), dot(i))
            drawCircle(colors.Accent, 9.dp.toPx(), dot(selected))
            drawCircle(colors.Bg, 4.dp.toPx(), dot(selected))
        }
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action("上一点") { selected = (selected + count - 1) % count }
            Text("${selected + 1} / $count", color = BizColors.TextSecondary)
            Action("下一点") { selected = (selected + 1) % count }
            Num("X %", (points[selected * 2] * 1000).roundToInt() / 10f, Modifier.weight(1f)) { v ->
                setPoint(v / 100f, points[selected * 2 + 1])
            }
            Num("Y %", (points[selected * 2 + 1] * 1000).roundToInt() / 10f, Modifier.weight(1f)) { v ->
                setPoint(points[selected * 2], v / 100f)
            }
            Action("确定", primary = true) { apply(points) }
        }
    }
}
