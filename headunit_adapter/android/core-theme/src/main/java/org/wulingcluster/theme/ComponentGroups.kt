package org.wulingcluster.theme

import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

enum class ComponentResize { FIT, STRETCH, FRAME }

/**
 * A component is a normal group in the actual document. This editor-only record keeps
 * geometry in design pixels, so alternating large and small sizes never compounds rounding.
 * There is at most one record per node, even with nested components.
 */
data class ComponentDesign internal constructor(
    private val x: Int,
    private val y: Int,
    private val width: Int,
    private val height: Int,
    private val font: Float,
    private val stroke: Float,
    private val radius: Float,
    private val border: Float,
    private val sx: Double,
    private val sy: Double,
    private val effects: WidgetEffects?,
    private val trimX: Int = 0,
    private val trimY: Int = 0,
) {
    internal constructor(n: ThemeWidget) : this(
        n.x, n.y, n.width, n.height, n.fontSize, n.stroke, n.cornerRadius, n.borderWidth, 1.0, 1.0, n.effects,
    )

    private val styleScale get() = minOf(sx, sy)
    private val scaledWidth get() = (width * sx).roundToInt().coerceAtLeast(1)
    private val scaledHeight get() = (height * sy).roundToInt().coerceAtLeast(1)
    private val scaledFont get() = (font * styleScale).toFloat().coerceIn(1f, 512f)
    private val scaledStroke get() = (stroke * styleScale).toFloat().coerceIn(.1f, 512f)
    private val scaledRadius get() = (radius * styleScale).toFloat().coerceIn(0f, 4096f)
    private val scaledBorder get() = (border * styleScale).toFloat().coerceIn(0f, 64f)
    private val scaledEffects get() = effects?.scaled(sx.toFloat(), sy.toFloat())

    internal fun mapAssets(remap: (String) -> String): ComponentDesign =
        copy(effects = effects?.mapAssets(remap))

    // A moved group keeps its original aspect ratio. Manual edits to individual
    // children become their new design values without rebasing their siblings.
    internal fun matches(n: ThemeWidget, root: Boolean): Boolean =
        scaledWidth == n.width && scaledHeight == n.height && (root ||
            ((x * sx).roundToInt() + trimX == n.x && (y * sy).roundToInt() + trimY == n.y &&
                scaledFont == n.fontSize && scaledStroke == n.stroke &&
                scaledRadius == n.cornerRadius && scaledBorder == n.borderWidth &&
                scaledEffects == n.effects))

    internal fun delta(w: Int, h: Int, fit: Boolean): Pair<Double, Double> {
        val dx = w / (width * sx)
        return dx to if (fit) dx else h / (height * sy)
    }

    internal fun transform(
        n: ThemeWidget, dx: Double, dy: Double, oldParent: ThemeWidget?, parent: ThemeWidget?,
    ): Pair<ThemeWidget, ComponentDesign> {
        val next = copy(sx = sx * dx, sy = sy * dy, trimX = 0, trimY = 0)
        if (oldParent == null || parent == null) {
            return n.copy(width = next.scaledWidth, height = next.scaledHeight) to next
        }
        // Rounding both a half-pixel x and a half-pixel width upward would put a
        // previously flush right edge one pixel off the canvas. Leave intentional
        // overflow alone, and never feed this correction back into the design.
        fun trim(offset: Int, original: Int, room: Int, newRoom: Int, anchor: Int): Int {
            if (newRoom < 0 || original + room * anchor / 2 !in 0..room) return 0
            val left = offset + newRoom * anchor / 2
            return left.coerceIn(0, newRoom) - left
        }
        val px = (x * next.sx).roundToInt()
        val py = (y * next.sy).roundToInt()
        val tx = trim(px, n.x, oldParent.width - n.width, parent.width - next.scaledWidth, n.anchor % 3)
        val ty = trim(py, n.y, oldParent.height - n.height, parent.height - next.scaledHeight, n.anchor / 3)
        val resized = n.copy(
            x = px + tx, y = py + ty,
            width = next.scaledWidth, height = next.scaledHeight, fontSize = next.scaledFont,
            stroke = next.scaledStroke, cornerRadius = next.scaledRadius, borderWidth = next.scaledBorder,
            effects = next.scaledEffects,
        )
        return resized to if (tx == 0 && ty == 0) next else next.copy(trimX = tx, trimY = ty)
    }

    internal fun toJson(): JSONObject = JSONObject().apply {
        put("x", x).put("y", y).put("width", width).put("height", height)
        put("font", font.toDouble()).put("stroke", stroke.toDouble())
        put("radius", radius.toDouble()).put("border", border.toDouble())
        put("sx", sx).put("sy", sy)
        if (trimX != 0) put("trimX", trimX)
        if (trimY != 0) put("trimY", trimY)
        effects?.let { put("effects", it.toJson()) }
    }

    internal companion object {
        fun read(o: JSONObject): ComponentDesign = with(o) {
            ComponentDesign(
                getInt("x"), getInt("y"), getInt("width"), getInt("height"),
                getDouble("font").toFloat(), getDouble("stroke").toFloat(),
                getDouble("radius").toFloat(), getDouble("border").toFloat(),
                getDouble("sx"), getDouble("sy"), optJSONObject("effects")?.let(::parseWidgetEffects),
                optInt("trimX"), optInt("trimY"),
            ).also {
                require(it.width > 0 && it.height > 0 && it.sx > 0 && it.sy > 0)
            }
        }
    }
}

/** Drop stale markers when a subtree was removed, replaced or extracted. */
fun ThemePackage.cleanComponentMetadata(): ThemePackage {
    if (componentRoots.isEmpty() && componentDesign.isEmpty()) return this
    val roots = componentRoots.filterTo(mutableSetOf()) { scene.nodes[it]?.type == WidgetType.GROUP }
    val design = componentDesign.filterKeys { key ->
        key in roots || (key in scene.nodes && scene.ancestors(key).any { it.id in roots })
    }
    return if (roots == componentRoots && design == componentDesign) this
    else copy(componentRoots = roots, componentDesign = design)
}

internal fun ThemePackage.componentEditorJson(): JSONObject? {
    if (componentRoots.isEmpty()) return null
    val sizes = JSONObject()
    componentDesign.forEach { (id, value) -> sizes.put(id, value.toJson()) }
    return JSONObject().put("componentRoots", JSONArray(componentRoots)).put("componentDesign", sizes)
}

internal fun ThemePackage.withComponentEditor(editor: JSONObject?): ThemePackage {
    val ids = editor?.optJSONArray("componentRoots") ?: return this
    val roots = (0 until ids.length()).mapTo(mutableSetOf()) { ids.optString(it) }
    val sizes = editor.optJSONObject("componentDesign")
    val design = mutableMapOf<String, ComponentDesign>()
    if (sizes != null) for (id in sizes.keys()) {
        // Optional precision data must not make an otherwise valid layout unusable.
        runCatching { ComponentDesign.read(sizes.getJSONObject(id)) }.getOrNull()?.let { design[id] = it }
    }
    return copy(componentRoots = roots, componentDesign = design).cleanComponentMetadata()
}

/** Make a component local to this document. Sibling drawing order and inherited rules survive. */
fun ThemePackage.combineComponent(ids: Set<String>, id: String, name: String): ThemePackage {
    val title = name.trim()
    require(title.length in 1..512) { "请填写组件名称（最多 512 字）" }
    require(ids.isNotEmpty() && ids.all { it in scene.nodes }) { "请先选择节点" }
    val selected = ids.filter { key -> scene.ancestors(key).none { it.id in ids } }
    val roots = selected.map { scene.world.getValue(it) }
    require(roots.none { it.locked }) { "请先解锁要合成的节点及其上级" }
    val existing = roots.singleOrNull()
    if (existing != null && existing.type == WidgetType.GROUP && existing.id !in componentRoots) {
        return copy(
            widgets = widgets.map { if (it.id == existing.id) it.copy(label = title) else it },
            componentRoots = componentRoots + existing.id,
        )
    }
    require(id.isNotBlank() && id !in scene.nodes) { "组件标识重复或无效" }
    val bounds = scene.subtree(ids).map { scene.world.getValue(it) }
    val x = bounds.minOf { it.x }
    val y = bounds.minOf { it.y }
    val width = bounds.maxOf { it.x + it.width } - x
    val height = bounds.maxOf { it.y + it.height } - y
    val parents = roots.map { scene.ancestors(it.id) }
    val common = parents.first().takeWhile { a -> parents.all { p -> p.any { it.id == a.id } } }
    val group = ThemeWidget(
        id, title, WidgetType.GROUP, 0, 0, width, height,
        parentId = common.lastOrNull()?.id.orEmpty(), zIndex = roots.minOf { it.zIndex },
    )
    // A multi-selection can span differently filtered parents. Recreate only their
    // visibility/opacity/video context, sharing each branch across all of its children.
    val wrappers = mutableMapOf<String, ThemeWidget>()
    val moved = roots.mapIndexed { i, w ->
        var parent = id
        for (a in parents[i].drop(common.size)) {
            if (a.visible && a.opacity == 100 && !a.topSafety && a.condition.isEmpty() && a.pageFilter < 0) continue
            parent = wrappers.getOrPut(a.id) {
                ThemeWidget(
                    UUID.randomUUID().toString(), a.label, WidgetType.GROUP, 0, 0, width, height,
                    parentId = parent, visible = a.visible, opacity = a.opacity, topSafety = a.topSafety,
                    condition = a.condition, pageFilter = a.pageFilter, zIndex = a.zIndex,
                )
            }.id
        }
        w.id to scene.nodes.getValue(w.id).copy(
            parentId = parent,
            x = w.x - x - (width - w.width) * (w.anchor % 3) / 2,
            y = w.y - y - (height - w.height) * (w.anchor / 3) / 2,
        )
    }.toMap()
    return copy(
        widgets = widgets.map { moved[it.id] ?: it } + scene.place(group, x, y) + wrappers.values,
        componentRoots = componentRoots + id,
    ).also { it.scene }
}

/** Keep the ordinary GROUP so nested page/condition, opacity and video precedence still apply. */
fun ThemePackage.expandComponent(id: String): ThemePackage =
    copy(componentRoots = componentRoots - id).cleanComponentMetadata()

fun ThemePackage.resizeComponent(
    id: String, width: Int, height: Int, mode: ComponentResize,
): ThemePackage {
    val root = scene.nodes.getValue(id)
    require(root.type == WidgetType.GROUP && !scene.world.getValue(id).locked) { "请选择未锁定的组件" }
    require(width in 1..8192 && (mode == ComponentResize.FIT || height in 1..8192)) { "组件尺寸超出范围" }
    if (width == root.width && (mode == ComponentResize.FIT || height == root.height)) return this
    if (mode == ComponentResize.FRAME) {
        return copy(
            widgets = widgets.map { if (it.id == id) it.copy(width = width, height = height) else it },
            componentDesign = componentDesign - id,
        )
    }
    val sizes = componentDesign.toMutableMap()
    fun design(w: ThemeWidget) = sizes[w.id]?.takeIf { it.matches(w, w.id == id) } ?: ComponentDesign(w)
    val (dx, dy) = design(root).delta(width, height, mode == ComponentResize.FIT)
    val changed = mutableMapOf<String, ThemeWidget>()
    // Scene traverses parents before children, independent of z-order and file order.
    for (key in scene.world.keys) {
        val n = scene.nodes.getValue(key)
        if (key != id && n.parentId !in changed) continue
        val (resized, size) = design(n).transform(n, dx, dy, scene.nodes[n.parentId], changed[n.parentId])
        sizes[key] = size
        changed[key] = resized
    }
    return copy(widgets = widgets.map { changed[it.id] ?: it }, componentDesign = sizes).also { it.scene }
}
