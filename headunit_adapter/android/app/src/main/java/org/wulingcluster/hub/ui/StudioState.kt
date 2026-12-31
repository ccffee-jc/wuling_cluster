package org.wulingcluster.hub.ui

import androidx.compose.runtime.*
import java.util.UUID
import kotlin.math.*
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.*

internal val typeLabels =
    mapOf(
        WidgetType.GROUP to "空节点 / 分组",
        WidgetType.TEXT to "文字",
        WidgetType.IMAGE to "图片",
        WidgetType.BACKGROUND to "背景",
        WidgetType.PROGRESS_BAR to "进度条",
        WidgetType.ARC_GAUGE to "弧形表",
        WidgetType.LAMP to "指示灯",
        WidgetType.PAGE_CARD to "分页卡片",
        WidgetType.VIDEO_SLOT to "视频槽",
    )

internal fun component(type: WidgetType, width: Int, height: Int): ThemeWidget {
    val w =
        ThemeWidget(UUID.randomUUID().toString(), typeLabels.getValue(type), type, 0, 0, 200, 96)
    val draw =
        when (type) {
            WidgetType.TEXT -> w.copy(format = "新文字", fontSize = 36f, height = 60)
            WidgetType.BACKGROUND ->
                w.copy(
                    width = width,
                    height = height,
                    zIndex = -100,
                    colorDark = "#0E1926",
                    colorLight = "#EFF5FB",
                )
            WidgetType.LAMP ->
                w.copy(width = 48, height = 48, lampKey = "turn_left", topSafety = true)
            WidgetType.PROGRESS_BAR -> w.copy(binding = "soc", height = 18, width = 220)
            WidgetType.ARC_GAUGE ->
                w.copy(binding = "speed_kmh", max = 180f, width = 240, height = 240)
            WidgetType.PAGE_CARD -> w.copy(width = width / 2, height = height * 4 / 5)
            WidgetType.VIDEO_SLOT ->
                w.copy(width = width / 2, height = height * 4 / 5, slotName = "center")
            else -> w
        }
    return draw.copy(x = (width - draw.width) / 2, y = (height - draw.height) / 2)
}

internal class StudioState(initial: ThemePackage, val scopeRoot: String = "") {
    var session by mutableStateOf<ComponentSession?>(null)
    var resizeMode by mutableStateOf(ComponentResize.FIT)
    var showMyComponents by mutableStateOf(false)
    val editingComponent get() = scopeRoot.isNotEmpty()

    fun openComponent(id: String) {
        if (id == scopeRoot || saving) return
        runCatching { session = ComponentSession(doc.componentScope(id), local = false) }
            .onFailure { message = it.message.orEmpty() }
    }

    var treeQuery by mutableStateOf("")
    var reveal by mutableIntStateOf(0)
        private set

    /** Show the actual children, even if their former component was folded or filtered. */
    fun revealContents(id: String) {
        if (id !in scene.nodes) return
        treeQuery = ""
        lampsOnly = false
        multiple = false
        select(id)
        folds -= setOf(id) + scene.nodes.keys.filter { scene.isChild(it, id) && it !in doc.componentRoots }
        reveal++
    }

    fun expand(id: String) {
        change(doc.expandComponent(id), setOf(id))
        if (id !in doc.componentRoots) revealContents(id)
    }

    fun combine(name: String) {
        runCatching {
            val next = doc.combineComponent(ids, UUID.randomUUID().toString(), name)
            val newId = (next.componentRoots - doc.componentRoots).single()
            change(next, setOf(newId))
            multiple = false
            folds += newId
        }.onFailure { message = it.message.orEmpty() }
    }

    fun resize(id: String, width: Int? = null, height: Int? = null) {
        val n = scene.nodes.getValue(id)
        command {
            val w = width ?: if (resizeMode == ComponentResize.FIT && height != null)
                (height * n.width.toDouble() / n.height).roundToInt().coerceAtLeast(1) else n.width
            doc.resizeComponent(id, w, height ?: n.height, resizeMode)
        }
    }

    fun canvasTarget(id: String): String {
        if (multiple) return id
        return scene.ancestors(id).firstOrNull { it.id in doc.componentRoots && it.id in folds }?.id ?: id
    }

    fun inserted(result: ThemePackage, index: Int) {
        val id = result.widgets[index].id
        multiple = false
        change(result, setOf(id))
        if (id in scene.nodes) folds = (folds + id) - scene.ancestors(id).map { it.id }.toSet()
        if (drawer.isNotEmpty()) drawer = "props"
    }

    private data class Step(val pkg: ThemePackage, val ids: Set<String>)

    private val undo = mutableStateListOf<Step>()
    private val redo = mutableStateListOf<Step>()
    var doc by mutableStateOf(initial)
        private set

    var ids by
        mutableStateOf(
            setOfNotNull(
                scopeRoot.takeIf { it.isNotBlank() } ?: initial.widgets.firstOrNull { !it.locked && it.component == ClusterComponent.NAV_LEFT_WING }?.id
                    ?: initial.widgets.firstOrNull {
                        !it.locked && it.binding == "speed_kmh" && it.type == WidgetType.TEXT
                    }?.id
                    ?: initial.widgets.firstOrNull { !it.locked && it.type != WidgetType.VIDEO_SLOT }?.id
            )
        )
    var multiple by mutableStateOf(false)
    var folds by mutableStateOf(initial.componentRoots - scopeRoot)
    var showSlot by mutableStateOf(false)
    var showAllSlotGuides by mutableStateOf(false)
    var lampView by mutableStateOf(LampView.DIM)
    var lampsOnly by mutableStateOf(false)
    var locateLamp by mutableStateOf<String?>(null)
    var popup by mutableStateOf("")
    // A new backdrop stays local until Done. Cancelling must not create or unlock a node.
    var wallpaperTarget by mutableStateOf<ThemeWidget?>(null)
    var message by mutableStateOf("")
    var candidates by mutableStateOf(emptyList<String>())
    var snap by mutableStateOf(true)
    var grid by mutableStateOf(false)
    var ratio by mutableStateOf(false)
    var saving by mutableStateOf(false)
    var dirty by mutableStateOf(false)
    var drawer by mutableStateOf("")
    var demoGear by mutableStateOf("D")
    private var electricPreference by mutableStateOf(false)
    var electric: Boolean
        get() = vehicleModel == "EQ100" || electricPreference
        set(value) { electricPreference = value }
    var vehicleModel by mutableStateOf(initial.manifest.modelId.takeIf { it in ComponentSamples.models } ?: "F510S")
    var navPreview by mutableStateOf(NavigationPreview.NAVIGATION)
    var previewMusic by mutableStateOf(true)
    var musicDemo by mutableStateOf(StudioMusicSample())
    val sampleMusic get() = if (previewMusic) musicDemo else null
    var showMusicControls by mutableStateOf(false)
    var previewBay by mutableStateOf<L31SubPanelMode?>(null)
    var driving by mutableStateOf("N")
    var scenario by mutableIntStateOf(0)
    var assistPreview by mutableStateOf(AssistPreview())
    var bodyWord by mutableIntStateOf(0)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
    var dark by mutableStateOf(true)
    var page by mutableIntStateOf(0)
    var sample by mutableIntStateOf(0)
    var speed by mutableIntStateOf(86)
    var lamps by mutableStateOf(emptyList<String>())
    val preview
        get() =
            ComponentSamples.vehicle(StandardVehicleState(
                themeDark = dark,
                curPage = page,
                speedKmh = speed,
                gear = demoGear,
                powertrain = if (electric) "EV" else "PHEV",
                powerPct = if (sample == 2) -32 else 24,
                powerKw = if (sample == 2) -15 else 18,
                soc = if (sample == 3) 9 else 73,
                fuelBars = if (electric) 0 else 43,
                fuelRangeKm = if (electric) 0 else 315,
                evRangeKm = if (electric) 318 else 86,
                hevOdoKm = if (electric) 0L else 12_600L,
                tripKm = 38.6,
                odoKm = 38276,
                clockText = "09:21",
                activeLamps = lamps,
            ), vehicleModel, driving, scenario, bodyWord, assistPreview)

    val current
        get() = doc.scene.nodes[ids.lastOrNull()]

    val canUndo
        get() = undo.isNotEmpty()

    val canRedo
        get() = redo.isNotEmpty()

    val scene
        get() = doc.scene

    private var start: Step? = null

    fun select(id: String) {
        ids = if (!multiple) setOf(id) else if (id in ids) ids - id else ids + id
        folds -= scene.ancestors(id).map { it.id }.toSet()
    }

    fun change(request: ThemePackage, selection: Set<String> = ids) {
        if (request == doc || saving) return
        val next = runCatching {
            val clean = request.cleanComponentMetadata()
            if (editingComponent) {
                val root = clean.widgets.singleOrNull { it.parentId.isEmpty() }
                require(root != null && root.id == scopeRoot && scopeRoot in clean.componentRoots &&
                    root.x == 0 && root.y == 0 && root.anchor == 0) { "请保留组件根节点，使用子节点编辑内容" }
                clean.copy(manifest = clean.manifest.copy(
                    width = maxOf(32, root.width), height = maxOf(32, root.height), name = root.label,
                )).also { it.scene }
            } else clean.also { it.scene }
        }.getOrElse {
            message = it.message ?: "组件编辑失败"
            return
        }
        if (start == null) {
            if (undo.size >= 60) undo.removeAt(0)
            undo += Step(doc, ids)
            redo.clear()
        }
        doc = next
        ids = selection.intersect(scene.nodes.keys)
        dirty = true
    }

    fun edit(id: String = current?.id ?: "", block: (ThemeWidget) -> ThemeWidget) {
        change(doc.copy(widgets = doc.widgets.map { if (it.id == id) block(it) else it }))
    }

    fun applyWallpaper(node: ThemeWidget, wallpaper: Wallpaper?): Boolean {
        if (saving || !node.supportsWallpaper) return false
        val existing = scene.nodes[node.id]
        if (existing != null && scene.ancestors(node.id).any { it.locked }) return false
        val updated = node.copy(wallpaper = wallpaper, locked = existing == null)
        val nodes = if (existing == null) doc.widgets + updated
            else doc.widgets.map { if (it.id == node.id) updated else it }
        change(doc.copy(widgets = nodes), setOf(node.id))
        if (scene.nodes[node.id] != updated) return false
        multiple = false
        select(node.id)
        return true
    }

    fun setCarSkin(id: String, skin: CarSkin) {
        edit(id) { if (it.component == ClusterComponent.CAR) it.copy(params = skin.params(it.params)) else it }
    }

    fun command(action: () -> ThemePackage) {
        runCatching { change(action()) }.onFailure { message = it.message ?: "操作失败" }
    }

    fun history(back: Boolean) {
        val stack = if (back) undo else redo
        if (stack.isEmpty() || start != null || saving) return
        val next = stack.removeAt(stack.lastIndex)
        (if (back) redo else undo).add(Step(doc, ids))
        doc = next.pkg
        ids = next.ids
        dirty = true
    }

    fun create(
        type: WidgetType, parent: String = "", replace: Boolean = false,
        kind: ClusterComponent? = null, supplied: ThemeWidget? = null,
    ) {
        val m = doc.manifest
        val p = scene.nodes[parent]
        val w = p?.width ?: m.width
        val h = p?.height ?: m.height
        val raw = supplied ?: kind?.create(UUID.randomUUID().toString(), w, h) ?: component(type, w, h)
        val base = if (p == null) raw else raw.copy(
            width = min(w, raw.width), height = min(h, raw.height),
            x = maxOf(0, (w - raw.width) / 2), y = maxOf(0, (h - raw.height) / 2),
        )
        val n = current
        if (replace && n != null) {
            edit {
                base.copy(
                    id = n.id,
                    parentId = n.parentId,
                    x = n.x,
                    y = n.y,
                    width = n.width,
                    height = n.height,
                    anchor = n.anchor,
                    zIndex = n.zIndex,
                    locked = n.locked,
                    visible = n.visible,
                    label = if (n.label == n.component?.label || n.label == typeLabels[n.type]) base.label else n.label,
                    topSafety = n.topSafety || base.topSafety,
                    pageFilter = n.pageFilter,
                    condition = n.condition,
                    opacity = n.opacity,
                )
            }
        } else {
            val item = when (parent) {
                "" -> base
                scopeRoot -> base.copy(parentId = parent)
                else -> base.copy(parentId = parent, x = 0, y = 0)
            }
            change(doc.copy(widgets = doc.widgets + item), setOf(item.id))
            folds -= parent
        }
    }

    fun speedGroup() {
        if (doc.widgets.size > 997) {
            message = "添加车速组后节点数量将超过 1000"
            return
        }
        val m = doc.manifest
        val g =
            component(WidgetType.GROUP, m.width, m.height)
                .copy(label = "车速组", parentId = scopeRoot, height = 150, y = (m.height - 150) / 2)
        // A blank dashboard is cleared to black in both modes. A car's small ground
        // shadow is also a BACKGROUND, but is not a day backdrop for the speed text.
        val hasBackdrop = scene.ordered.any { w ->
            w.visible && w.opacity > 0 && w.condition != "night" &&
                (w.type == WidgetType.BACKGROUND || w.type == WidgetType.IMAGE ||
                    w.component == ClusterComponent.NAV_BACKDROP) &&
                w.x <= 0 && w.y <= 0 && w.x + w.width >= m.width && w.y + w.height >= m.height
        }
        val text = component(WidgetType.TEXT, m.width, m.height)
        val n =
            text.copy(
                label = "车速数字",
                colorLight = if (hasBackdrop) text.colorLight else text.colorDark,
                parentId = g.id,
                binding = "speed_kmh",
                format = "%s",
                x = 0,
                y = 0,
                height = 108,
                fontSize = 90f,
                topSafety = true,
                bold = true,
            )
        val unit =
            n.copy(
                id = UUID.randomUUID().toString(),
                label = "速度单位",
                binding = "",
                format = "km/h",
                y = 108,
                height = 40,
                fontSize = 22f,
            )
        val preset = doc.copy(widgets = doc.widgets + listOf(g, n, unit))
        val scale = minOf(1f, m.width / 200f, m.height / 150f)
        if (scale < 1f) {
            val w = (200 * scale).roundToInt().coerceAtLeast(1)
            val h = (150 * scale).roundToInt().coerceAtLeast(1)
            val smaller = preset.resizeComponent(g.id, w, h, ComponentResize.STRETCH)
            change(smaller.copy(widgets = smaller.widgets.map {
                if (it.id == g.id) it.copy(x = (m.width - w) / 2, y = (m.height - h) / 2) else it
            }), setOf(g.id))
        } else change(preset, setOf(g.id))
    }

    fun group() {
        val id = UUID.randomUUID().toString()
        runCatching {
                change(doc.group(ids, id), setOf(id))
                multiple = false
            }
            .onFailure { message = it.message.orEmpty() }
    }

    fun moveOrder(delta: Int) {
        val n = current ?: return
        val siblings =
            scene.ordered.filter { it.parentId == n.parentId && it.topSafety == n.topSafety }
        val other = siblings.getOrNull(siblings.indexOfFirst { it.id == n.id } + delta) ?: return
        val list = doc.widgets.toMutableList()
        val a = list.indexOfFirst { it.id == n.id }
        val b = list.indexOfFirst { it.id == other.id }
        list[a] = list[b].copy(zIndex = n.zIndex)
        list[b] = n.copy(zIndex = other.zIndex)
        change(doc.copy(widgets = list))
    }

    fun beginDrag() {
        start = Step(doc, ids)
    }

    fun finishDrag(cancel: Boolean = false) {
        val first = start ?: return
        start = null
        val result = doc
        doc = first.pkg
        if (!cancel) change(result)
    }

    fun drag(dx: Int, dy: Int, corner: Int) {
        val source = start?.pkg ?: return
        val roots = source.scene.roots(ids)
        if (roots.isEmpty()) return
        val m = source.manifest
        val first = roots.first()
        if (roots.any { it.id == scopeRoot }) return
        if (corner >= 0 && roots.size == 1 && first.id in source.componentRoots) {
            val left = corner % 2 == 0
            val top = corner < 2
            val w = (first.width + if (left) -dx else dx).coerceIn(1, m.width)
            val h = (first.height + if (top) -dy else dy).coerceIn(1, m.height)
            command {
                val resized = source.resizeComponent(first.id, w, h, resizeMode)
                val root = resized.scene.nodes.getValue(first.id)
                val placed = source.scene.place(root,
                    first.x + if (left) first.width - root.width else 0,
                    first.y + if (top) first.height - root.height else 0)
                resized.copy(widgets = resized.widgets.map { if (it.id == first.id) placed else it })
            }
            return
        }
        fun corr(position: Int, size: Int, extent: Int, horizontal: Boolean): Int {
            if (!snap) return 0
            val guides = mutableListOf(0, extent / 2, extent)
            for (n in source.scene.ordered) {
                if (n.id in ids || n.parentId != first.parentId || !n.visible) continue
                val p = if (horizontal) n.x else n.y
                val s = if (horizontal) n.width else n.height
                guides.addAll(listOf(p, p + s / 2, p + s))
            }
            return guides
                .flatMap { listOf(it - position, it - position - size / 2, it - position - size) }
                .minByOrNull { abs(it) }
                ?.takeIf { abs(it) <= 4 } ?: 0
        }
        val sx = dx + corr(first.x + dx, first.width, m.width, true)
        val sy = dy + corr(first.y + dy, first.height, m.height, false)
        val changed =
            roots.associate { w ->
                val n = source.scene.nodes.getValue(w.id)
                val item =
                    if (corner < 0 || roots.size > 1) {
                        source.scene.place(
                            n,
                            (w.x + sx).coerceIn(0, max(0, m.width - w.width)),
                            (w.y + sy).coerceIn(0, max(0, m.height - w.height)),
                        )
                    } else {
                        val left = corner % 2 == 0
                        val top = corner < 2
                        val width = (w.width + if (left) -dx else dx).coerceIn(1, m.width)
                        val height =
                            if (ratio)
                                (width.toFloat() * w.height / w.width)
                                    .roundToInt()
                                    .coerceIn(1, m.height)
                            else (w.height + if (top) -dy else dy).coerceIn(1, m.height)
                        source.scene.place(
                            n.copy(width = width, height = height),
                            w.x + if (left) w.width - width else 0,
                            w.y + if (top) w.height - height else 0,
                        )
                    }
                n.id to item
            }
        change(source.copy(widgets = source.widgets.map { changed[it.id] ?: it }))
    }
}
