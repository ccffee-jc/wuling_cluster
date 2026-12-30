package org.wulingcluster.theme

import org.json.JSONObject
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.sdk.nextPage
import org.wulingcluster.sdk.resolveThemeCapabilities

/** 每次应用主题创建一个实例。Hub 处理按键，合成线程只读取当前逻辑页。 */
class ThemePages(val theme: ThemePackage, supportedPages: List<Int> = CARD_PAGES) {
    val capabilities = resolveThemeCapabilities(theme.manifest.id)

    // 仅为随包布局生成一次绘制副本，保证预览、命中脏区和实绘采用相同的坐标。
    private val withTopBar by lazy { theme.reserveSafetyBar() }
    fun renderLayout(overlayEnabled: Boolean): ThemePackage = if (overlayEnabled) withTopBar else theme

    private val layoutPages: List<Int> = when {
        capabilities.supportsL31VisualPrefs || theme.fullscreenPreview -> emptyList()
        else -> {
            // 编译结果包含父组的分页条件，并已剔除隐藏、越界和条件冲突的节点。
            val declared = mutableSetOf<Int>()
            for (node in (theme.baked ?: ThemeCompiler.compile(theme)).nodes) {
                val page = node.rules.firstOrNull { it.page >= 0 }?.page
                if (page != null) declared.add(page)
                else if (node.widget.type == WidgetType.PAGE_CARD) declared.addAll(CARD_PAGES)
            }
            supportedPages.filter { it in declared }.distinct()
        }
    }

    // 单个条件页仍按原车页筛选。它也会随按键改变可见性，不再同时翻副舱。
    val order: List<Int> = layoutPages.takeIf { it.size > 1 }.orEmpty()
    val usesNavPanels = capabilities.usesNavProtocol || theme.usesNavBay
    val pageKeysControlPanel = capabilities.supportsL31VisualPrefs ||
        (theme.usesNavBay && layoutPages.isEmpty())

    @Volatile private var selected: Int? = null

    fun reset() {
        selected = null
    }

    private fun initial(raw: Int) = raw.takeIf { it in order } ?: order.first()

    /** 首次收到的就是按键时，以按下前的原车页为起点。之后只消费方向。 */
    fun observe(anchor: Int, direction: Int? = null) {
        if (order.isEmpty() || (selected != null && direction == null)) return
        val current = selected ?: initial(anchor)
        selected = direction?.let { order.nextPage(current, it) } ?: current
    }

    /** 只给正式全屏主题生成绘制视图，原始车况继续用于协议、订阅和会话校验。 */
    fun project(state: StandardVehicleState): StandardVehicleState {
        if (order.isEmpty()) return state
        val page = selected ?: initial(state.curPage)
        return if (page == state.curPage) state else state.copy(curPage = page)
    }

    internal companion object {
        val CARD_PAGES = listOf(0, 1, 2, 4, 5)
    }
}

/** 固定给第二排留出空间，开门或闪烁时车速和导航卡不会上下跳动。 */
private fun ThemePackage.reserveSafetyBar(): ThemePackage {
    if (!manifest.builtIn || manifest.id !in BuiltInPresets.BUNDLED_THEME_IDS ||
        components.any { it.isSafetyTopBar }) return this
    val top = L31AuroraWingLogic.BODY_LOCKED_TOP_Y
    fun ThemeWidget.down(dy: Int) = copy(y = y + dy)
    fun ThemeWidget.inset() = copy(y = top + 4, height = height - (top + 4 - y))
    return copy(widgets = widgets.map { w ->
        when (manifest.id) {
            BuiltInPresets.MAP_FULLBLEED_THEME_ID -> when {
                w.component == ClusterComponent.MAP_FULLBLEED -> {
                    val params = JSONObject(w.paramsValue.toString().ifEmpty { "{}" })
                    w.copy(params = params.put("reserveSafetyBar", true).toString())
                }
                // 左右两组玻璃卡片整体下移，地图、背景和底部信息保持原位。
                w.y in 40..216 -> w.down(top + 8 - 40)
                else -> w
            }
            BuiltInPresets.MUSIC_FULLSCREEN_THEME_ID -> when (w.id) {
                "cover", "cover_frame" -> w.down(top + 8 - 64)
                "title", "artist" -> w.down(top + 8 - 50)
                else -> w
            }
            BuiltInPresets.APPLE_TRIPLE_THEME_ID -> when {
                // 挡位已在官方顶栏显示，保留底栏的原有布局。
                w.id == "gear_pill" || w.id == "gear_strip" -> w.copy(visible = false)
                w.id in listOf("cover", "track_title", "track_artist") -> w.down(top + 8 - 40)
                w.id == "right_panel" || w.id == "map_card" -> w.inset()
                w.id.startsWith("tile_fl") || w.id.startsWith("tile_fr") -> w.down(30)
                w.id in listOf("range_ring", "soc_val", "ev_range_val", "ev_range_tag",
                    "trip_label", "trip_val") -> w.down(20)
                else -> w
            }
            else -> w
        }
    })
}
