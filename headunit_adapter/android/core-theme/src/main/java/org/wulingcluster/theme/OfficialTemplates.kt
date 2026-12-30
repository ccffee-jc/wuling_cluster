package org.wulingcluster.theme

import java.io.File
import java.util.UUID

internal val ThemeWidget.isCompactLimit: Boolean
    get() = component == ClusterComponent.NAV_LIMIT && width == height &&
        width == F510sNavWidgetLayout.LIMIT_DIAMETER.toInt()

/** The original instrument and its editable form share the same declarative V2 nodes. */
object OfficialTemplates {
    val kinds: Set<ClusterComponent> get() = ComponentAssets.kinds

    /** Additional catalogue layouts use drawing nodes only, without an instrument ID. */
    fun bundled(cacheDir: File): List<ThemePackage> = ComponentAssets.bundled(cacheDir)
    fun groupOf(template: ThemePackage) = ComponentAssets.groupOf(template)

    fun canConvert(n: ThemeWidget): Boolean =
        (n.component in kinds || n.component == ClusterComponent.CAR) &&
            (!n.visual.startsWith("native.") || n.visual == NavigationPart.FOOTER &&
                n.component in setOf(ClusterComponent.NAV_TRIP, ClusterComponent.NAV_SERVICE)) &&
            n.effects == null && n.wallpaper == null

    /** Native drawing leaves are terminals. The two footer variants are composite layouts. */
    internal fun isStatic(node: ThemeWidget): Boolean {
        val kind = node.component ?: return false
        return kind != ClusterComponent.CAR && canConvert(node) &&
            (!kind.isMeter || node.binding in Signals.numericKeys && node.min < node.max)
    }

    // The asset owns the full layout. A personalised instrument can override its
    // inputs and scale; it never replaces the template with a second drawing recipe.
    fun create(kind: ClusterComponent): ThemePackage = ComponentAssets.layout(kind).doc.copy()

    private fun definition(source: ThemeWidget): ThemePackage {
        val kind = requireNotNull(source.component)
        val layout = ComponentAssets.layout(kind, BasicTemplates.variant(source))
        val root = layout.root
        if (kind in RoadTemplates.kinds) {
            if (source.width == root.width && source.height == root.height) return layout.doc
            return layout.withChildren(RoadTemplates.children(kind, source.width, source.height),
                source.width, source.height)
        }
        val base = kind.create("frame", kind.width, kind.height)
        val changes = when {
            kind in GaugeTemplates.kinds && GaugeTemplates.custom(source, base) ->
                GaugeTemplates.children(kind, source)
            ComponentAssets.accents(kind).isNotEmpty() &&
                (source.accentColor != base.accentColor || source.modeTint != base.modeTint) ->
                BasicTemplates.children(kind, source)
            else -> return layout.doc
        }
        return layout.withChildren(changes, root.width, root.height)
    }

    // A vehicle is materialised at its precise current size and owns a new set of
    // referenced PNGs. Its root is also used for an author-supplied custom skin.
    private fun carLayout(node: ThemeWidget, parts: List<ThemeWidget>): ThemePackage {
        val kind = ClusterComponent.CAR
        val root = ThemeWidget("template_root", kind.label, WidgetType.GROUP, 0, 0, node.width, node.height,
            zIndex = node.zIndex)
        val doc = ThemePackage(ThemeManifest("template_car", kind.label, modelId = "MULTI_XG10"),
            listOf(root), componentRoots = setOf(root.id))
        return ComponentAssets.Layout(doc).withChildren(parts, node.width, node.height)
    }

    /** A preview owns only the new files it created. The existing theme is never staged or removed. */
    class Preview internal constructor(val layout: ThemePackage, private val created: File?) : java.io.Closeable {
        @Volatile private var kept = false
        fun keep() { kept = true }
        override fun close() { if (!kept) created?.deleteRecursively() }
    }

    fun convert(doc: ThemePackage, id: String, model: String): ThemePackage =
        prepare(doc, id, model).use { it.keep(); it.layout }

    fun prepare(doc: ThemePackage, id: String, model: String): Preview {
        val node = doc.scene.nodes.getValue(id)
        require(canConvert(node) && !doc.scene.world.getValue(id).locked) { "请选择可以转换的未锁定原生组件" }
        val kind = requireNotNull(node.component)
        var created: File? = null
        try {
            val template = when (kind) {
                ClusterComponent.CAR -> {
                    val parts = CarComponentTemplate.prepare(File(doc.rootDirPath), node, model)
                    created = parts.second
                    carLayout(node, parts.first)
                }
                else -> definition(node)
            }
            return Preview(replace(doc, node, template), created)
        } catch (failure: Throwable) {
            created?.deleteRecursively()
            throw failure
        }
    }

    private class Placement(val widgets: List<ThemeWidget>, val design: Map<String, ComponentDesign>)

    private fun place(node: ThemeWidget, template: ThemePackage, newId: () -> String): Placement {
        val id = node.id
        val frame = template.widgets.first()
        val resized = template.resizeComponent(frame.id, node.width, node.height, ComponentResize.STRETCH)
        val ids = resized.widgets.associate { it.id to if (it.id == frame.id) id else newId() }
        val group = resized.widgets.first().copy(
            id = id, parentId = node.parentId, label = node.label, anchor = node.anchor,
            x = node.x, y = node.y, zIndex = node.zIndex, topSafety = node.topSafety,
            locked = node.locked, visible = node.visible, condition = node.condition,
            pageFilter = node.pageFilter, opacity = node.opacity,
        )
        val children = resized.widgets.drop(1).map { child ->
            child.copy(
                id = ids.getValue(child.id), parentId = ids.getValue(child.parentId),
                zIndex = node.zIndex + child.zIndex - frame.zIndex,
                params = if (node.params.isNotBlank() && child.component in listOf(ClusterComponent.ASSIST_ROAD,
                    ClusterComponent.NAV_LANES) && !child.visual.endsWith(".messages")) node.params else child.params,
            )
        }
        return Placement(listOf(group) + children, resized.componentDesign.mapKeys { ids.getValue(it.key) })
    }

    /** One undoable edit. Nested components remain independently selectable for further edits. */
    private fun replace(doc: ThemePackage, node: ThemeWidget, template: ThemePackage): ThemePackage {
        val placed = place(node, template) { UUID.randomUUID().toString() }
        return doc.copy(
            widgets = doc.widgets.flatMap { if (it.id == node.id) placed.widgets else listOf(it) },
            componentRoots = doc.componentRoots + node.id,
            componentDesign = doc.componentDesign + placed.design,
        ).also { it.scene }
    }

    /**
     * Read-only rendering projection. Expand the same nodes as an edit, including nested
     * instruments such as the limit sign in NAVIGATION. Leave the source tree and its IDs
     * intact for selection, undo, saving and sharing. A locked widget still renders.
     */
    internal fun renderLayout(doc: ThemePackage): ThemePackage {
        if (doc.widgets.none(::isStatic)) return doc
        val scene = doc.scene
        val out = ArrayList<ThemeWidget>(doc.widgets.size)
        var remaining = 1000 - doc.widgets.size
        var serial = 0
        fun newId(): String {
            // Deterministic across reloads and short even for a 256-character source ID.
            var id: String
            do { id = "render_${serial++}" } while (id in scene.nodes)
            return id
        }
        fun emit(node: ThemeWidget, depth: Int) {
            if (remaining == 0 || depth >= 32) {
                out.add(node)
                return
            }
            val layout = definition(node)
            val extra = layout.widgets.size - 1
            // Reserve every sibling before recursing. Near the file limits, fall back
            // to the original instrument as a whole, never a partial or truncated group.
            if (extra > remaining || layout.widgets.any { depth + layout.scene.ancestors(it.id).size > 32 }) {
                out.add(node)
                return
            }
            remaining -= extra
            val widgets = place(node, layout, ::newId).widgets
            out.add(widgets.first())
            for (i in 1 until widgets.size) {
                val child = widgets[i]
                if (isStatic(child)) emit(child, depth + layout.scene.ancestors(layout.widgets[i].id).size)
                else out.add(child)
            }
        }
        for (node in doc.widgets) {
            if (isStatic(node)) emit(node, 1 + scene.ancestors(node.id).size) else out.add(node)
        }
        return if (out.size == doc.widgets.size) doc else doc.copy(widgets = out)
    }
}
