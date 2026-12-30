package org.wulingcluster.theme

import org.wulingcluster.theme.ClusterComponent.*

/** These leaves still need OEM bitmaps, the vehicle's flash phase or prioritised multi-line warnings. */
internal enum class SafetyPart(
    val key: String, val kind: ClusterComponent, val width: Int, val height: Int,
) {
    CRUISE_LIGHT("native.cruise.indicator", CRUISE, 62, 62),
    CRUISE_RING("native.cruise.ring", CRUISE, 62, 62),
    FUEL_ICON("native.fuel", ENERGY, 32, 25),
    VEHICLE_ALERT("native.alert.vehicle", ALERTS, 520, 60),
    ASSIST_ALERT("native.alert.assist", ALERTS, 520, 60);

    fun node(id: String, label: String, x: Int, y: Int) = ThemeWidget(
        id, label, WidgetType.INSTRUMENT, x, y, width, height, zIndex = 0,
        component = kind, visual = key,
    )

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun of(w: ThemeWidget) = byKey[w.visual]?.takeIf { it.kind == w.component }
    }
}

/** Child coordinates are local to the corresponding ClusterComponent's design rectangle. */
internal object ComplexTemplates : TemplateBuilders() {
    private val factories = linkedMapOf<ClusterComponent, () -> List<ThemeWidget>>(
        TIRE_STATUS to ::tires,
        CRUISE to { cruise(false) },
        DRIVER_ASSIST to ::driverAssist,
        NAV_LEFT_WING to ::leftWing,
        NAV_RIGHT_WING to ::rightWing,
        NAV_ODO to ::odometer,
        NAVIGATION to ::navigationTemplate,
        ALERTS to {
            // Reserve both slots even if only one is visible. Neither warning may cover the other.
            listOf(
                SafetyPart.VEHICLE_ALERT.node("vehicle", "车辆提示与故障摘要", 0, 0),
                SafetyPart.ASSIST_ALERT.node("assist", "驾驶辅助提示", 0, 60).copy(condition = "state:adas_popup"),
            )
        },
    )
    val kinds: Set<ClusterComponent> get() = factories.keys
    fun children(kind: ClusterComponent): List<ThemeWidget> {
        val items = factories.getValue(kind)()
        return if (kind == TIRE_STATUS || kind == DRIVER_ASSIST) items.map { it.flatFill() } else items
    }

    private val warning = palette { it.amber }
    private val track = palette { it.track }
    private val muted = palette { it.mute }
    private val laneBlue = Colors("#65BCFF", "#1166B5")

    private fun tires() = buildList {
        add(panel(TIRE_STATUS, 14))
        // The general warning lamp is independent of each wheel's warning code.
        val warnings = listOf("on:tire_pressure") + (0..3).map { "state:tire_alert_$it" }
        add(text("title", "胎压标题", 15, 7, 195, 29, 18, bold = true, align = "left", format = "轮胎状态")
            .copy(effects = WidgetEffects(states = warnings.map { state(it, warning, "胎压异常") })))
        add(text("unit", "胎压及胎温单位", 224, 8, 113, 26, 15, color = sub, align = "right", format = "kPa / °C"))
        section("body", "车辆轮廓", 146, 49, 60, 148, listOf(
            box("rim", "车身轮廓", 0, 0, 60, 148, track, 21),
            box("fill", "车身", 3, 3, 54, 142, palette { it.peak }, 19),
            box("front", "前窗", 7, 25, 46, 26, palette { it.base }, 8),
            box("rear", "后窗", 8, 102, 44, 18, palette { it.base }, 6),
        ))
        listOf("左前", "右前", "左后", "右后").forEachIndexed { i, position ->
            val left = i % 2 == 0
            val x = if (left) 0 else 21
            val bad = "state:tire_alert_$i"
            // The standard signal readers apply OEM unavailable codes and the whole-page flag.
            section("wheel$i", "${position}轮", if (left) 10 else 203, if (i < 2) 44 else 125, 139, 74, listOf(
                box("panel", "轮胎底色", x, 0, 118, 74, chip, 10)
                    .styles(state(bad, Colors("#26" + warning.dark.drop(1), "#26" + warning.light.drop(1)))),
                box("tire", "轮胎示意", if (left) 128 else 0, 19, 11, 35, sub, 5)
                    .styles(state(bad, warning)),
                text("position", position, x + 7, 7, 40, 24, 15, color = sub).styles(state(bad, warning)),
                text("temp", "${position}胎温", x + 53, 7, 60, 24, 15, "tire_temp_$i", sub, format = "%s°C")
                    .styles(state("missing:vehicle.tire_temp_$i", format = "—")),
                text("mark", "${position}告警", x + 6, 32, 18, 34, 27, "tire_alert_$i", warning, true,
                    format = "!", condition = bad),
                text("pressure", "${position}胎压", x + 19, 27, 80, 44, 30, "tire_kpa_$i", bold = true)
                    .styles(state(bad, warning).copy(dx = 7)),
            ))
        }
    }

    private fun cruise(wing: Boolean): List<ThemeWidget> {
        val cx = if (wing) 31 else 50
        val cy = if (wing) 98 else 96
        val width = if (wing) 62 else 100
        return listOf(
            SafetyPart.CRUISE_LIGHT.node("lamp", "巡航工作灯", cx - 31, 0)
                .copy(condition = "state:cruise_indicator"),
            SafetyPart.CRUISE_RING.node("ring", "巡航速度环", cx - 31, cy - 31)
                .copy(condition = "state:cruise_speed"),
            text("speed", "巡航设定速度", cx - 22, cy - 18, 44, 36, if (wing) 23 else 25, "cruise_speed",
                bold = true, condition = "state:cruise_speed")
                .copy(visual = if (wing) OfficialDial.CRUISE_VALUE else ""),
            text("label", "设定速度说明", 0, 131, width, 24, 15, color = sub,
                format = if (wing) "设定" else "设定 km/h", condition = "state:cruise_speed")
                .copy(visual = if (wing) OfficialDial.CRUISE_LABEL else ""),
        )
    }

    private fun leftWing() = buildList {
        addAll(OfficialDial.items)
        add(TAKEOVER.create("takeover", 380, 376).copy(x = 310, y = 21, zIndex = 0))
        section("cruise", "车辆巡航", 311, 78, 62, 156, cruise(true))
    }

    private fun rightWing() = OfficialEnergy.items

    private fun odometer() = OfficialOdometer.items

    private fun driverAssist() = buildList {
        // A null assist word means no data. A valid word with all bits clear still has content.
        val items = buildList {
            add(panel(DRIVER_ASSIST, 14))
            fun row(x: Int, y: Int, title: String, key: String, vararg colors: StateStyle) {
                add(text("${key}_label", title, x, y + 3, 108, 22, 13, color = sub))
                val value = text(key, "${title}状态", x, y + 22, 108, 24, 16, key, ink, true)
                add(if (colors.isEmpty()) value else value.styles(*colors))
            }
            row(10, 0, "接管提醒", "takeover", state("ge:vehicle.takeover_code:2", red), state("state:takeover", laneBlue))
            row(10, 48, "前碰撞预警", "front_collision", state("eq:vehicle.front_collision_code:6", red),
                *List(4) { state("eq:vehicle.front_collision_code:${it + 1}", warning) }.toTypedArray())
            row(10, 96, "后碰撞预警", "rear_collision", state("state:rear_collision", warning))
            row(10, 144, "车道偏离", "lane_departure", state("eq:vehicle.lane_departure_code:1", red),
                state("eq:vehicle.lane_departure_code:2", warning))
            row(282, 0, "仪表限速", "speed_sign", state("state:speed_limit_flash", warning))
            row(282, 48, "交通信号灯", "traffic_light", state("state:traffic_red", red),
                state("state:traffic_yellow", warning), state("state:traffic_green", green))
            row(282, 96, "变道指示", "lane_change")
            row(282, 144, "记忆领航", "memory_driving", state("eq:vehicle.memory_driving_code:2", laneBlue))
            add(box("center", "前向感知区域", 126, 6, 148, 188, chip, 12))
            add(text("target_label", "前方目标", 145, 8, 110, 23, 14, color = sub))
            add(FRONT_TARGET.create("target", 400, 200).copy(x = 181, y = 30, width = 38, height = 38, zIndex = 0))
            add(text("target_name", "前方目标类型", 144, 68, 112, 27, 19, "front_target", bold = true).styles(
                state("state:target_blue", laneBlue), state("state:target_yellow", warning),
                state("state:target_orange", Colors("#FF9654", "#A84A00")), state("state:target_red", red),
            ))
            add(box("gap", "跟车间距档位", 154, 105, 92, 6, ice, 2).copy(
                binding = "following_gap", max = 4f, condition = "state:following_gap",
                effects = WidgetEffects(shape = ShapeStyle(EffectShape.SEGMENTS, count = 4, gap = 4f)),
            ))
            add(text("gap_label", "跟车间距", 145, 122, 110, 25, 14, color = sub))
            add(text("gap_value", "跟车档位说明", 144, 147, 112, 31, 19, "following_gap",
                bold = true, format = "第 %s 档", condition = "state:following_gap"))
            add(text("gap_blank", "无跟车档位", 144, 147, 112, 31, 19, color = muted,
                format = "—", condition = "missing:vehicle.following_gap"))
            for ((side, x) in mapOf("left" to 133, "right" to 263)) {
                val name = if (side == "left") "左车道线" else "右车道线"
                // Both the type and color must be valid. Never infer steering from a line.
                val colors = listOf(muted, laneBlue, warning, red).mapIndexed { i, c ->
                    state("eq:vehicle.${side}_line_color:$i", c)
                }
                fun line(id: String, y: Int, height: Int, type: Int) =
                    box(id, name, 0, y, 4, height, muted, 2).copy(
                        condition = "eq:vehicle.${side}_line_type:$type",
                        effects = WidgetEffects(states = colors),
                    )
                section(side, name, x, 20, 4, 160, buildList {
                    add(line("solid", 0, 160, 1))
                    repeat(5) { add(line("dashed$it", it * 34, 24, 2)) }
                }, condition = "state:${side}_line")
            }
        }
        section("assist", "辅助驾驶信息", 0, 0, 400, 200, items, condition = "has:vehicle.adas_word_60")
    }
}
