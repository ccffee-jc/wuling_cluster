package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

internal data class ImageInfo(val width: Int, val height: Int, val opaque: Boolean)

internal enum class Skip(val reason: String) {
    HIDDEN("节点或父级永久隐藏"),
    EMPTY("静态文本为空"),
    OUTSIDE("绘制范围完全在画布外"),
    IMPOSSIBLE("父子显示条件互相冲突"),
}

internal class BakedNode(
    val widget: ThemeWidget,
    val area: PaintArea,
    val rules: List<VisibilityRule>,
) {
    val inputs = rules.fold(0) { mask, rule -> mask or rule.inputs }
    val dynamic =
        widget.component != null || widget.modeTint || widget.colorRole != null || widget.lampKey.isNotBlank() ||
            widget.dynamic.isNotBlank() || widget.wallpaper != null || widget.isWingLeaf ||
            widget.effects?.let { it.states.isNotEmpty() || it.motions.isNotEmpty() || it.hideDefault } == true ||
            rules.any { it.op.isNotEmpty() && it.op != "day" && it.op != "night" }
    val still =
        !dynamic &&
            widget.binding.isEmpty() &&
            when (widget.type) {
                WidgetType.BACKGROUND,
                WidgetType.IMAGE,
                WidgetType.TEXT -> true
                else -> false
            }
    val track = !dynamic && widget.type == WidgetType.ARC_GAUGE && widget.opacity == 100 &&
        widget.effects?.mirrorX != true && widget.effects?.mirrorY != true

    fun enabled(state: StandardVehicleState) =
        widget.lampVisible(state) && rules.all { it.matches(state) }

    // Include all possible values of runtime conditions when deciding which layers
    // may cross. A currently dark lamp can still cover pixels on the next frame.
    fun possible(page: Int, dark: Boolean) =
        rules.all {
            (it.page < 0 || it.page == page) &&
                (it.op != "night" || dark) &&
                (it.op != "day" || !dark)
        }
}

internal enum class Layer {
    ABSENT,
    DRAW,
    BASE,
    TRACK,
    COVERED,
}

/** Each page has one ordered recipe, not a new full-sized bitmap. */
internal class BakeLayout(val roles: ByteArray) {
    operator fun get(i: Int) = Layer.entries[roles[i].toInt()]
}

internal class BakedScene(
    val nodes: List<BakedNode>,
    val skipped: Map<String, Skip>,
    val layouts: Map<Pair<Int, Boolean>, BakeLayout>,
    val cacheHit: Boolean,
    val cache: BakeCache?,
    theme: ThemePackage,
) {
    val grid = PaintGrid(nodes, theme.manifest.width, theme.manifest.height)
    val index = SignalIndex(nodes)
    private val filteredPages =
        nodes.flatMap { it.rules }.map { it.page }.filter { it >= 0 }.toSet()

    fun layout(page: Int, dark: Boolean): BakeLayout {
        val key = if (page in filteredPages) page else -1
        return layouts[key to dark] ?: ThemeCompiler.layout(nodes, key, dark, emptyMap())
    }
}

internal fun ThemeWidget.asset(dark: Boolean) =
    if (dark) assetDark.ifBlank { assetLight } else assetLight.ifBlank { assetDark }

/** Pure projection. Never modify the editable graph, identifiers or video anchors. */
internal object ThemeCompiler {
    fun compile(
        theme: ThemePackage,
        images: Map<String, ImageInfo> = emptyMap(),
        cache: BakeCache? = null,
    ): BakedScene {
        val scene = theme.renderLayout.scene
        val m = theme.manifest
        val whole = PaintArea(0, 0, m.width, m.height)
        val nodes = ArrayList<BakedNode>()
        val skipped = linkedMapOf<String, Skip>()
        for (w in scene.ordered) {
            if (w.type == WidgetType.GROUP || w.type == WidgetType.VIDEO_SLOT) continue
            val rules = scene.rulesFor(w.id).filter { it.op.isNotEmpty() || it.page >= 0 }
            // Legacy labels are not clipped. Their ink can only be narrowed after layout.
            val area = when {
                w.type == WidgetType.TEXT && w.overflow == "legacy" &&
                    (w.binding != "gear_strip" || w.effects != null) -> whole
                w.effects?.moves == true -> w.effectCoverage()
                else -> w.footprint(m.width)
            }
            val skip =
                when {
                    !w.visible || w.opacity == 0 -> Skip.HIDDEN
                    w.type == WidgetType.TEXT && w.binding.isEmpty() && w.format.isEmpty() &&
                        w.effects?.states?.none { !it.format.isNullOrEmpty() } != false ->
                        Skip.EMPTY
                    area.outside(m.width, m.height) -> Skip.OUTSIDE
                    impossible(w, rules) -> Skip.IMPOSSIBLE
                    else -> null
                }
            if (skip != null) skipped[w.id] = skip else nodes.add(BakedNode(w, area, rules))
        }
        // Bound eager work on a malformed draft with many different page numbers.
        val pages =
            nodes
                .flatMap { it.rules }
                .map { it.page }
                .filter { it >= 0 }
                .distinct()
                .sorted()
                .take(16) + -1
        val keys = pages.flatMap { listOf(it to false, it to true) }
        val hit = cache?.read(keys, nodes)
        val layouts =
            hit
                ?: keys
                    .associateWith { (page, dark) -> layout(nodes, page, dark, images) }
                    .also { cache?.write(it) }
        return BakedScene(nodes, skipped, layouts, hit != null, cache, theme)
    }

    private fun impossible(w: ThemeWidget, rules: List<VisibilityRule>): Boolean {
        if (rules.isEmpty()) return false
        if (rules.map { it.page }.filter { it >= 0 }.distinct().size > 1) return true
        for (a in rules) {
            if (
                a.op == "off" &&
                    a.arg == w.lampKey &&
                    w.lampKey.isNotBlank() &&
                    w.lampKey !in listOf("ALL_STRIP", "turn_left", "turn_right") &&
                    (w.type == WidgetType.LAMP || w.type == WidgetType.IMAGE)
            )
                return true
            for (b in rules) {
                if (
                    a.op == "night" && b.op == "day" ||
                        a.op == "on" && b.op == "off" && a.arg == b.arg ||
                        (a.op == "gear" || a.op == "powertrain") &&
                            a.op == b.op &&
                            a.arg != b.arg ||
                        a.op == "gt" &&
                            b.op == "lt" &&
                            a.key == b.key &&
                            a.threshold != null &&
                            b.threshold != null &&
                            a.threshold >= b.threshold
                )
                    return true
            }
        }
        return false
    }

    private fun covers(w: ThemeWidget, dark: Boolean, images: Map<String, ImageInfo>): Boolean {
        if (w.opacity != 100 || w.visual == OriginalCarParts.SHADOW || w.visual == OriginalCarParts.PART) return false
        // 实时派生内容的透明度/色彩随封面变化，不能当作静态不透明遮挡层裁剪下方节点。
        if (w.dynamic.isNotBlank() || w.wallpaper != null || w.effects != null) return false
        val path = w.asset(dark)
        if (w.type == WidgetType.BACKGROUND && path.isBlank()) return true
        return (w.type == WidgetType.IMAGE || w.type == WidgetType.BACKGROUND) &&
            w.imageFit == "stretch" &&
            images[path]?.opaque == true
    }

    fun layout(
        nodes: List<BakedNode>,
        page: Int,
        dark: Boolean,
        images: Map<String, ImageInfo>,
    ): BakeLayout {
        val roles = ByteArray(nodes.size)
        val opaque = ArrayList<PaintArea>()
        for (i in nodes.indices.reversed()) {
            val n = nodes[i]
            if (!n.possible(page, dark)) continue
            roles[i] = Layer.DRAW.ordinal.toByte()
            // Never prune a safety, signal-bound or conditional node by occlusion.
            if (!n.still || n.widget.topSafety) continue
            if (opaque.any { it.contains(n.area) }) {
                roles[i] = Layer.COVERED.ordinal.toByte()
            } else if (covers(n.widget, dark, images)) opaque.add(n.area)
        }
        val blockers = ArrayList<PaintArea>()
        for (i in nodes.indices) {
            val n = nodes[i]
            if (roles[i].toInt() != Layer.DRAW.ordinal || n.widget.topSafety) continue
            // A decoration can be moved down only across disjoint live pixels.
            // A blocked static node is itself a barrier for all later nodes.
            if ((n.still || n.track) && blockers.none { it.touches(n.area) }) {
                if (n.still) {
                    roles[i] = Layer.BASE.ordinal.toByte()
                    continue
                }
                roles[i] = Layer.TRACK.ordinal.toByte()
            }
            blockers.add(n.area)
        }
        return BakeLayout(roles)
    }
}
