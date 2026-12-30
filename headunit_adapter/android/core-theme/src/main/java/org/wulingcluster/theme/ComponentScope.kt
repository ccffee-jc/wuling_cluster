package org.wulingcluster.theme

/** A local window into one subtree. Asset edits use the original theme's directory.
 * The parent document stays untouched until Done, and Cancel simply closes the window. */
fun ThemePackage.componentScope(id: String): ThemePackage {
    val node = scene.nodes.getValue(id)
    require(id in componentRoots && !scene.world.getValue(id).locked) { "请先解锁组件及上级" }
    val keys = scene.subtree(setOf(id))
    val root = node.copy(x = 0, y = 0, anchor = 0, parentId = "")
    return copy(
        manifest = manifest.copy(width = maxOf(32, root.width), height = maxOf(32, root.height),
            name = root.label, variants = emptyMap()),
        widgets = listOf(root) + widgets.filter { it.id in keys && it.id != id },
        componentRoots = componentRoots.intersect(keys),
        componentDesign = componentDesign.filterKeys { it in keys },
    ).also { it.scene }
}

fun ThemePackage.applyComponentScope(scope: ThemePackage): ThemePackage {
    val root = scope.widgets.single { it.parentId.isEmpty() }
    val before = scene.nodes.getValue(root.id)
    require(root.id in componentRoots && root.id in scope.componentRoots && root.type == WidgetType.GROUP)
    val old = scene.subtree(setOf(root.id))
    val updated = root.copy(parentId = before.parentId, x = before.x, y = before.y, anchor = before.anchor)
    // Preserve the original position of every surviving slot relative to outside
    // siblings. In particular deleting an early child must not move the next one
    // below a different same-z sibling. New nodes follow the local painter order.
    val retained = old.intersect(scope.scene.nodes.keys) - root.id
    val children = scope.widgets.filter { it.id != root.id }
    val lastSlot = widgets.indexOfLast { it.id in retained }
    var next = 0
    val merged = buildList {
        for ((index, w) in widgets.withIndex()) {
            when {
                w.id == root.id -> add(updated)
                w.id !in old -> add(w)
                w.id in retained -> {
                    while (children[next].id !in retained) add(children[next++])
                    add(children[next++])
                }
            }
            if (index == lastSlot || lastSlot < 0 && w.id == root.id) {
                while (next < children.size) add(children[next++])
            }
        }
    }
    return copy(
        manifest = manifest.copy(thirdPartyNotices = scope.manifest.thirdPartyNotices),
        widgets = merged,
        componentRoots = (componentRoots - old) + scope.componentRoots,
        componentDesign = (componentDesign - old) + scope.componentDesign,
    ).cleanComponentMetadata().also { it.scene }
}
