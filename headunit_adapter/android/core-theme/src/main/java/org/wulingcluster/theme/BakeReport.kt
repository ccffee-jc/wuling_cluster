package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** Counts describe the selected page, day/night mode and simulated state. */
data class BakeReport(
    val total: Int,
    val groups: Int,
    val slots: Int,
    val removed: Int,
    val visible: Int,
    val baked: Int,
    val tracks: Int,
    val covered: Int,
    val live: Int,
    val highFrequency: Int,
    val events: Int,
    val safety: Int,
    val width: Int,
    val height: Int,
    val imageBytes: Long,
    val backdropBytes: Long,
    val cacheHit: Boolean,
    val issues: List<String>,
    val notes: List<String>,
)

internal fun BakedScene.report(
    theme: ThemePackage,
    state: StandardVehicleState,
    images: Map<String, ImageInfo>,
    issues: List<String> = emptyList(),
): BakeReport {
    val layout = layout(state.curPage, state.themeDark)
    val rendered = theme.renderLayout
    val notes = mutableListOf<String>()
    val m = theme.manifest
    var baked = 0
    var tracks = 0
    var covered = 0
    var live = 0
    var fast = 0
    var events = 0
    var safety = 0
    val sizes = mutableMapOf<String, ImageTarget>()
    val assets = linkedSetOf<String>()
    for ((i, node) in nodes.withIndex()) {
        val w = node.widget
        w.indexImageTargets(sizes)
        val role = layout[i]
        if (role == Layer.ABSENT) continue
        if (role == Layer.COVERED) {
            covered++
            notes.add("“${w.label}”已被上方不透明图层完全遮挡，本页跳过绘制。")
            continue
        }
        if (!node.enabled(state)) continue
        val displayed = if (w.effects == null) w else EffectPlayer().resolve(w, state, 0L)?.widget ?: continue
        if (displayed.asset(state.themeDark).isNotBlank()) assets.add(displayed.asset(state.themeDark))
        w.carSkin?.forEachImage(state) { assets.add(it) }
        if (role == Layer.BASE) baked++
        else {
            live++
            if (role == Layer.TRACK) tracks++
            if (w.topSafety) safety++
            if (w.binding in listOf("speed_kmh", "power_pct", "power_kw") || w.effects?.timed == true ||
                w.effects?.sources?.any { it == "speed_kmh" || it == "power_pct" || it == "power_kw" } == true) fast++
            if (w.type == WidgetType.LAMP || w.lampKey.isNotBlank() || node.dynamic) events++
        }
        if (w.x < 0 || w.y < 0 || w.x + w.width > m.width || w.y + w.height > m.height)
            notes.add("“${w.label}”部分超出画布，请检查位置。")
    }
    for ((id, cause) in skipped) {
        val name = rendered.scene.world.getValue(id).label
        notes.add("“$name”${cause.reason}，运行时已跳过。")
    }
    val imageBytes =
        assets.sumOf { path ->
            val info = images[path] ?: return@sumOf 0L
            val factor = sizes[path]?.sample(info.width, info.height) ?: 1
            if (factor > 1)
                notes.add("$path 原图 ${info.width} × ${info.height}，按 1/$factor 解码。可缩小原图减少包体。")
            ((info.width + factor - 1) / factor).toLong() *
                ((info.height + factor - 1) / factor) *
                4
        }
    return BakeReport(
        rendered.widgets.size,
        rendered.widgets.count { it.type == WidgetType.GROUP },
        rendered.widgets.count { it.type == WidgetType.VIDEO_SLOT },
        skipped.size,
        baked + live,
        baked,
        tracks,
        covered,
        live,
        fast,
        events,
        safety,
        m.width,
        m.height,
        imageBytes,
        if (baked + tracks == 0) 0L else m.width.toLong() * m.height * 4,
        cacheHit,
        issues,
        notes,
    )
}
