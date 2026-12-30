package org.wulingcluster.theme

import kotlin.math.roundToInt
import org.wulingcluster.sdk.StandardVehicleState

/** Small, declarative additions to V2 drawables. No user code or asset lookup by signal. */
enum class EffectShape { RECT, ELLIPSE, LINE, PATH, TICKS, ARC, SEGMENTS }

data class ShapeStyle(
    val kind: EffectShape = EffectShape.RECT,
    val points: List<Float> = emptyList(),
    val filled: Boolean = true,
    val count: Int = 11,
    val majorEvery: Int = 5,
    val length: Float = 10f,
    val gap: Float = 3f,
)

data class StateStyle(
    val conditions: List<String> = emptyList(),
    val assetDark: String = "",
    val assetLight: String = "",
    val colorDark: String = "",
    val colorLight: String = "",
    val dx: Int = 0,
    val dy: Int = 0,
    val width: Int? = null,
    val height: Int? = null,
    val opacity: Int? = null,
    val fontSize: Float? = null,
    val hidden: Boolean = false,
    val format: String? = null,
    val blinkMs: Int = 0,
)

enum class EffectKind { ROTATE, TRANSLATE_X, TRANSLATE_Y, SCALE, OPACITY, BLINK, SCROLL }

data class WidgetMotion(
    val kind: EffectKind,
    val source: String = "",
    val inputMin: Float = 0f,
    val inputMax: Float = 100f,
    val from: Float = 0f,
    val to: Float = 100f,
    val durationMs: Int = 0,
    val smoothingMs: Int = 0,
)

private val effectColor = Regex("#(?:[a-fA-F0-9]{6}|[a-fA-F0-9]{8})")

data class WidgetShadow(
    val colorDark: String = "#80000000",
    val colorLight: String = "#60000000",
    val dx: Float = 2f,
    val dy: Float = 3f,
    val blur: Float = 4f,
)

data class WidgetEffects(
    val shape: ShapeStyle? = null,
    val states: List<StateStyle> = emptyList(),
    val motions: List<WidgetMotion> = emptyList(),
    val pivotX: Float = .5f,
    val pivotY: Float = .5f,
    val hideDefault: Boolean = false,
    val mirrorX: Boolean = false,
    val mirrorY: Boolean = false,
    val clipCorners: Boolean = false,
    val shadow: WidgetShadow? = null,
) {
    companion object {
        fun supportsShadow(w: ThemeWidget): Boolean = supports(w) && when (w.type) {
            WidgetType.IMAGE, WidgetType.TEXT -> true
            WidgetType.BACKGROUND -> w.dynamic.isEmpty() && w.effects?.shape?.kind != EffectShape.SEGMENTS
            else -> false
        }

        fun supports(w: ThemeWidget): Boolean =
            w.wallpaper == null && w.lampKey.isEmpty() && when (w.type) {
                WidgetType.BACKGROUND, WidgetType.IMAGE, WidgetType.TEXT,
                WidgetType.ARC_GAUGE, WidgetType.PROGRESS_BAR -> true
                WidgetType.INSTRUMENT -> w.component?.isMeter == true || w.component == ClusterComponent.POWER_RAIL
                else -> false
            }
    }

    val empty get() = shape == null && states.isEmpty() && motions.isEmpty() && !hideDefault &&
        !mirrorX && !mirrorY && !clipCorners && shadow == null
    val timed get() = states.any { it.blinkMs > 0 } || motions.any {
        it.kind == EffectKind.SCROLL || it.kind == EffectKind.BLINK ||
            (it.source.isEmpty() && it.durationMs > 0 && it.from != it.to)
    }
    val moves get() = motions.any {
        it.kind == EffectKind.ROTATE || it.kind == EffectKind.SCALE ||
            it.kind == EffectKind.TRANSLATE_X || it.kind == EffectKind.TRANSLATE_Y
    } || states.any { it.dx != 0 || it.dy != 0 || it.width != null || it.height != null }
    /** Keep one immutable compiled predicate per distinct condition, across all state branches. */
    private val predicates by lazy {
        states.flatMap { it.conditions }.distinct().associateWith { VisibilityRule(it) }
    }
    internal val rules by lazy { predicates.values.toList() }
    private val branches by lazy { states.map { style -> style.conditions.map(predicates::getValue) } }

    internal fun matching(s: StandardVehicleState, widget: ThemeWidget? = null): StateStyle? {
        val tests = branches
        for (i in tests.indices) {
            val items = tests[i]
            var match = true
            for (j in items.indices) {
                val matches = if (j == 0 && s.modelId == "F410S" && widget?.isDefaultBatteryAlert(states[i]) == true)
                    s.lowBattery else items[j].matches(s)
                if (!matches) {
                    match = false
                    break
                }
            }
            if (match) return states[i]
        }
        return null
    }

    val sources: Set<String> by lazy {
        buildSet {
            rules.forEach { if (it.key.isNotEmpty()) add(it.key) }
            motions.forEach { if (it.source.isNotEmpty()) add(it.source) }
        }
    }
    val imagePaths by lazy { states.flatMap { listOf(it.assetDark, it.assetLight) }.filter { it.isNotEmpty() }.distinct() }
    val guaranteesSpeed get() = !mirrorX && !mirrorY && !hideDefault && motions.isEmpty() && states.none {
        it.hidden || it.blinkMs > 0 || it.dx != 0 || it.dy != 0 || it.width != null || it.height != null ||
            it.opacity?.let { alpha -> alpha < 100 } == true ||
            it.format?.contains("%s") == false ||
            (it.colorDark.length == 9 && it.colorDark.startsWith("#00")) ||
            (it.colorLight.length == 9 && it.colorLight.startsWith("#00"))
    }

    fun mapAssets(remap: (String) -> String) = copy(states = states.map { state ->
        state.copy(
            assetDark = state.assetDark.let { if (it.isEmpty()) it else remap(it) },
            assetLight = state.assetLight.let { if (it.isEmpty()) it else remap(it) },
        )
    })

    /** Scale only design pixels. Normalized pivots, timings, ranges and angles are unchanged. */
    fun scaled(sx: Float, sy: Float): WidgetEffects {
        val k = minOf(sx, sy)
        return copy(
            shadow = shadow?.copy(
                dx = (shadow.dx * sx).coerceIn(-64f, 64f),
                dy = (shadow.dy * sy).coerceIn(-64f, 64f),
                blur = (shadow.blur * k).coerceIn(.5f, 32f),
            ),
            shape = shape?.copy(
                length = (shape.length * k).coerceIn(.1f, 2048f),
                gap = (shape.gap * k).coerceIn(0f, 1024f),
            ),
            states = states.map {
                it.copy(
                    dx = (it.dx * sx).roundToInt().coerceIn(-8192, 8192),
                    dy = (it.dy * sy).roundToInt().coerceIn(-8192, 8192),
                    width = it.width?.let { w -> (w * sx).roundToInt().coerceIn(1, 8192) },
                    height = it.height?.let { h -> (h * sy).roundToInt().coerceIn(1, 8192) },
                    fontSize = it.fontSize?.let { f -> (f * k).coerceIn(1f, 512f) },
                )
            },
            motions = motions.map {
                val factor = when (it.kind) {
                    EffectKind.TRANSLATE_X -> sx
                    EffectKind.TRANSLATE_Y -> sy
                    else -> return@map it
                }
                it.copy(from = (it.from * factor).coerceIn(-8192f, 8192f),
                    to = (it.to * factor).coerceIn(-8192f, 8192f))
            },
        )
    }

    fun validate(w: ThemeWidget) {
        require(supports(w)) { "此节点不支持状态或行为" }
        require(pivotX in 0f..1f && pivotY in 0f..1f) { "变换中心应在 0～1 之间" }
        require(!clipCorners || w.type == WidgetType.IMAGE) { "圆角裁剪仅适用于图片" }
        shadow?.let {
            require(supportsShadow(w) && shape?.kind != EffectShape.SEGMENTS) { "此节点不支持阴影" }
            require(it.dx in -64f..64f && it.dy in -64f..64f && it.blur in .5f..32f &&
                effectColor.matches(it.colorDark) && effectColor.matches(it.colorLight)) { "阴影参数无效" }
        }
        shape?.let {
            require(w.type == WidgetType.BACKGROUND && w.dynamic.isEmpty()) { "图形只能用于普通背景" }
            require(it.length in .1f..2048f && it.gap in 0f..1024f && it.count in 2..360 &&
                it.majorEvery in 1..360) { "刻度或分段参数无效" }
            require(it.points.all { v -> v in 0f..1f } && (it.points.isEmpty() || when (it.kind) {
                EffectShape.LINE -> it.points.size == 4
                EffectShape.PATH -> it.points.size in 4..256 && it.points.size % 2 == 0
                else -> false
            })) { "图形坐标须为 0～1 的坐标对" }
        }
        require(states.size <= 64) { "最多支持 64 个状态" }
        for (style in states) {
            require(style.blinkMs == 0 || style.blinkMs in 100..600_000) { "状态闪烁周期无效" }
            require(style.conditions.size <= 16 && style.conditions.distinct().size == style.conditions.size &&
                style.conditions.all { it.length in 1..256 && validThemeCondition(it) }) { "状态条件无效或重复" }
            require(style.dx in -8192..8192 && style.dy in -8192..8192 &&
                (style.width ?: 1) in 1..8192 && (style.height ?: 1) in 1..8192 &&
                (style.opacity ?: 100) in 0..100) { "状态位置、尺寸或不透明度无效" }
            if (style.fontSize != null || style.format != null)
                require(w.type == WidgetType.TEXT && (style.fontSize ?: 1f) in 1f..512f &&
                    (style.format?.length ?: 0) <= 512) { "状态文字格式或字号无效" }
            require((style.colorDark.isEmpty() || effectColor.matches(style.colorDark)) &&
                (style.colorLight.isEmpty() || effectColor.matches(style.colorLight))) { "状态颜色无效" }
        }
        if (imagePaths.isNotEmpty()) {
            require(w.type == WidgetType.IMAGE || (w.type == WidgetType.BACKGROUND && shape == null)) {
                "状态素材仅适用于图片或普通背景"
            }
            require(imagePaths.all { isThemeImage(it) && it.length <= 256 && it.split('/').none { part ->
                part.isBlank() || part.endsWith('.') || part.endsWith(' ')
            } && it.none { ch -> ch.isISOControl() || ch in "\\:*?\"<>|" } }) { "状态图片路径无效" }
        }
        require(motions.distinctBy { it.kind }.size == motions.size) { "同类行为不可重复" }
        for (m in motions) {
            val timed = m.kind == EffectKind.BLINK || m.kind == EffectKind.SCROLL
            require((m.source.isEmpty() || (!timed && m.source in Signals.numericKeys)) &&
                m.inputMin.isFinite() && m.inputMax.isFinite() && m.inputMin < m.inputMax) { "行为数值源或输入范围无效" }
            require((m.durationMs == 0 || m.durationMs in 100..600_000) &&
                m.smoothingMs in 0..60_000) { "行为周期或平滑时间无效" }
            require(m.kind != EffectKind.SCROLL || w.type == WidgetType.TEXT) { "仅文字支持滚动" }
            val range = when (m.kind) {
                EffectKind.ROTATE -> -3600f..3600f
                EffectKind.TRANSLATE_X, EffectKind.TRANSLATE_Y -> -8192f..8192f
                EffectKind.OPACITY -> 0f..100f
                EffectKind.SCALE -> .01f..16f
                else -> -Float.MAX_VALUE..Float.MAX_VALUE
            }
            require(m.from in range && m.to in range) { "行为输出范围无效" }
        }
    }
}
