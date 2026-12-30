package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.wulingcluster.theme.*
import org.wulingcluster.theme.EffectKind.*

private enum class MotionMode(val title: String) {
    MAPPED("数值映射"), LOOP("循环动画"), FIXED("固定变换"),
}

private val EffectKind.title get() = when (this) {
    ROTATE -> "旋转"
    TRANSLATE_X -> "横向移动"
    TRANSLATE_Y -> "纵向移动"
    SCALE -> "缩放"
    OPACITY -> "不透明度"
    BLINK -> "闪烁"
    SCROLL -> "文字滚动"
}

private val EffectKind.unit get() = when (this) {
    ROTATE -> "°"
    TRANSLATE_X, TRANSLATE_Y -> "px"
    SCALE -> "倍"
    OPACITY -> "%"
    BLINK, SCROLL -> "ms"
}

private val EffectKind.usesPivot get() = this == ROTATE || this == SCALE
private val EffectKind.timerOnly get() = this == BLINK || this == SCROLL
private val WidgetMotion.mode get() = when {
    source.isNotBlank() -> MotionMode.MAPPED
    durationMs > 0 || kind.timerOnly -> MotionMode.LOOP
    else -> MotionMode.FIXED
}

private fun newMotion(kind: EffectKind, n: ThemeWidget): WidgetMotion {
    if (kind.timerOnly) return WidgetMotion(kind, durationMs = if (kind == BLINK) 1000 else 5000)
    val source = n.binding.takeIf { it in Signals.numeric } ?: "speed_kmh"
    return WidgetMotion(
        kind, source = source, inputMin = if (source == "power_pct") -100f else 0f,
        inputMax = if (source == "speed_kmh") 180f else 100f,
        from = when (kind) {
            ROTATE -> -135f
            SCALE -> 1f
            OPACITY -> 30f
            else -> 0f
        },
        to = when (kind) {
            ROTATE -> 135f
            SCALE -> 1.5f
            else -> 100f
        },
    )
}

private fun Float.shortText() = toString().removeSuffix(".0")

private fun WidgetMotion.summary(): String {
    val start = from.shortText() + kind.unit
    val span = "$start → ${to.shortText()}${kind.unit}"
    return when (mode) {
        MotionMode.MAPPED -> "${Signals.names[source] ?: source}  ·  $span"
        MotionMode.LOOP -> {
            val period = durationMs.takeIf { it > 0 } ?: if (kind == BLINK) 1000 else 5000
            if (kind.timerOnly) "$period ms" else "$span  ·  $period ms"
        }
        MotionMode.FIXED -> "固定  ·  $start"
    }
}

@Composable
internal fun MotionInspector(
    n: ThemeWidget,
    effects: WidgetEffects,
    close: () -> Unit,
    apply: (WidgetEffects) -> Unit,
) {
    var editing by remember(n.id) { mutableStateOf<EffectKind?>(null) }
    val kind = editing
    if (kind != null) {
        MotionForm(n, effects, kind, { editing = null }) {
            apply(it)
            editing = null
        }
        return
    }
    val available = EffectKind.entries.filter { it != SCROLL || n.type == WidgetType.TEXT }
    StudioDialog("行为 · ${n.label}", close) {
        Text(
            if (n.type == WidgetType.TEXT && n.binding == "speed_kmh")
                "带动作的车速文字不能作为唯一的常显车速。请保留另一处置顶车速。"
            else "可以叠加多种行为。每种行为可设置一次，修改后可在主题编辑器中撤销。",
            color = BizColors.TextSecondary,
        )
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (item in available) {
                val motion = effects.motions.firstOrNull { it.kind == item }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(
                        if (motion == null) "＋ ${item.title}" else "${item.title}  ·  ${motion.summary()}",
                        modifier = Modifier.weight(1f), selected = motion != null,
                    ) { editing = item }
                    if (motion != null) {
                        Action("移除${item.title}") {
                            val remaining = effects.motions - motion
                            val pivot = remaining.any { it.kind.usesPivot }
                            apply(effects.copy(
                                motions = remaining,
                                pivotX = if (pivot) effects.pivotX else .5f,
                                pivotY = if (pivot) effects.pivotY else .5f,
                            ))
                        }
                    }
                }
            }
        }
    }
}

/** Keep all fields local until Save, so adjusting a mapping is one undo step. */
@Composable
private fun MotionForm(
    n: ThemeWidget,
    effects: WidgetEffects,
    kind: EffectKind,
    close: () -> Unit,
    save: (WidgetEffects) -> Unit,
) {
    val initial = remember { effects.motions.firstOrNull { it.kind == kind } ?: newMotion(kind, n) }
    var mode by remember { mutableStateOf(initial.mode) }
    var draft by remember {
        // Switching tabs preserves the other tabs' selections until the user saves.
        mutableStateOf(initial.copy(
            source = initial.source.ifEmpty { newMotion(kind, n).source },
            durationMs = initial.durationMs.takeIf { it > 0 } ?: if (kind == BLINK) 1000 else 5000,
        ))
    }
    var px by remember { mutableFloatStateOf(effects.pivotX) }
    var py by remember { mutableFloatStateOf(effects.pivotY) }
    val mapped = mode == MotionMode.MAPPED
    val fixed = mode == MotionMode.FIXED
    val motion = draft.copy(
        source = if (mapped) draft.source else "",
        durationMs = if (mode == MotionMode.LOOP) draft.durationMs else 0,
        smoothingMs = if (mapped) draft.smoothingMs else 0,
        inputMin = if (mapped) draft.inputMin else 0f,
        inputMax = if (mapped) draft.inputMax else 100f,
        to = if (fixed) draft.from else draft.to,
    )
    val motions = if (effects.motions.any { it.kind == kind }) {
        effects.motions.map { if (it.kind == kind) motion else it }
    } else effects.motions + motion
    val next = effects.copy(motions = motions, pivotX = px, pivotY = py)
    val problem = remember(n, next, mode) {
        if (mode == MotionMode.LOOP && motion.durationMs !in 100..600000) "周期应在 100 到 600000 毫秒之间"
        else runCatching { next.validate(n.copy(effects = next)) }.exceptionOrNull()?.message
    }
    StudioDialog("${kind.title} · ${n.label}", close) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!kind.timerOnly) {
                Bar {
                    MotionMode.entries.forEach { choice ->
                        CompactChip(choice.title, selected = mode == choice) { mode = choice }
                    }
                }
            }
            if (mapped) {
                val sources = remember { Signals.names.filterKeys { it in Signals.numeric } }
                Pick("数值信号", draft.source, sources) { draft = draft.copy(source = it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Num("输入最小", draft.inputMin, Modifier.weight(1f)) { draft = draft.copy(inputMin = it) }
                    Num("输入最大", draft.inputMax, Modifier.weight(1f)) { draft = draft.copy(inputMax = it) }
                }
            }
            Text(
                when (kind) {
                    ROTATE -> "正值顺时针旋转，负值逆时针旋转。范围 ±3600°。"
                    TRANSLATE_X -> "正值向右，负值向左。范围 ±8192 像素。"
                    TRANSLATE_Y -> "正值向下，负值向上。范围 ±8192 像素。"
                    SCALE -> "原始大小为 1 倍，可设 0.01 到 16 倍。"
                    OPACITY -> "0% 完全透明，100% 保留原不透明度。"
                    BLINK -> "一个周期包含亮起和熄灭两个阶段。"
                    SCROLL -> "文字超出节点宽度时横向滚动。"
                },
                fontSize = 15.sp, color = BizColors.TextSecondary,
            )
            if (!kind.timerOnly) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Num(if (fixed) "固定值 ${kind.unit}" else "起值 ${kind.unit}", draft.from, Modifier.weight(1f)) {
                        draft = draft.copy(from = it)
                    }
                    if (!fixed) Num("终值 ${kind.unit}", draft.to, Modifier.weight(1f)) { draft = draft.copy(to = it) }
                }
            }
            if (mapped) {
                Num("平滑时间 ms · 0 关闭", draft.smoothingMs, Modifier.fillMaxWidth()) {
                    draft = draft.copy(smoothingMs = it.toInt())
                }
            }
            if (mode == MotionMode.LOOP) {
                Num("循环周期 ms", draft.durationMs, Modifier.fillMaxWidth()) {
                    draft = draft.copy(durationMs = it.toInt())
                }
            }
            if (kind.usesPivot) {
                Text("旋转和缩放共用中心点。以左上角为原点，横纵范围均为 0% 到 100%。",
                    fontSize = 15.sp, color = BizColors.TextSecondary)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Num("中心 X %", px * 100, Modifier.weight(1f)) { px = it / 100 }
                    Num("中心 Y %", py * 100, Modifier.weight(1f)) { py = it / 100 }
                    Action("居中") {
                        px = .5f
                        py = .5f
                    }
                }
            }
        }
        if (problem != null) Text(problem, color = BizColors.Warn)
        Action("保存行为", Modifier.fillMaxWidth(), primary = true, enabled = problem == null) { save(next) }
    }
}
