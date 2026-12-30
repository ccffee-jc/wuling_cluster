package org.wulingcluster.theme

import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

/** 保留原车灯态、日期避让、翻页和告警仲裁。普通内容仍是各自可选取的 V2 节点。 */
internal object SpecialTemplates : TemplateBuilders() {
    const val TOP_LAMPS = "native.top.lamps"
    const val TOP_CLOCK = "native.top.clock"
    const val TOP_MODE = "native.top.mode"
    // 旧版拆分的安全顶栏只把时钟独立出来。保留原键，以便加载已编辑的布局。
    const val SAFETY_LAMPS = "native.safety.lamps"
    const val SAFETY_CLOCK = "native.safety.clock"
    const val BAY_ALERTS = "native.bay.alerts"
    const val BAY_COVER = "native.bay.cover"
    const val BAY_SPECTRUM = "native.bay.spectrum"
    const val BAY_PROGRESS = "native.bay.progress"
    val spectrumBounds = L31Regions.Bounds(L31Regions.BAY, 1188, 265, 1240, 289)
    val progressBounds = L31Regions.Bounds(L31Regions.BAY, 1012, 318, 1240, 334)
    val kinds = RoadTemplates.kinds + setOf(NAV_TOP_BAR, SAFETY_BAR, NAV_BAY)

    /** 模板原色跟随顶栏的色板和手动昼夜设置。编辑过的文字仍用作者选定的颜色。 */
    fun topLabelColor(w: ThemeWidget, state: StandardVehicleState, prefs: L31VisualPrefs): Int? {
        if (w.visual != TOP_CLOCK && w.visual != TOP_MODE) return null
        if (w.colorDark != ink.dark || w.colorLight != ink.light) return null
        val day = if (prefs.followVehicleDayNight) !state.themeDark else prefs.manualDayMode
        return L31AuroraWingPalette.resolve(prefs.colorTone, day).m5.ink
    }

    fun children(kind: ClusterComponent): List<ThemeWidget> = when (kind) {
        NAV_TOP_BAR, SAFETY_BAR -> listOf(
            text("clock", "车辆时钟", 24, 10, 92, 36, 26, "clock", align = "left")
                .copy(visual = TOP_CLOCK),
            text("mode", "驾驶模式", 732, 17, 76, 26, 17, "drive_mode").copy(visual = TOP_MODE),
            guarded(kind, TOP_LAMPS, "挡位、日期避让与安全灯带"),
        )
        NAV_BAY -> bay()
        else -> RoadTemplates.children(kind)
    }

    // 透明区域不应拦截画布对普通子件的点选。仍可在树中定位和解锁。
    private fun guarded(kind: ClusterComponent, visual: String, label: String) =
        ThemeWidget("protected", label, WidgetType.INSTRUMENT, 0, 0, kind.width, kind.height,
            component = kind, visual = visual, zIndex = 0, locked = true)

    private fun bay() = buildList {
        section("music", "音乐页", 0, 0, 304, 220, musicPage(), "media:bay.music")
        section("trip", "行程页", 0, 0, 304, 220, tripPage(), "media:bay.trip")
        // 提醒区最后绘制。原车故障、单轮读数及提醒使用同一份告警快照。
        add(guarded(NAV_BAY, BAY_ALERTS, "胎压页、告警详情与翻页提醒"))
    }

    private fun musicPage() = buildList {
        // Each native part owns only its own local bounds. All other nodes remain editable.
        fun part(id: String, label: String, visual: String, bounds: L31Regions.Bounds) = ThemeWidget(
            id, label, WidgetType.INSTRUMENT, bounds.left - L31Regions.bay.left, bounds.top - L31Regions.bay.top,
            bounds.right - bounds.left, bounds.bottom - bounds.top, component = NAV_BAY, zIndex = 0, visual = visual,
        )
        // The 66px artwork and its 1px outer stroke have distinct editable bounds.
        val album = BasicTemplates.cover(66, 9f).map { leaf ->
            val inner = leaf.copy(x = leaf.x + 1, y = leaf.y + 1)
            when (leaf.id) {
                "edge" -> leaf.copy(width = 68, height = 68, cornerRadius = 10f)
                "placeholder" -> inner.copy(condition = "eq:media.has_cover:0")
                "art" -> inner.copy(imageFit = "stretch", visual = BAY_COVER)
                else -> inner
            }
        }
        section("album", "专辑封面", 1, 27, 68, 68, album)
        add(text("title", "歌名", 84, 29, 156, 30, 21, "media_title", bold = true, align = "left")
            .styles(state("missing:media.title", format = "未知曲目"), state("eq:media.playing:0", sub)))
        add(text("artist", "歌手", 84, 61, 220, 26, 16, "media_artist", sub, align = "left")
            .styles(state("missing:media.artist", format = "未知歌手")))
        add(part("playing", "播放频谱", BAY_SPECTRUM, spectrumBounds))
        add(part("position", "播放进度与端点光晕", BAY_PROGRESS, progressBounds)
            .copy(condition = "has:media.progress"))
        add(text("prev", "上一句歌词", 0, 110, 304, 25, 17, "media_lyric_prev", sub, align = "left",
            condition = "has:media.lyric_prev"))
        add(text("current", "当前歌词", 0, 137, 304, 40, 24, "media_lyric_current", palette { it.lyric },
            bold = true, align = "left", condition = "has:media.lyric_current")
            .copy(visual = BasicTemplates.SYNCED_LYRIC, effects = WidgetEffects(
                states = listOf(state("eq:media.playing:0", sub)),
                motions = listOf(WidgetMotion(EffectKind.SCROLL, durationMs = 5800)),
            )))
        add(text("no_lyrics", "暂无歌词", 0, 140, 304, 40, 17, color = sub, align = "left",
            condition = "missing:media.lyric_current"))
        add(text("next", "下一句歌词", 0, 179, 304, 28, 18, "media_lyric_next", sub, align = "left",
            condition = "has:media.lyric_next"))
    }

    private fun tripPage() = buildList {
        add(text("title", "行程信息", 0, 5, 96, 24, 18, bold = true, align = "left"))
        add(text("trip_label", "小计里程", 0, 42, 120, 24, 15, color = sub, align = "left"))
        add(text("trip", "小计里程数值", 0, 64, 273, 42, 32, "trip_km", bold = true, align = "right"))
        add(text("trip_unit", "小计里程单位", 278, 79, 26, 23, 16, color = sub, align = "right", format = "km"))
        add(box("divider", "分隔线", 0, 113, 304, 1, divider))
        add(text("odo_label", "总里程", 0, 126, 120, 24, 15, color = sub, align = "left"))
        add(text("odo", "总里程数值", 0, 145, 275, 32, 24, "odo_km", bold = true, align = "right"))
        add(text("odo_unit", "总里程单位", 280, 153, 24, 22, 15, color = sub, align = "right", format = "km"))
        add(text("hev_label", "混动累计里程", 0, 187, 116, 25, 14, color = sub, align = "left",
            condition = "powertrain:PHEV"))
        add(text("hev", "混动累计里程数值", 124, 186, 154, 25, 18, "hev_odo_km", palette { it.fuel },
            bold = true, align = "right", condition = "powertrain:PHEV"))
        add(text("hev_unit", "混动累计里程单位", 282, 190, 22, 20, 14, color = sub,
            align = "right", format = "km", condition = "powertrain:PHEV"))
    }
}
