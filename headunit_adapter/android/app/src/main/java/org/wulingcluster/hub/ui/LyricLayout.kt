package org.wulingcluster.hub.ui

import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.wulingcluster.theme.*

private const val SYNCED = "native.music.lyric"
private const val BAY_TEXT = "native.bay.text"
private const val CURRENT = "media.lyric_current"

internal val ThemeWidget.lyricOffset: Int?
    get() = if (type == WidgetType.TEXT) LyricBindings.offset(binding) else null

private val ThemeWidget.lyricPlaceholder: Boolean
    get() = type == WidgetType.TEXT && binding.isEmpty() &&
        (condition == "missing:$CURRENT" || effects?.states?.any {
            it.hidden && it.conditions == listOf("has:$CURRENT")
        } == true)

internal enum class LyricOverflow(val title: String) {
    SYNC("随本句滚动"), LOOP("循环滚动"), FIT("缩小适应"), ELLIPSIS("超出省略"),
    CLIP("裁切"), LEGACY("自然宽度")
}

internal val ThemeWidget.lyricOverflow: LyricOverflow
    get() = when {
        effects?.motions?.any { it.kind == EffectKind.SCROLL } == true ->
            if (visual == SYNCED && lyricOffset == 0) LyricOverflow.SYNC else LyricOverflow.LOOP
        overflow == "ellipsis" -> LyricOverflow.ELLIPSIS
        overflow == "clip" -> LyricOverflow.CLIP
        overflow == "legacy" -> LyricOverflow.LEGACY
        // At their original dimensions the OEM labels shorten the text to an ellipsis.
        (visual == BAY_TEXT || visual == SYNCED) && fontPath.isEmpty() &&
            paramsValue.int("lineHeight", 0) == height && paramsValue.float("textSize", 0f) == fontSize ->
            LyricOverflow.ELLIPSIS
        else -> LyricOverflow.FIT
    }

internal fun ThemeWidget.withLyricOverflow(mode: LyricOverflow): ThemeWidget {
    require(mode != LyricOverflow.SYNC || lyricOffset == 0)
    val fx = effects ?: WidgetEffects()
    val scroll = fx.motions.firstOrNull { it.kind == EffectKind.SCROLL }
    val motions = fx.motions.filterNot { it.kind == EffectKind.SCROLL }
    val moving = mode == LyricOverflow.SYNC || mode == LyricOverflow.LOOP
    val changed = if (moving) motions + (scroll ?: WidgetMotion(EffectKind.SCROLL, durationMs = 5800)) else motions
    return copy(
        overflow = if (moving) "fit" else mode.name.lowercase(),
        visual = when {
            mode == LyricOverflow.SYNC -> SYNCED
            mode == LyricOverflow.FIT && (visual == SYNCED || visual == BAY_TEXT) -> ""
            mode == LyricOverflow.LOOP && visual == SYNCED -> ""
            else -> visual
        },
        effects = fx.copy(motions = changed).takeUnless { it.empty },
    )
}

/** Only a guard matching the old line is managed by the binding selector. */
internal fun ThemeWidget.bindText(key: String): ThemeWidget {
    if (binding == key) return this
    val old = lyricOffset
    val next = LyricBindings.offset(key)
    val guard = when {
        old != null && (condition == "has:" + Signals.wire(binding) ||
            old == 0 && condition == "media:lyrics") ->
            if (next == null) "" else "has:" + Signals.wire(key)
        condition.isBlank() && next != null -> "has:" + Signals.wire(key)
        else -> condition
    }
    val other = if (old == 0 && next != 0 && lyricOverflow == LyricOverflow.SYNC)
        withLyricOverflow(LyricOverflow.FIT).copy(visual = "") else this
    return other.copy(
        binding = key, condition = guard,
        label = if (old != null && next != null && label == LyricBindings.label(old))
            LyricBindings.label(next) else label,
        format = when {
            old != null && next != null -> format
            key.isEmpty() -> "文字"
            else -> "%s"
        },
        overflow = if (next == null && other.overflow == "ellipsis") "fit" else other.overflow,
        topSafety = topSafety || key == "speed_kmh",
    )
}

internal data class LyricLayoutOptions(
    val before: Int,
    val after: Int,
    val gap: Int = 2,
    val grow: Boolean = false,
    val fade: Boolean? = null,
    val currentSize: Float? = null,
    val otherSize: Float? = null,
    val currentMode: LyricOverflow? = null,
    val bold: Boolean? = null,
    val activeDark: String? = null, val activeLight: String? = null,
    val otherDark: String? = null, val otherLight: String? = null,
)

internal data class LyricLayoutResult(
    val doc: ThemePackage, val groupId: String, val minSize: Float, val naturalHeight: Int,
    val removed: Int, val added: Int, val overflowParent: Boolean,
)

/** A transient edit, never persisted as an extra widget or a dependency on a template ID. */
internal class LyricLayout private constructor(
    private val source: ThemePackage,
    val group: ThemeWidget,
    private val lines: Map<Int, ThemeWidget>,
    private val placeholders: List<ThemeWidget>,
    val grouped: Boolean,
) {
    val current = lines.getValue(0)
    val neighbour = lines[-1] ?: lines[1] ?: lines.values.firstOrNull { it != current }
    private val offsets = -LyricBindings.MAX_OFFSET..LyricBindings.MAX_OFFSET
    private val newIds = offsets.associateWith { UUID.randomUUID().toString() }
    private val originalGap = lines.toSortedMap().values.map { source.scene.world.getValue(it.id) }
        .zipWithNext { a, b -> b.y - a.y - a.height }.distinct().singleOrNull()
    val initial = LyricLayoutOptions(-lines.keys.min(), lines.keys.max(), originalGap?.coerceIn(0, 32) ?: 2)

    private fun newLine(offset: Int): ThemeWidget {
        val base = lines[if (offset < 0) -1 else 1] ?: neighbour ?: current
        val key = LyricBindings.key(offset)
        val fromCurrent = base == current
        return base.copy(
            id = newIds.getValue(offset), label = LyricBindings.label(offset), binding = key,
            condition = "has:" + Signals.wire(key), visible = true,
            // Only the active sentence gets the playback clock and pause-specific styling.
            visual = if (fromCurrent || base.visual == SYNCED) "" else base.visual,
            params = if (fromCurrent) "" else base.params,
            effects = if (fromCurrent) null else base.effects?.let { fx ->
                fx.copy(motions = fx.motions.filterNot { it.kind == EffectKind.SCROLL }).takeUnless { it.empty }
            },
            bold = !fromCurrent && base.bold,
            fontSize = if (fromCurrent) maxOf(1f, current.fontSize * .75f) else base.fontSize,
            height = if (fromCurrent) maxOf(1, (current.height * .75f).roundToInt()) else base.height,
        )
    }

    fun arrange(options: LyricLayoutOptions, scopeRoot: String = ""): LyricLayoutResult {
        require(options.before in 0..LyricBindings.MAX_OFFSET && options.after in 0..LyricBindings.MAX_OFFSET)
        require(options.gap in 0..256)
        val wanted = -options.before..options.after
        val rows = wanted.associateWith { offset ->
            val old = lines[offset] ?: newLine(offset)
            val size = if (offset == 0) options.currentSize else options.otherSize
            val opacity = when {
                offset == 0 || options.fade == null -> old.opacity
                options.fade -> 100 - 20 * abs(offset)
                else -> 100
            }
            val row = old.copy(opacity = opacity, fontSize = size ?: old.fontSize,
                bold = if (offset == 0) options.bold ?: old.bold else old.bold,
                colorDark = (if (offset == 0) options.activeDark else options.otherDark) ?: old.colorDark,
                colorLight = (if (offset == 0) options.activeLight else options.otherLight) ?: old.colorLight,
                height = if (size != null) ceil(size * 1.35f).toInt() else old.height)
            if (offset == 0 && options.currentMode != null) row.withLyricOverflow(options.currentMode) else row
        }
        val gaps = (rows.size - 1) * options.gap
        val total = rows.values.sumOf { it.height }
        val natural = total + gaps
        // A colour/scroll-only edit must not recenter a custom layout or move its fallback.
        if (lines.keys == wanted.toSet() && options.gap == initial.gap && !options.grow &&
            options.currentSize == null && options.otherSize == null) {
            val byId = rows.values.associateBy { it.id }
            val restyled = source.copy(widgets = source.widgets.map { byId[it.id] ?: it })
            return LyricLayoutResult(restyled, group.id, rows.values.minOf { it.fontSize }, group.height, 0, 0, false)
        }
        val height = if (options.grow) maxOf(natural, group.height) else group.height
        require(height - gaps >= rows.size) { "区域太小，请减小间距或选择向下扩展" }
        val world = source.scene.world.getValue(group.id)
        val resized = source.scene.place(group.copy(height = height), world.x, world.y)
        val ordered = mutableListOf<ThemeWidget>()
        val removed = lines.keys.count { it !in wanted }
        val added = wanted.count { it !in lines }
        val ratio = minOf(1f, (height - gaps).toFloat() / total)
        var y = (height - minOf(height, natural)) / 2
        var accumulated = 0
        var minSize = Float.MAX_VALUE
        for ((offset, row) in rows) {
            val top = (accumulated * ratio).roundToInt()
            accumulated += row.height
            val h = (accumulated * ratio).roundToInt() - top
            require(h > 0) { "空间不足，请减少行数或向下扩展" }
            fun place(w: ThemeWidget): ThemeWidget {
                // Keep horizontal anchoring and custom horizontal offsets. Resolve vertical
                // anchors against the new height, including bottom-anchored imported text.
                val size = if (h < w.height) minOf(w.fontSize, maxOf(1f, (10 * h / 1.3f).roundToInt() / 10f))
                    else w.fontSize
                return w.copy(height = h, y = y - (height - h) * (w.anchor / 3) / 2, fontSize = size)
            }
            val item = place(row)
            minSize = minOf(minSize, item.fontSize)
            ordered += item
            if (offset == 0) for (p in placeholders) ordered += place(p)
            y += h + options.gap
        }
        val widgets = buildList {
            for (node in source.widgets) {
                if (node.id == group.id) {
                    add(resized)
                    addAll(ordered)
                } else if (node.parentId != group.id) add(node)
            }
        }
        val root = group.id == scopeRoot
        val manifest = if (root) source.manifest.copy(height = maxOf(32, height)) else source.manifest
        val doc = source.copy(widgets = widgets, manifest = manifest)
        for (w in ordered) {
            val box = doc.scene.world.getValue(w.id)
            require(box.x >= 0 && box.y >= 0 && box.x + box.width <= manifest.width &&
                box.y + box.height <= manifest.height) {
                "「${w.label}」将超出画布，请使用固定区域、减少行数或先移动歌词组"
            }
        }
        val parent = source.scene.world[group.parentId]
        val limit = if (parent == null) doc.manifest.height else parent.y + parent.height
        return LyricLayoutResult(doc, group.id, minSize, natural, removed, added, world.y + height > limit)
    }

    companion object {
        fun supports(doc: ThemePackage, node: ThemeWidget, ids: Set<String>): Boolean {
            if (ids.size > 1) return ids.any { doc.scene.nodes[it]?.lyricOffset == 0 } &&
                ids.all { id -> doc.scene.nodes[id]?.let { it.lyricOffset != null || it.lyricPlaceholder } == true }
            return node.lyricOffset != null || node.type == WidgetType.GROUP &&
                doc.scene.children[node.id].orEmpty().any { it.lyricOffset == 0 }
        }

        /** Older dashboards store lyric TEXTs beside the cover. Isolate only their own
         * siblings in a plain GROUP. The original package is untouched until Apply. */
        fun from(doc: ThemePackage, ids: Set<String>): LyricLayout {
            val selected = ids.map { doc.scene.nodes.getValue(it) }
            val single = selected.singleOrNull()
            val parentId = if (single?.type == WidgetType.GROUP) single.id else selected.first().parentId
            val siblings = doc.scene.children[parentId].orEmpty()
            val candidates = if (selected.size > 1) selected else siblings
            val rows = candidates.filter { it.lyricOffset != null }
            require(rows.any { it.lyricOffset == 0 }) { "请选择包含当前歌词的同级文字" }
            require(rows.map { it.lyricOffset }.distinct().size == rows.size) { "有重复行号，请先修改相对行号或多选一组歌词" }
            val placeholders = candidates.filter { it.lyricPlaceholder }
            require(placeholders.size <= 1 || selected.size > 1) { "有多个无歌词占位，请多选需要排版的文字" }
            val items = rows + placeholders
            require(items.all { it.parentId == parentId && doc.scene.children[it.id].isNullOrEmpty() }) {
                "请选择同一层级、没有子节点的歌词文字"
            }
            require(items.none { doc.scene.world.getValue(it.id).locked }) { "请先解锁歌词及其上级" }
            val parent = doc.scene.nodes[parentId]
            val wrap = parent?.type != WidgetType.GROUP || items.size != siblings.size
            val groupId = if (wrap) UUID.randomUUID().toString() else parentId
            val src = if (wrap) {
                val result = doc.group(items.map { it.id }.toSet(), groupId)
                result.copy(widgets = result.widgets.map { if (it.id == groupId) it.copy(label = "同步歌词") else it })
            } else doc
            val group = src.scene.nodes.getValue(groupId)
            val texts = src.scene.children.getValue(groupId)
            return LyricLayout(src, group, texts.filter { it.lyricOffset != null }.associateBy { it.lyricOffset!! },
                texts.filter { it.lyricPlaceholder }, wrap)
        }
    }
}
