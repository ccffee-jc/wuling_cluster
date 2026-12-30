package org.wulingcluster.theme

import java.io.File
import java.util.UUID

/** Template contents are plain V2 nodes. No registry lookup is needed on the vehicle. */
object OfficialTemplates {
    val kinds: Set<ClusterComponent> =
        BasicTemplates.kinds + ComplexTemplates.kinds + SpecialTemplates.kinds + GaugeTemplates.kinds

    fun canConvert(n: ThemeWidget): Boolean =
        (n.component in kinds || n.component == ClusterComponent.CAR) &&
            (!n.visual.startsWith("native.") || n.visual == NavigationPart.FOOTER &&
                n.component in setOf(ClusterComponent.NAV_TRIP, ClusterComponent.NAV_SERVICE)) &&
            n.effects == null && n.wallpaper == null

    fun create(kind: ClusterComponent): ThemePackage {
        val children = when (kind) {
            in BasicTemplates.kinds -> BasicTemplates.children(kind)
            in ComplexTemplates.kinds -> ComplexTemplates.children(kind)
            in GaugeTemplates.kinds -> GaugeTemplates.children(kind)
            else -> SpecialTemplates.children(kind)
        }
        return template(kind, children)
    }

    private fun template(
        kind: ClusterComponent, children: List<ThemeWidget>,
        width: Int = kind.width, height: Int = kind.height,
    ): ThemePackage {
        val frame = kind.create("frame", kind.width, kind.height)
        val root = ThemeWidget("template_root", kind.label, WidgetType.GROUP, 0, 0,
            width, height, zIndex = frame.zIndex, topSafety = frame.topSafety)
        val items = children.map {
            it.copy(parentId = it.parentId.ifEmpty { root.id }, zIndex = frame.zIndex + it.zIndex)
        }
        return ThemePackage(
            ThemeManifest("template_" + kind.name.lowercase(), kind.label, modelId = "MULTI_XG10",
                // A cropped widget can be larger than its host canvas. Clamp only the
                // temporary manifest, retaining the original coordinates on the group.
                width = width.coerceIn(32, 4096), height = height.coerceIn(32, 2160)),
            listOf(root) + items, componentRoots = setOf(root.id),
        )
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
                    template(kind, parts.first, node.width, node.height)
                }
                in BasicTemplates.kinds -> template(kind, BasicTemplates.children(kind, node))
                in GaugeTemplates.kinds -> template(kind, GaugeTemplates.children(kind, node))
                else -> create(kind)
            }
            return Preview(replace(doc, node, template), created)
        } catch (failure: Throwable) {
            created?.deleteRecursively()
            throw failure
        }
    }

    /** Replacement is one undoable operation. Keep existing children, inherited rules and stack position. */
    private fun replace(doc: ThemePackage, node: ThemeWidget, template: ThemePackage): ThemePackage {
        val id = node.id
        val frame = template.widgets.first()
        val resized = template.resizeComponent(frame.id, node.width, node.height, ComponentResize.STRETCH)
        val ids = resized.widgets.associate { it.id to if (it.id == frame.id) id else UUID.randomUUID().toString() }
        val group = resized.widgets.first().copy(
            id = id, parentId = node.parentId, label = node.label, anchor = node.anchor,
            x = node.x, y = node.y, zIndex = node.zIndex, topSafety = node.topSafety,
            visible = node.visible, condition = node.condition, pageFilter = node.pageFilter, opacity = node.opacity,
        )
        val children = resized.widgets.drop(1).map { child ->
            child.copy(
                id = ids.getValue(child.id), parentId = ids.getValue(child.parentId),
                zIndex = node.zIndex + child.zIndex - frame.zIndex,
                params = if (node.params.isNotBlank() && child.component in listOf(ClusterComponent.ASSIST_ROAD,
                    ClusterComponent.NAV_LANES) && !child.visual.endsWith(".messages")) node.params else child.params,
            )
        }
        return doc.copy(
            widgets = doc.widgets.flatMap { if (it.id == id) listOf(group) + children else listOf(it) },
            componentRoots = doc.componentRoots + id,
            componentDesign = doc.componentDesign + resized.componentDesign.mapKeys { ids.getValue(it.key) },
        ).also { it.scene }
    }
}
