package org.wulingcluster.hub.ui

import androidx.compose.runtime.*
import java.io.File
import org.wulingcluster.theme.*

/** A vehicle layout has its own widget tree. Clone it without altering other vehicles' layouts. */
internal fun ThemePackage.studioVariant(id: String): ThemePackage {
    require(id in manifest.variants) { "找不到指定车型的独立布局" }
    val source = variant(id)
    return source.copy(manifest = source.manifest.copy(modelId = id))
}

internal val ThemeWidget.supportsWallpaper: Boolean
    get() = (type == WidgetType.BACKGROUND && effects == null && visual.isEmpty()) || component == ClusterComponent.NAV_BACKDROP

internal val wallpaperConditions = buildMap {
    put("default", "默认壁纸")
    put("day", "白天")
    put("night", "夜间")
    val states = mapOf(
        "parked" to "驻车", "driving" to "行驶", "charging" to "充电", "navigation" to "导航", "cruise" to "高德巡航",
        "eco" to "经济", "eco_plus" to "经济+", "normal" to "标准", "sport" to "运动",
    )
    putAll(states)
    for ((key, label) in states) {
        put("$key+day", "$label · 白天")
        put("$key+night", "$label · 夜间")
    }
}

// A parked car can also be charging, and driving applies to every drive mode.
// Keep existing manual ordering when inserting a scene. Only an explicit reset reorders old rules.
private val priority = listOf("charging", "navigation", "cruise", "parked", "eco", "eco_plus", "normal", "sport",
    "driving", "day", "night", "default")
private fun WallpaperRule.rank() = priority.indexOf(whenKey.substringBefore('+')) * 2 +
    if ('+' in whenKey) 0 else 1

private fun MutableList<WallpaperRule>.putScene(rule: WallpaperRule) {
    val same = indexOfFirst { it.whenKey == rule.whenKey }
    if (same >= 0) this[same] = rule else {
        val before = indexOfFirst { it.rank() > rule.rank() }
        add(if (before < 0) size else before, rule)
    }
}

internal fun ThemeWidget.wallpaperForEditing(): Wallpaper {
    wallpaper?.takeIf { it.rules.isNotEmpty() }?.let { return it }
    // Existing backgrounds use the other photo when only one has been set.
    // Before the wallpaper editor, unknown fit names followed the image renderer's fit branch.
    fun photo(path: String) = WallpaperStyle(asset = path, fit = when (imageFit) {
        "stretch", "crop" -> imageFit
        else -> "fit"
    })
    if (assetDark.isNotEmpty() && assetLight.isNotEmpty() && assetDark != assetLight) {
        return Wallpaper(listOf(WallpaperRule("night", photo(assetDark)), WallpaperRule("day", photo(assetLight))))
    }
    val source = assetDark.ifEmpty { assetLight }
    val shared = if (source.isNotEmpty()) photo(source) else WallpaperStyle(kind = "solid")
    return Wallpaper(listOf(WallpaperRule(style = shared)))
}

internal val wallpaperPresets = listOf("原图", "轻度压暗", "仪表推荐", "深色沉浸", "磨砂玻璃", "黑白质感", "冷色科技", "暖色氛围")

/** Effects can be reset without rewriting the original source or the selected crop/clip. */
internal fun WallpaperStyle.preset(index: Int): WallpaperStyle {
    val plain = copy(
        dim = 0, brightness = 0, contrast = 0, saturation = 0, temperature = 0, hue = 0,
        blur = 0, opacity = 100, vignette = 0, overlay = "#000000", overlayOpacity = 0,
        shade = "none", shadeAmount = 0,
    )
    return when (index) {
        1 -> plain.copy(dim = 20)
        2 -> plain.copy(dim = 40, saturation = -12)
        3 -> plain.copy(dim = 60, vignette = 36)
        4 -> plain.copy(dim = 28, blur = 12)
        5 -> plain.copy(saturation = -100, contrast = 24)
        6 -> plain.copy(temperature = -28, shade = "bottom", shadeAmount = 52)
        7 -> plain.copy(temperature = 24, overlay = "#F2A255", overlayOpacity = 12)
        else -> plain
    }
}

internal fun WallpaperStyle.resetCrop() = copy(
    fit = "crop", zoom = 1f, offsetX = 0f, offsetY = 0f, rotation = 0, flipX = false, flipY = false,
)

/** Keep changes local while the editor is open. A completed session is a single Studio undo step. */
internal class WallpaperDraft(initial: Wallpaper, dark: Boolean, preserveBackdrop: Boolean = false) {
    // The starter swatch is only a convenient source for new rules. It must never replace
    // an untouched original gradient, dynamic album background or official backdrop.
    private val starter = if (preserveBackdrop) initial.rules.singleOrNull() else null
    val previewOriginal get() = wall.rules[index] === starter

    fun result(): Wallpaper? {
        val selected = wall.rules.filterNot { it === starter }
        return if (selected.isEmpty()) null else wall.copy(rules = selected)
    }

    // An explicit solid fill may have the same values as the placeholder. It is still an edit.
    private data class Step(val value: Wallpaper, val key: String, val item: Int = 0, val placeholder: Boolean)
    private val undo = mutableStateListOf<Step>()
    private val redo = mutableStateListOf<Step>()
    private var gesture: Step? = null
    private val firstKey = if (dark) "night" else "day"
    private val start =
        Step(initial, initial.rules.firstOrNull { it.whenKey == firstKey }?.whenKey ?: initial.rules.first().whenKey,
            placeholder = starter != null)
    private var step by mutableStateOf(start)
    val changed get() = step.value != start.value || step.placeholder != start.placeholder
    val wall get() = step.value
    val key get() = step.key
    val index get() = wall.rules.indexOfFirst { it.whenKey == key }
    val rule get() = wall.rules[index]
    val item get() = step.item
    val style get() = rule.styles[item]
    fun configured(scene: String) = wall.rules.firstOrNull { it.whenKey == scene && it !== starter }
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun select(key: String) {
        finish()
        if (wall.rules.any { it.whenKey == key }) step = step.copy(key = key, item = 0)
    }

    fun selectItem(position: Int) {
        finish()
        if (position in rule.styles.indices) step = step.copy(item = position)
    }

    private fun record(before: Step) {
        if (before.value == wall && before.placeholder == step.placeholder) return
        if (undo.size >= 60) undo.removeAt(0)
        undo += before
        redo.clear()
    }

    private fun update(value: Wallpaper, key: String = this.key, item: Int = if (key == this.key) this.item else 0) {
        val before = step
        step = Step(value, key, item, value.rules.any { it === starter })
        if (gesture == null) record(before)
    }

    fun finish() {
        gesture?.let { record(it) }
        gesture = null
    }

    fun history(back: Boolean) {
        finish()
        val src = if (back) undo else redo
        if (src.isEmpty()) return
        (if (back) redo else undo).add(step)
        step = src.removeAt(src.lastIndex)
    }

    fun set(next: WallpaperStyle, dragging: Boolean = false) {
        if (dragging) {
            if (gesture == null) gesture = step
        } else finish()
        val items = rule.styles.toMutableList()
        items[item] = next
        replaceItems(items, item)
    }

    private fun replaceItems(items: List<WallpaperStyle>, target: Int) {
        val list = wall.rules.toMutableList()
        list[index] = rule.copy(style = items.first(), additionalStyles = items.drop(1))
        update(wall.copy(rules = list), item = target)
    }

    fun assign(assignments: Map<String, List<WallpaperStyle>>) {
        if (assignments.isEmpty()) return
        finish()
        val list = wall.rules.toMutableList()
        for ((scene, items) in assignments) {
            require(items.size in 1..WallpaperRule.MAX_ITEMS)
            val old = configured(scene)
            val next = items.map { media ->
                // Re-selecting an existing file preserves its crop and video trim in this scene.
                if (old == null || old.styles.any { it === media }) media
                else old.styles.firstOrNull { media.asset.isNotEmpty() && it.asset == media.asset } ?: media
            }
            list.putScene(WallpaperRule(scene, next.first(), next.drop(1), old?.intervalSeconds ?: 10))
        }
        update(wall.copy(rules = list), assignments.keys.first(), 0)
    }

    fun interval(seconds: Int) {
        finish()
        val list = wall.rules.toMutableList()
        list[index] = rule.copy(intervalSeconds = seconds)
        update(wall.copy(rules = list))
    }

    fun moveItem(offset: Int) {
        finish()
        val target = item + offset
        if (target !in rule.styles.indices) return
        val items = rule.styles.toMutableList()
        items.add(target, items.removeAt(item))
        replaceItems(items, target)
    }

    fun removeItem() {
        finish()
        if (rule.styles.size <= 1) return
        val items = rule.styles.toMutableList()
        items.removeAt(item)
        replaceItems(items, minOf(item, items.lastIndex))
    }

    fun automaticOrder() {
        finish()
        update(wall.copy(rules = wall.rules.sortedBy { it.rank() }))
    }

    fun decorations(enabled: Boolean) = update(wall.copy(decorations = enabled))

    fun add(newKey: String) {
        if (wall.rules.any { it.whenKey == newKey }) select(newKey)
        else {
            finish()
            val list = wall.rules.toMutableList()
            list.putScene(rule.copy(whenKey = newKey))
            update(wall.copy(rules = list), newKey, 0)
        }
    }

    fun shareAcrossDayAndNight() {
        val shared = rule.copy(whenKey = "default")
        val specific = wall.rules.filterNot { it.whenKey in setOf("day", "night", "default") }
        update(wall.copy(rules = specific + shared), "default", 0)
    }

    fun remove() {
        val next = wall.rules.filterNot { it.whenKey == key }
        if (next.isEmpty()) return
        update(wall.copy(rules = next), next.first().whenKey)
    }

    fun move(delta: Int) {
        val target = index + delta
        if (key == "default" || target !in wall.rules.indices || wall.rules[target].whenKey == "default") return
        val list = wall.rules.toMutableList()
        list.add(target, list.removeAt(index))
        update(wall.copy(rules = list))
    }
}

/** Only track new, private UUID files returned by the repository, never existing library assets. */
internal class WallpaperImports(private val root: File) {
    private val pending = mutableSetOf<String>()
    private var closed = false

    @Synchronized fun added(path: String): String {
        if (closed) discard(path) else pending.add(path)
        return path
    }

    @Synchronized fun keep(wall: Wallpaper?) {
        for (style in wall?.rules.orEmpty().flatMap { it.styles }) {
            pending.remove(style.asset)
            pending.remove(style.poster)
        }
    }

    /** A cancelled batch has its own files until the editor accepts the result. */
    @Synchronized fun transferTo(editor: WallpaperImports) {
        pending.forEach { editor.added(it) }
        pending.clear()
    }

    @Synchronized fun close() {
        closed = true
        pending.forEach(::discard)
        pending.clear()
    }

    private fun discard(path: String) {
        if (path.matches(Regex("""(?:assets/custom|videos)/[0-9a-f-]{36}\.(?:jpg|png|webp|mp4)"""))) {
            runCatching { File(root, path).delete() }
        }
    }
}
