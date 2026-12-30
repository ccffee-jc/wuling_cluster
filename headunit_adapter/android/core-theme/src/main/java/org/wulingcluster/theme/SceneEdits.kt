package org.wulingcluster.theme

import java.util.UUID

/** Transform in display coordinates, then return to the parent's local coordinate system. */
fun Scene.place(n: ThemeWidget, x: Int, y: Int): ThemeWidget {
    val p = world[n.parentId]
    return n.copy(
        x = x - (p?.x ?: 0) - ((p?.width ?: theme.manifest.width) - n.width) * (n.anchor % 3) / 2,
        y = y - (p?.y ?: 0) - ((p?.height ?: theme.manifest.height) - n.height) * (n.anchor / 3) / 2,
    )
}

fun Scene.roots(ids: Set<String>) =
    ordered.filter { w -> w.id in ids && !w.locked && ancestors(w.id).none { it.id in ids } }

fun ThemePackage.reparent(ids: Set<String>, parent: String): ThemePackage {
    val roots = scene.roots(ids)
    require(
        parent.isEmpty() ||
            (parent in scene.nodes &&
                !scene.world.getValue(parent).locked &&
                roots.none { it.id == parent || scene.isChild(parent, it.id) })
    ) {
        "无法移动到自身或其子树"
    }
    val moved =
        roots.associate { n ->
            val local = scene.nodes.getValue(n.id).copy(parentId = parent)
            n.id to scene.place(local, n.x, n.y)
        }
    return copy(widgets = widgets.map { moved[it.id] ?: it })
}

fun ThemePackage.group(ids: Set<String>, id: String): ThemePackage {
    val roots = scene.roots(ids)
    require(roots.isNotEmpty()) { "请选择未锁定节点" }
    val x = roots.minOf { it.x }
    val y = roots.minOf { it.y }
    val parent = roots.map { it.parentId }.distinct().singleOrNull().orEmpty()
    val group =
        ThemeWidget(
            id,
            "新分组",
            WidgetType.GROUP,
            0,
            0,
            roots.maxOf { it.x + it.width } - x,
            roots.maxOf { it.y + it.height } - y,
            parentId = parent,
            zIndex = roots.minOf { it.zIndex },
        )
    return copy(widgets = widgets + scene.place(group, x, y)).reparent(ids, id)
}

fun ThemePackage.ungroup(id: String): ThemePackage {
    val g = scene.nodes.getValue(id)
    require(g.type == WidgetType.GROUP && !scene.world.getValue(id).locked)
    val parentOpacity = scene.world[g.parentId]?.opacity ?: 100
    val result =
        widgets
            .filterNot { it.id == id }
            .map { n ->
                if (n.parentId != id) n
                else {
                    val w = scene.world.getValue(n.id)
                    // Each V2 node can have only one condition and page. Losing an
                    // ancestor rule here can expose invalid readings or hide a warning.
                    require(g.condition.isEmpty() || n.condition.isEmpty() || g.condition == n.condition) {
                        "分组和「${n.label}」均有显示条件，请先调整条件再解组"
                    }
                    require(g.pageFilter < 0 || n.pageFilter < 0 || g.pageFilter == n.pageFilter) {
                        "分组与「${n.label}」的分页不同，请先调整分页再解组"
                    }
                    val opacity = g.opacity * n.opacity / 100
                    val merged = n.copy(
                        parentId = g.parentId,
                        visible = n.visible && g.visible,
                        topSafety = n.topSafety || g.topSafety,
                        opacity = if (opacity * parentOpacity / 100 == w.opacity) opacity
                            else (w.opacity * 100 + parentOpacity - 1) / parentOpacity,
                        condition = n.condition.ifEmpty { g.condition },
                        pageFilter = if (n.pageFilter < 0) g.pageFilter else n.pageFilter,
                    )
                    scene.place(merged, w.x, w.y)
                }
            }
    return copy(widgets = result, componentRoots = componentRoots - id).cleanComponentMetadata()
}

fun Scene.subtree(ids: Set<String>): Set<String> {
    val keys = roots(ids).map { it.id }.toSet()
    return nodes.keys.filter { id -> id in keys || ancestors(id).any { it.id in keys } }.toSet()
}

fun ThemePackage.duplicate(ids: Set<String>): ThemePackage {
    val selected = scene.subtree(ids).associateWith { UUID.randomUUID().toString() }
    val copies =
        widgets
            .filter { it.id in selected }
            .map { n ->
                val slot =
                    if (n.type == WidgetType.VIDEO_SLOT)
                        n.slotName.take(119) + "_" + selected.getValue(n.id).take(8)
                    else n.slotName
                n.copy(
                    id = selected.getValue(n.id),
                    label = n.label + " 副本",
                    parentId = selected[n.parentId] ?: n.parentId,
                    slotName = slot,
                )
            }
    val roots = componentRoots.mapNotNull { selected[it] }
    val design = componentDesign.filterKeys { it in selected }.mapKeys { selected.getValue(it.key) }
    return copy(
        widgets = widgets + copies,
        componentRoots = componentRoots + roots,
        componentDesign = componentDesign + design,
    )
}

enum class AlignmentOp(val title: String) {
    LEFT("左对齐"),
    CENTER("水平居中"),
    RIGHT("右对齐"),
    TOP("顶对齐"),
    MIDDLE("垂直居中"),
    BOTTOM("底对齐"),
    SPACE_X("水平等距"),
    SPACE_Y("垂直等距"),
}

fun ThemePackage.align(ids: Set<String>, op: AlignmentOp): ThemePackage {
    val roots = scene.roots(ids)
    require(roots.isNotEmpty())
    val isX = op == AlignmentOp.SPACE_X
    val items = roots.sortedBy { if (isX) it.x else it.y }
    val l = if (roots.size == 1) 0 else roots.minOf { it.x }
    val t = if (roots.size == 1) 0 else roots.minOf { it.y }
    val r = if (roots.size == 1) manifest.width else roots.maxOf { it.x + it.width }
    val b = if (roots.size == 1) manifest.height else roots.maxOf { it.y + it.height }
    val free = if (isX) r - l - items.sumOf { it.width } else b - t - items.sumOf { it.height }
    var cursor = if (isX) l else t
    val moved = mutableMapOf<String, ThemeWidget>()
    items.forEachIndexed { index, w ->
        var x = w.x
        var y = w.y
        when (op) {
            AlignmentOp.LEFT -> x = l
            AlignmentOp.CENTER -> x = (l + r - w.width) / 2
            AlignmentOp.RIGHT -> x = r - w.width
            AlignmentOp.TOP -> y = t
            AlignmentOp.MIDDLE -> y = (t + b - w.height) / 2
            AlignmentOp.BOTTOM -> y = b - w.height
            else -> {
                require(items.size >= 3) { "等距排列至少选三个节点" }
                val v = cursor + free * index / (items.size - 1)
                if (isX) x = v else y = v
                cursor += if (isX) w.width else w.height
            }
        }
        moved[w.id] = scene.place(scene.nodes.getValue(w.id), x, y)
    }
    return copy(widgets = widgets.map { moved[it.id] ?: it })
}

/** Drop on a group to adopt it, or move to the destination sibling's stack position. */
fun ThemePackage.dropNode(id: String, target: String): ThemePackage {
    if (id == target) return this
    val a = scene.world.getValue(id)
    val b = scene.world.getValue(target)
    require(!a.locked && !b.locked) { "请先解锁节点" }
    if (b.type == WidgetType.GROUP) return reparent(setOf(id), target)
    val moved = reparent(setOf(id), b.parentId)
    require(moved.scene.world.getValue(id).topSafety == b.topSafety) { "节点位于不同的视频图层" }
    val list = moved.widgets.toMutableList()
    val to = list.indexOfFirst { it.id == target }
    val src = list.removeAt(list.indexOfFirst { it.id == id })
    list.add(to, src.copy(zIndex = b.zIndex))
    return moved.copy(widgets = list)
}
