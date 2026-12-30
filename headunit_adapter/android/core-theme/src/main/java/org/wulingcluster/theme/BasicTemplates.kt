package org.wulingcluster.theme

import kotlin.math.roundToInt
import org.wulingcluster.theme.ClusterComponent.*

/**
 * Official layouts expressed in the same nodes as an ordinary user theme.
 * Coordinates are relative to each component's design size. Equal z-indices
 * preserve painter's order when an existing instrument is replaced in place.
 */
internal object BasicTemplates : TemplateBuilders() {
    private val factories: Map<ClusterComponent, () -> List<ThemeWidget>> = linkedMapOf(
        MUSIC to ::music,
        COVER to { cover(COVER.width) },
        TRACK to ::track,
        MUSIC_PROGRESS to ::progress,
        LYRICS to { lyrics(compact = false) },
        TRIP to ::trip,
        DATE to ::date,
        RANGE to ::range,
        ENERGY to ::energy,
        POWER_STATE to ::powerState,
        CHARGING to ::charging,
        NAV_LIMIT to ::limit,
        NAV_ROAD to ::road,
        NAV_TRIP to { navigationTrip(official = false) },
        NAV_SERVICE to { service(official = false) },
    )

    val kinds: Set<ClusterComponent> get() = factories.keys
    const val COVER_TONE = "native.music.cover"
    const val PROGRESS_FILL = "native.progress.fill"
    const val NAV_DISTANCE = "native.nav.distance"
    const val NAV_ETA = "native.nav.eta"
    const val BEAT_BAR = "native.music.bar"
    const val SYNCED_LYRIC = "native.music.lyric"

    fun children(kind: ClusterComponent, original: ThemeWidget? = null): List<ThemeWidget> {
        val source = original ?: kind.create("source", kind.width, kind.height)
        val footer = source.visual == NavigationPart.FOOTER
        val items = when {
            footer && kind == NAV_TRIP -> navigationTrip(official = true)
            footer && kind == NAV_SERVICE -> service(official = true)
            else -> factories.getValue(kind)()
        }
        return items.map { child ->
            val item = child.flatFill()
            val tinted = item.visual == BEAT_BAR || item.binding == "media_progress" ||
                item.id == "progress_tip" || item.id == "time_progress_tip" || kind == TRIP && item.id == "stripe"
            if (tinted) item.copy(
                colorDark = source.accentColor, colorLight = source.accentColor,
                modeTint = source.modeTint, accentColor = source.accentColor,
            ) else item
        }
    }

    // Native cards paint an ARGB surface directly. Layer alpha rounds differently
    // and requires off-screen rendering for every card.
    private val cardColor = Colors("#F0" + chip.dark.drop(1), "#F0" + chip.light.drop(1))

    private fun music() = buildList {
        add(panel(MUSIC, 18, cardColor))
        section("album", "专辑封面", 21, 8, 96, 96, cover(96))
        section("song", "歌曲信息", 142, 0, 296, 69, track())
        section("time", "播放进度", 142, 62, 300, 50, progress())
        add(box("divider", "分隔线", 16, 111, 428, 1, divider))
        section("lyrics", "同步歌词", 16, 112, 428, 84, lyrics(compact = true))
    }

    fun cover(size: Int, radius: Float = size * 10f / 152): List<ThemeWidget> = buildList {
        add(box("placeholder", "封面底色", 0, 0, size, size, palette { it.slot })
            .copy(cornerRadius = radius))
        // Match the OEM record grooves, each editable without losing the live cover.
        fun disc(id: String, label: String, diameter: Float, fill: Boolean) {
            val width = (size * diameter / 66f).roundToInt()
            val margin = (size - width) / 2
            add(box(id, label, margin, margin, width, width, if (fill) palette { it.turn } else sub)
                .copy(
                    condition = "eq:media.has_cover:0", stroke = size * 1.6f / 66,
                    opacity = if (fill) 100 else 62,
                    effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE, filled = fill)),
                ))
        }
        for (r in 26 downTo 8 step 6) disc("ring_$r", "唱片纹路 $r", 2f * r + 1.6f, false)
        disc("note", "唱片圆心", 10f, true)
        add(ThemeWidget("art", "实时封面", WidgetType.IMAGE, 0, 0, size, size, zIndex = 0,
            dynamic = DYNAMIC_COVER, imageFit = "crop", cornerRadius = radius,
            visual = if (size == 66) "" else COVER_TONE))
        add(box("edge", "封面边线", 0, 0, size, size, sub).copy(
            cornerRadius = radius, stroke = 1f, opacity = 41,
            effects = WidgetEffects(shape = ShapeStyle(filled = false)),
        ))
    }

    /** The animated bars and both pause strokes are independent editable shapes. */
    fun playingParts(left: Int, centerY: Int): List<ThemeWidget> = buildList {
        repeat(5) { i ->
            add(box("beat_$i", "播放律动 ${i + 1}", left + 7 * i, centerY - 12, 4, 24, accent, 2)
                .copy(
                    condition = "media:playing", binding = "media_position_ms",
                    effects = WidgetEffects(shape = ShapeStyle()), visual = BEAT_BAR,
                    params = """{"barIndex":$i}""",
                ))
        }
        repeat(2) { i ->
            add(box("pause_$i", if (i == 0) "暂停左线" else "暂停右线",
                left + 8 + 12 * i, centerY - 11, 6, 22, sub, 1).copy(
                condition = "media:track", effects = WidgetEffects(shape = ShapeStyle(),
                    states = listOf(StateStyle(listOf("media:playing"), hidden = true))),
            ))
        }
    }

    private fun track() = buildList {
        add(text("idle", "暂无播放", 0, 23, 296, 30, 22, color = sub,
            align = "left", condition = "eq:media.has_track:0"))
        add(text("title", "歌名", 0, 4, 248, 38, 25, "media_title", bold = true,
            align = "left", condition = "media:track")
            .styles(state("missing:media.title", format = "未知曲目")))
        add(text("artist", "歌手", 0, 43, 288, 26, 18, "media_artist", sub,
            align = "left", condition = "media:track")
            .styles(state("missing:media.artist", format = "未知歌手")))
        addAll(playingParts(260, 23))
    }

    fun progressDot(id: String, x: Int, centerY: Int, travel: Int, diameter: Int = 8): ThemeWidget =
        box(id, "进度端点", x - diameter / 2, centerY - diameter / 2, diameter, diameter, accent)
            .copy(condition = "has:media.progress", effects = WidgetEffects(
                shape = ShapeStyle(EffectShape.ELLIPSE),
                motions = listOf(WidgetMotion(EffectKind.TRANSLATE_X, "media_progress", to = travel.toFloat())),
            ))

    private fun progress() = listOf(
        // A live stream can have a title and position but no duration.
        box("track", "进度底轨", 4, 10, 292, 5, palette { it.empty }, 2).copy(condition = "media:track"),
        bar("progress", "播放进度", 4, 10, 292, 5, "media_progress", accent)
            .copy(condition = "has:media.progress", visual = PROGRESS_FILL),
        progressDot("progress_tip", 4, 13, 292),
        text("position", "已播放时间", 4, 21, 138, 28, 16, "media_position_text", sub,
            align = "left", condition = "media:track"),
        text("duration", "歌曲时长", 158, 21, 138, 28, 16, "media_duration_text", sub,
            align = "right", condition = "media:track"),
    )

    private fun lyrics(compact: Boolean): List<ThemeWidget> {
        val width = if (compact) 428 else 416
        val x = if (compact) 0 else 2
        val side = if (compact) 15 else 16
        val top = if (compact) 24 else 30
        val height = if (compact) 29 else 34
        return listOf(
            text("previous", "上一句歌词", x, if (compact) 2 else 3, width, 23, side, "media_lyric_prev", sub,
                condition = "has:media.lyric_prev"),
            text("current", "当前歌词", x, top, width, height, if (compact) 20 else 23,
                "media_lyric_current", palette { it.lyric }, bold = true, condition = "media:lyrics")
                .copy(visual = SYNCED_LYRIC, effects = WidgetEffects(
                    states = listOf(state("eq:media.playing:0", sub)),
                    motions = listOf(WidgetMotion(EffectKind.SCROLL, durationMs = 5800)))),
            text("next", "下一句歌词", x, if (compact) 53 else 69, width, 23, side, "media_lyric_next", sub,
                condition = "has:media.lyric_next"),
            text("missing", "暂无歌词", x, top, width, height, side, color = sub, condition = "media:track")
                .styles(StateStyle(listOf("has:media.lyric_current"), hidden = true)),
        )
    }

    private fun trip() = buildList {
        add(panel(TRIP, 16, cardColor))
        add(box("stripe", "标题装饰", 16, 14, 4, 17, accent, 2))
        add(text("title", "行程信息", 28, 10, 196, 28, 18, bold = true, align = "left"))
        add(text("unit", "单位", 220, 11, 66, 28, 16, color = sub, align = "right", format = "km"))
        add(box("divider", "分隔线", 16, 42, 272, 1, divider))
        fun row(key: String, label: String, top: Int, evShift: Int, color: Colors) {
            val hybridOnly = key == "hev_odo_km"
            val condition = if (hybridOnly) "powertrain:PHEV" else ""
            val caption = text("${key}_name", label, 16, top - 3, 110, 30, 16, color = sub, align = "left",
                condition = condition)
            val number = text(key, label + "数值", 132, top - 7, 154, 34, 23, key, color, true, "right",
                condition = condition)
            val wire = Signals.wire(key)
            val invalid = state("missing:$wire", format = "—")
            val negative = state("lt:$wire:0", format = "—")
            if (hybridOnly) {
                add(caption)
                add(number.styles(invalid, negative))
            } else {
                val ev = state("powertrain:EV", dy = evShift)
                add(caption.styles(ev))
                add(number.styles(
                    invalid.copy(conditions = invalid.conditions + "powertrain:EV", dy = evShift),
                    negative.copy(conditions = negative.conditions + "powertrain:EV", dy = evShift),
                    invalid, negative, ev,
                ))
            }
        }
        row("trip_km", "小计里程", 54, 12, ink)
        row("odo_km", "总里程", 88, 25, ink)
        row("hev_odo_km", "混动累计里程", 122, 0, palette { it.fuel })
    }

    // Two digits always fit. Avoid shrinking the slash independently on head units
    // with unusually tall default line spacing.
    private fun date() = listOf(
        text("month", "月份", 6, 0, 47, 38, 27, "system.month", bold = true, align = "right")
            .styles(state("lt:system.month:10", format = "0%s")),
        text("separator", "日期分隔", 53, 0, 12, 38, 27, bold = true, format = "/"),
        text("day", "日期", 65, 0, 47, 38, 27, "system.day", bold = true, align = "left")
            .styles(state("lt:system.day:10", format = "0%s")),
    ).map { it.copy(overflow = "clip") }

    private fun range() = listOf(
        panel(RANGE),
        text("caption", "续航类型", 10, 17, 74, 32, 16, color = sub, format = "综合续航")
            .styles(state("powertrain:EV", format = "纯电续航")),
        text("distance", "续航里程", 82, 10, 94, 46, 31, "combined_range", bold = true, align = "right"),
        text("unit", "里程单位", 182, 23, 28, 30, 15, color = sub, format = "km"),
    )

    private fun energy() = buildList {
        add(panel(ENERGY))
        // Preserve the original battery row's single editable set of labels and dimensions.
        // The row is centered vertically only when there is no second (fuel) row.
        fun electricStyles(node: ThemeWidget, vararg styles: StateStyle): ThemeWidget {
            val ev = state("powertrain:EV", dy = 33)
            val shifted = styles.map { it.copy(conditions = it.conditions + "powertrain:EV", dy = ev.dy) }
            return node.copy(effects = WidgetEffects(states = shifted + ev + styles))
        }
        val low = state("le:battery.soc:20", red)
        val invalid = listOf("lt:battery.soc:0", "gt:battery.soc:100", "missing:battery.soc")
        val noValue = invalid.map { state(it, sub, "—") }.toTypedArray()
        val noBar = invalid.map { StateStyle(listOf(it), hidden = true) }.toTypedArray()
        add(electricStyles(box("case", "电池外框", 18, 18, 26, 17, electric, 3), low))
        add(electricStyles(box("inset", "电池内框", 20, 20, 22, 13, body, 2)))
        add(electricStyles(box("terminal", "电池正极", 45, 23, 3, 7, electric, 1), low))
        add(electricStyles(bar("fill", "电池填充", 22, 22, 18, 9, "soc", electric)
            .copy(cornerRadius = 1f, visual = PROGRESS_FILL), *noBar, low, state("day", electric)))
        add(electricStyles(text("ev_label", "纯电", 55, 12, 42, 30, 16, color = sub)))
        add(electricStyles(text("soc", "剩余电量", 99, 10, 82, 34, 20, "soc", electric, true,
            format = "%s%%"), *noValue, low))
        add(electricStyles(text("ev_range", "纯电续航", 189, 10, 113, 34, 22, "ev_range",
            bold = true, align = "right", format = "%s km"), state("lt:battery.range:0", format = "—")))
        add(electricStyles(box("soc_track", "电量底轨", 18, 50, 284, 6, palette { it.track }, 3)))
        add(electricStyles(bar("soc_bar", "电量条", 18, 50, 284, 6, "soc", electric)
            .copy(visual = PROGRESS_FILL), *noBar, low, state("day", electric)))

        // Numeric reading is the *displayed gauge percentage*. Only the bar consumes the raw
        // fuel.bars value; the native gauge mapping is non-linear above half a tank.
        val fuelLow = state("lt:fuel.bars:15", red)
        section("fuel", "燃油信息", 0, 68, 320, 64, listOf(
            SafetyPart.FUEL_ICON.node("badge", "燃油指示灯", 16, 12),
            text("caption", "油表", 55, 9, 42, 30, 16, color = sub),
            text("level", "油表百分比", 99, 7, 82, 34, 20, "fuel_gauge_percent", ice, true, format = "%s%%")
                .styles(state("missing:fuel.bars", sub, "—"), fuelLow),
            text("range", "燃油续航", 189, 7, 113, 34, 22, "fuel_range",
                bold = true, align = "right", format = "%s km").styles(state("lt:fuel.range:0", format = "—")),
            box("track", "油量底轨", 18, 47, 284, 6, palette { it.track }, 3),
            bar("bar", "油量条", 18, 47, 284, 6, "fuel_bars", ice)
                .copy(condition = "has:fuel.bars", visual = PROGRESS_FILL)
                .styles(fuelLow, state("day", ice)),
        ), condition = "powertrain:PHEV")
        add(text("offline", "车况不可用", 18, 77, 284, 34, 17, color = sub, condition = "eq:vehicle.vehicle_fresh:0"))
    }

    private fun powerState() = listOf(
        panel(POWER_STATE),
        text("status", "行驶就绪", 9, 8, 142, 32, 19, "power_state", sub, true)
            .styles(StateStyle(listOf("eq:vehicle.vehicle_fresh:0"), hidden = true),
                state("state:ready", green), state("state:hv_only", ice)),
        text("offline", "车况不可用", 9, 8, 142, 32, 19, color = sub, bold = true, condition = "eq:vehicle.vehicle_fresh:0"),
        text("drive", "驾驶模式", 9, 38, 142, 30, 16, "drive_mode", sub)
            .copy(modeTint = true, accentColor = "#5A94B0"),
        box("line", "分隔线", 158, 12, 1, 52, divider),
        text("powertrain", "动力类型", 165, 22, 92, 32, 18, "powertrain", sub)
            .styles(state("state:hybrid_ev", dy = -15), state("state:hybrid_hev", dy = -15)),
        text("ev", "EV 指示", 165, 36, 92, 32, 23, color = green, bold = true,
            format = "EV", condition = "state:hybrid_ev").styles(state("state:hybrid_ev_blue", ice)),
        text("hev", "HEV 指示", 165, 36, 92, 32, 23, color = green, bold = true,
            format = "HEV", condition = "state:hybrid_hev"),
    )

    private fun charging() = buildList {
        add(panel(CHARGING))
        add(text("caption", "下电充电画面", 12, 7, 110, 32, 16, color = sub))
        add(text("status", "充电状态", 140, 7, 110, 32, 19, "charging_page", bold = true)
            .styles(state("eq:vehicle.charging_page_code:0", format = "—"),
                state("eq:vehicle.charging_page_code:4", green)))
        // The two lamp states are independent of the charging page and of SOC.
        fun lamp(key: String, x: Int, label: String) {
            add(box(key + "_dot", label + "灯位", x, 49, 10, 10, palette { it.track }, 5)
                .styles(state("on:$key", green)))
            add(text(key, label, x + 15, 40, 84, 28, 15, color = sub)
                .styles(state("on:$key", green)))
        }
        lamp("charging_line", 14, "充电枪灯")
        lamp("charging_status", 144, "充电指示灯")
    }

    private fun road() = listOf(
        text("name", "当前道路", 2, 2, 260, 42, 24, "nav.curRoadName", bold = true, condition = "nav:road"),
    )

    const val LIMIT_LABEL = "native.nav.limitLabel"
    const val LIMIT_RIM = "native.nav.limitRim"
    const val LIMIT_FACE = "native.nav.limitFace"

    private fun limit(): List<ThemeWidget> {
        val white = Colors("#FFFFFF", "#FFFFFF")
        fun disc(id: String, label: String, size: Int, tint: Colors): ThemeWidget {
            val gap = (NAV_LIMIT.width - size) / 2
            return box(id, label, gap, gap, size, size, tint).copy(
                condition = "nav:limit", effects = WidgetEffects(shape = ShapeStyle(EffectShape.ELLIPSE)))
        }
        return listOf(
            disc("outline", "限速牌白边", 56, white),
            disc("rim", "限速牌红圈", 54, Colors("#DF2536", "#DF2536")).copy(visual = LIMIT_RIM),
            disc("disc", "限速牌底色", 44, white).copy(visual = LIMIT_FACE),
            text("limit", "道路限速", 8, 8, 40, 40, 27, "nav.limitedSpeed",
                Colors("#151D26", "#151D26"), true, condition = "nav:limit")
                .copy(fontSize = 26.6f, visual = LIMIT_LABEL)
                .styles(StateStyle(listOf("ge:nav.limitedSpeed:100"), fontSize = 22.4f)),
        )
    }

    private fun navigationTrip(official: Boolean): List<ThemeWidget> {
        // Native footer is 224×28, standalone 336×36. Match the original 1.5×
        // typography in the standalone design before parent scaling.
        val y = if (official) 5 else 0
        val h = if (official) 31 else 36
        val distSize = if (official) 31f else 25.5f
        val metaSize = if (official) 27f else 22.5f
        return listOf(
            text("distance", "剩余距离", 6, y, 114, h - 2, distSize.toInt(), "nav.routeRemainDis",
                bold = true, align = "left", condition = "has:nav.routeRemainDis")
                .copy(visual = NAV_DISTANCE, fontSize = distSize),
            text("time", "剩余时间", 132, y, 99, h, metaSize.toInt(), "nav.routeTimeText", sub,
                align = "left", condition = "has:nav.routeTimeText")
                .copy(fontSize = metaSize),
            text("eta", "预计到达", 243, y, 93, h, metaSize.toInt(), "nav.etaText", sub,
                align = "left", condition = "nav:eta")
                .copy(visual = NAV_ETA, fontSize = metaSize),
        )
    }

    private fun service(official: Boolean): List<ThemeWidget> {
        val tint = Colors("#64DBCC", "#006759")
        val y = if (official) 5 else 0
        val h = 33 - y
        val size = if (official) 24 else 21
        // Only the documented parking type receives the P icon. Other facilities use the house.
        fun path(id: String, title: String, vararg xy: Float) =
            box(id, title, 0, 0, 30, 30, tint).copy(stroke = 3f, condition = "ne:nav.sapaType:4",
                effects = WidgetEffects(shape = ShapeStyle(EffectShape.PATH,
                    points = xy.map { (it + 9f) / 18f }, filled = false)))
        return buildList {
            section("icon", "设施类型", 0, 1, 30, 30, listOf(
                path("roof", "屋顶", -9f, -2f, 0f, -8f, 9f, -2f),
                path("wall", "外墙", -7f, -3f, -7f, 7f, 7f, 7f, 7f, -3f),
                path("door", "入口", -2f, 7f, -2f, 0f, 2f, 0f, 2f, 7f),
                box("frame", "停车区边框", 2, 2, 26, 26, tint, 4).copy(stroke = 3f, condition = "eq:nav.sapaType:4",
                    effects = WidgetEffects(shape = ShapeStyle(filled = false))),
                text("parking", "停车标志", 4, 2, 22, 26, 20, color = tint, bold = true,
                    format = "P", condition = "eq:nav.sapaType:4"),
            ), condition = "nav:service")
            add(text("name", "沿途设施名称", 39, y, 122, h, size, "nav.sapaName", sub,
                align = "left", condition = "nav:service"))
            add(text("distance", "设施距离", 165, y, 75, h, size, "nav.sapaDist", tint, bold = true,
                align = "right", condition = "nav:service").copy(visual = NAV_DISTANCE))
        }
    }
}
