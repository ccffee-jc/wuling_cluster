package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** Presentation only. Never stored in a theme or sent to the vehicle. */
enum class LampView(val title: String) {
    DIM("淡显灯位"),
    ON("全部常亮"),
    SIMULATED("跟随模拟"),
}

val ThemeWidget.isLampNode: Boolean
    get() =
        type == WidgetType.LAMP || component == ClusterComponent.INDICATOR ||
            (type == WidgetType.IMAGE &&
                (lampKey.isNotBlank() ||
                    condition.startsWith("on:") ||
                    condition.startsWith("off:")))

/**
 * The editor uses the same ordered items for painting and hit testing. A lit preview of one node
 * must not switch on other widgets bound to the same vehicle signal.
 */
class EditorScene(
    val scene: Scene,
    val state: StandardVehicleState,
    selected: Set<String>,
    mode: LampView,
    stripKeys: Collection<String>,
    showAllSlotGuides: Boolean = false,
    nav: org.wulingcluster.sdk.ClusterNavSnapshot? = null,
    music: org.wulingcluster.sdk.L31MusicRenderState? = null,
    now: Long = 0L,
    prefs: org.wulingcluster.sdk.L31VisualPrefs = org.wulingcluster.sdk.L31VisualPrefs(),
) {
    data class Item(val widget: ThemeWidget, val sample: StandardVehicleState) {
        // Updated by the editor renderer so pointer tests use the last drawn phase,
        // without changing the editable node or synthesizing another animation frame.
        internal var pose: EffectFrame? = null
    }

    val items: List<Item>
    internal val paintItems: List<Item>
    val slotGuides: List<ThemeWidget>
    private val visible: Map<String, Item>

    init {
        val drawing = scene.theme.renderLayout.scene
        BindingFrame.preview(drawing.theme, nav, now, music, state, prefs)
        val normal = mutableListOf<Item>()
        val foreground = mutableListOf<Item>()
        for (w in scene.ordered) {
            if (!w.isLampNode || mode == LampView.SIMULATED) {
                if (scene.shown(w, state)) normal += Item(w, state)
                continue
            }
            // Respect deliberate hiding, including an invisible parent. Selection alone
            // may reveal a conditional lamp on another page, without changing the page.
            if (!w.visible || w.opacity == 0) continue
            val focus = w.id in selected
            if (!focus && !(scene.ancestors(w.id) + w).all { it.editorMatches(state) }) continue

            val strip = w.type == WidgetType.LAMP && w.lampKey == "ALL_STRIP"
            val lit =
                scene.shown(w, state) &&
                    when {
                        strip -> state.activeLamps.any { it != "turn_left" && it != "turn_right" }
                        w.lampKey.isNotBlank() -> state.hasLamp(w.lampKey)
                        else -> w.type == WidgetType.IMAGE
                    }
            val alpha =
                if (!focus && !lit && mode == LampView.DIM) (w.opacity * 45 / 100).coerceAtLeast(1)
                else w.opacity
            val keys =
                when {
                    strip && (!lit || mode == LampView.ON) -> stripKeys.toList()
                    !strip && !state.hasLamp(w.lampKey) && w.lampKey.isNotBlank() ->
                        state.activeLamps + w.lampKey
                    else -> state.activeLamps
                }
            val sample = if (keys === state.activeLamps) state else state.copy(activeLamps = keys)
            val item =
                Item(w.copy(blinkMs = 0, opacity = alpha, topSafety = focus || w.topSafety), sample)
            if (focus) foreground += item else normal += item
        }
        items = normal + foreground
        visible = items.associateBy { it.widget.id }
        // Preserve selection and hit testing against the source. Reuse original items for
        // effects and lamp overrides, so an animated node remains pickable at its drawn pose.
        paintItems = if (drawing === scene) items else buildList {
            for (w in drawing.ordered) {
                if (w.type == WidgetType.GROUP) continue
                if (w.id in scene.nodes) {
                    if (w.id !in selected || !w.isLampNode || mode == LampView.SIMULATED)
                        visible[w.id]?.let { add(it) }
                } else if (drawing.shown(w, state)) add(Item(w, state))
            }
            addAll(foreground)
        }
        for (item in items) if (item.widget.effects != null) {
            item.pose = EffectPlayer().resolve(item.widget, item.sample, now)
        }
        // Guides are editor overlays. Never change the slot itself or its hit area.
        slotGuides =
            items.mapNotNull { item ->
                item.widget.takeIf {
                    it.type == WidgetType.VIDEO_SLOT && (showAllSlotGuides || it.id in selected)
                }
            }
    }

    private fun ThemeWidget.editorMatches(state: StandardVehicleState): Boolean =
        if (condition.startsWith("on:") || condition.startsWith("off:"))
            visible && (pageFilter < 0 || pageFilter == state.curPage)
        else matches(state)

    fun shown(id: String): Boolean {
        val item = visible[id] ?: return false
        return item.widget.effects == null || item.pose != null
    }

    fun displayBounds(id: String): ThemeWidget? {
        val pose = visible[id]?.pose ?: return scene.world[id]
        val a = pose.paintArea()
        return pose.widget.copy(x = a.left, y = a.top, width = a.right - a.left, height = a.bottom - a.top)
    }

    fun hits(x: Float, y: Float): List<ThemeWidget> =
        items.asReversed().mapNotNull { item ->
            item.widget.takeIf { w ->
                if (w.effects == null) w.pickableAt(x, y) else item.pose?.pickableAt(x, y) == true
            }
        }
}
