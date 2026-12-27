package org.wulingcluster.theme

import org.json.JSONArray
import org.json.JSONObject
import org.wulingcluster.sdk.StandardVehicleState

/** Stable wire identifiers. Legacy names stay internal to the V1 drawing adapter. */
object Signals {
    val names =
        linkedMapOf(
                "speed_kmh" to "车速",
                "power_kw" to "功率",
                "power_pct" to "功率百分比",
                "soc" to "电量",
                "ev_range" to "纯电续航",
                "fuel_range" to "燃油续航",
                "fuel_bars" to "燃油格数",
                "gear" to "挡位",
                "gear_strip" to "挡位条",
                "trip_km" to "小计里程",
                "odo_km" to "总里程",
                "clock" to "时间",
                "soc_range" to "电量和续航",
                "odo_short" to "总里程含单位",
                "odo_trip" to "里程组合",
                "powertrain_mode" to "驾驶模式",
                "page_label" to "分页标题",
                "media_title" to "歌名",
                "media_artist" to "歌手",
                "media_state" to "播放状态",
                "media_playing" to "正在播放",
                "media_has_track" to "有曲目",
                "media_position_ms" to "播放位置毫秒",
                "media_duration_ms" to "总时长毫秒",
                "media_progress" to "播放进度",
                "media_position_text" to "已播放时间",
                "media_remaining_text" to "剩余时间",
                "media_duration_text" to "总时长文本",
                "media_lyric_prev" to "上一句歌词",
                "media_lyric_current" to "当前歌词",
                "media_lyric_next" to "下一句歌词",
                "drive_mode" to "驾驶模式（中文）",
                "lamp_primary" to "当前灯光",
                "fault_codes" to "故障码位图",
                "fault_active" to "故障位图非零",
            )
            .apply {
                putAll(InstrumentSignals.names)
                listOf("左前", "右前", "左后", "右后").forEachIndexed { i, label ->
                    put("tire_kpa_$i", "${label}胎压")
                    put("tire_temp_$i", "${label}胎温")
                }
            }
    private val ids =
        names.keys.associateWith {
            when (it) {
                "speed_kmh" -> "vehicle.speed"
                "power_kw" -> "vehicle.power"
                "soc" -> "battery.soc"
                "ev_range" -> "battery.range"
                "fuel_range" -> "fuel.range"
                "fuel_bars" -> "fuel.bars"
                "media_title" -> "media.title"
                "media_artist" -> "media.artist"
                "media_state" -> "media.state"
                "media_playing" -> "media.playing"
                "media_has_track" -> "media.has_track"
                "media_position_ms" -> "media.position_ms"
                "media_duration_ms" -> "media.duration_ms"
                "media_progress" -> "media.progress"
                "media_position_text" -> "media.position_text"
                "media_remaining_text" -> "media.remaining_text"
                "media_duration_text" -> "media.duration_text"
                "media_lyric_prev" -> "media.lyric_prev"
                "media_lyric_current" -> "media.lyric_current"
                "media_lyric_next" -> "media.lyric_next"
                "drive_mode" -> "vehicle.drive_mode"
                "lamp_primary" -> "vehicle.lamp_primary"
                "fault_codes" -> "vehicle.fault_codes"
                "fault_active" -> "vehicle.fault_active"
                else -> "vehicle.$it"
            }
        }
    val numeric =
        listOf(
            "speed_kmh",
            "power_pct",
            "power_kw",
            "soc",
            "ev_range",
            "fuel_range",
            "fuel_bars",
            "trip_km",
            "odo_km",
            "media_playing",
            "media_has_track",
            "media_position_ms",
            "media_duration_ms",
            "media_progress",
            "fault_active",
        ) + names.keys.filter { it.startsWith("tire_kpa_") || it.startsWith("tire_temp_") } + InstrumentSignals.numeric

    fun wire(key: String) = ids[key] ?: key

    fun legacy(id: String) = ids.entries.firstOrNull { it.value == id }?.key ?: id

    fun number(key: String, s: StandardVehicleState): Float? =
        when (key) {
            "speed_kmh" -> s.speedKmh.toFloat()
            "power_pct" -> s.powerPct.toFloat()
            "power_kw" -> s.powerKw.toFloat()
            "soc" -> s.soc.toFloat()
            "ev_range" -> s.evRangeKm.toFloat()
            "fuel_range" -> if (s.powertrain == "PHEV") s.fuelRangeKm.toFloat() else null
            "fuel_bars" -> if (s.powertrain == "PHEV") s.fuelBars.toFloat() else null
            "trip_km" -> s.tripKm.toFloat()
            "odo_km" -> s.odoKm.toFloat()
            "media_playing",
            "media_has_track",
            "media_position_ms",
            "media_duration_ms",
            "media_progress" -> ThemeMediaState.number(key)
            "fault_active" -> RuntimeSignals.faultActive(s)
            else -> {
                val i = key.lastOrNull()?.digitToIntOrNull() ?: -1
                when {
                    key.startsWith("tire_kpa_") -> s.tireKpa.getOrNull(i)?.toFloat()
                    key.startsWith("tire_temp_") -> s.tireTempC.getOrNull(i)?.toFloat()
                    else -> InstrumentSignals.number(key, s)
                }
            }
        }
}

object SceneFormat {
    private val metadata =
        listOf("id", "label", "parentId", "locked", "visible", "topSafety", "zIndex")
    private val geometry = listOf("x", "y", "width", "height", "anchor")

    fun encode(node: ThemeWidget): JSONObject {
        val body = node.toJson()
        val meta = JSONObject()
        metadata.forEach { meta.put(it, body.remove(it)) }
        val transform = JSONObject()
        geometry.forEach { transform.put(it, body.remove(it)) }
        body.remove("binding")
        body.remove("condition")
        body.remove("pageFilter")
        val components = JSONArray().put(body)
        if (node.binding.isNotEmpty())
            components.put(
                JSONObject().put("type", "Binding").put("source", Signals.wire(node.binding))
            )
        if (node.condition.isNotEmpty() || node.pageFilter >= 0)
            components.put(
                JSONObject()
                    .put("type", "Visibility")
                    .put("condition", node.condition)
                    .put("page", node.pageFilter)
            )
        return meta.put("transform", transform).put("components", components)
    }

    fun decode(obj: JSONObject): ThemeWidget {
        val flat = JSONObject()
        metadata.forEach { if (obj.has(it)) flat.put(it, obj.get(it)) }
        val t = obj.getJSONObject("transform")
        geometry.forEach { flat.put(it, t.opt(it) ?: 0) }
        val components = obj.getJSONArray("components")
        val seen = mutableSetOf<String>()
        for (i in 0 until components.length()) {
            val c = components.getJSONObject(i)
            val type = c.getString("type")
            require(seen.add(type)) { "组件重复 $type" }
            when (type) {
                "Binding" -> flat.put("binding", Signals.legacy(c.getString("source")))
                "Visibility" ->
                    flat
                        .put("condition", c.optString("condition"))
                        .put("pageFilter", c.optInt("page", -1))
                else -> {
                    require(!flat.has("type") && WidgetType.entries.any { it.name == type }) {
                        "不支持的绘制组件 $type"
                    }
                    c.keys().forEach { key ->
                        require(
                            key !in metadata &&
                                key !in geometry &&
                                key !in listOf("binding", "condition", "pageFilter")
                        )
                        flat.put(key, c.get(key))
                    }
                }
            }
        }
        require(flat.getString("id").isNotBlank())
        return ThemeWidget.fromJson(flat)
    }
}

data class TargetProfile(
    val id: String,
    val width: Int,
    val height: Int,
    val pages: List<Int>,
    val lamps: Map<String, String>,
    val signals: Set<String> = Signals.names.keys.map(Signals::wire).toSet(),
) {
    init {
        require(
            width in 32..4096 &&
                height in 32..2160 &&
                width % 2 == 0 &&
                height % 2 == 0 &&
                pages.isNotEmpty()
        )
    }
}

fun ThemeWidget.matches(state: StandardVehicleState) = VisibilityRule(this).matches(state)

internal fun ThemeWidget.lampVisible(s: StandardVehicleState): Boolean =
    (type != WidgetType.LAMP && type != WidgetType.IMAGE) ||
        lampKey.isBlank() ||
        lampKey == "ALL_STRIP" ||
        lampKey == "turn_left" ||
        lampKey == "turn_right" ||
        s.hasLamp(lampKey)

internal fun ThemeWidget.pickableAt(px: Float, py: Float): Boolean =
    !locked &&
        type != WidgetType.GROUP &&
        type != WidgetType.VIDEO_SLOT &&
        px >= x &&
        py >= y &&
        px < x + width &&
        py < y + height

/** Scene nodes use local coordinates. Only this projection produces screen coordinates. */
class Scene(val theme: ThemePackage) {
    val nodes = theme.widgets.associateBy { it.id }
    val children = theme.widgets.groupBy { it.parentId }
    private val rules = theme.widgets.associate { it.id to VisibilityRule(it) }
    private val lineage = mutableMapOf<String, List<ThemeWidget>>()
    val world = linkedMapOf<String, ThemeWidget>()
    val ordered: List<ThemeWidget>

    init {
        val m = theme.manifest
        require(m.width in 32..4096 && m.height in 32..2160 && m.minRuntime <= 2)
        require(nodes.size == theme.widgets.size && "" !in nodes && nodes.size <= 1000) {
            "节点标识重复或数量超限"
        }
        fun visit(parent: ThemeWidget?, path: List<ThemeWidget>) {
            for (n in children[parent?.id.orEmpty()].orEmpty()) {
                require(
                    (n.type == WidgetType.INSTRUMENT) == (n.component != null) &&
                        path.size < 32 &&
                        n.width in 1..8192 &&
                        n.height in 1..8192 &&
                        n.x in -16384..16384 &&
                        n.y in -16384..16384 &&
                        n.anchor in 0..8 &&
                        n.opacity in 0..100 &&
                        n.fontSize in 1f..512f &&
                        n.stroke in 0.1f..512f &&
                        n.min.isFinite() &&
                        n.max.isFinite() &&
                        n.arcStart.isFinite() &&
                        n.arcSweep.isFinite() &&
                        n.precision in -1..4 &&
                        n.cornerRadius in 0f..4096f &&
                        n.format.length <= 512 &&
                        n.dynamic.length <= 64 &&
                        n.borderOpacity in 0..100 &&
                        n.borderWidth in 0f..64f
                ) {
                    "节点属性无效：${n.label}"
                }
                val w =
                    n.copy(
                        x =
                            (parent?.x ?: 0) +
                                n.x +
                                ((parent?.width ?: m.width) - n.width) * (n.anchor % 3) / 2,
                        y =
                            (parent?.y ?: 0) +
                                n.y +
                                ((parent?.height ?: m.height) - n.height) * (n.anchor / 3) / 2,
                        visible = n.visible && parent?.visible != false,
                        locked = n.locked || parent?.locked == true,
                        topSafety = n.topSafety || parent?.topSafety == true,
                        opacity = n.opacity * (parent?.opacity ?: 100) / 100,
                    )
                world[n.id] = w
                lineage[n.id] = path + n
                visit(w, path + n)
            }
        }
        visit(null, emptyList())
        require(world.size == nodes.size) { "父节点不存在或层级循环" }
        ordered =
            theme.widgets
                .map { world.getValue(it.id) }
                .sortedWith(compareBy<ThemeWidget> { it.topSafety }.thenBy { it.zIndex })
    }

    fun ancestors(id: String) = lineage.getValue(id).dropLast(1)

    fun isChild(id: String, parent: String) = ancestors(id).any { it.id == parent }

    internal fun rulesFor(id: String): List<VisibilityRule> =
        lineage.getValue(id).map { rules.getValue(it.id) }

    fun shown(w: ThemeWidget, s: StandardVehicleState): Boolean =
        w.opacity > 0 &&
            lineage.getValue(w.id).all { rules.getValue(it.id).matches(s) } &&
            w.lampVisible(s)

    fun hits(x: Float, y: Float, state: StandardVehicleState) =
        ordered.asReversed().filter { it.pickableAt(x, y) && shown(it, state) }

    fun problems(target: TargetProfile, clipDecorations: Boolean = false): List<String> =
        buildList {
            val m = theme.manifest
            if (m.width * target.height != target.width * m.height)
                add("画布比例与 ${target.width}×${target.height} 不符")
            val available = target.signals + target.lamps.keys.map { "lamp.$it" }
            m.requiredSignals.filterNot(available::contains).forEach { add("缺少必需信号 $it") }
            val slots = mutableSetOf<String>()
            for (w in ordered) {
                if (!w.visible) continue
                val title = w.label
                if (
                    w.type != WidgetType.GROUP &&
                        !(clipDecorations &&
                            !w.topSafety &&
                            w.lampKey.isEmpty() &&
                            w.binding.isEmpty() &&
                            w.type in
                                listOf(WidgetType.IMAGE, WidgetType.BACKGROUND, WidgetType.TEXT)) &&
                        (w.x < 0 || w.y < 0 || w.x + w.width > m.width || w.y + w.height > m.height)
                )
                    add("$title 超出画布")
                val arg = w.condition.substringAfter(':')
                val valid =
                    when (w.condition.substringBefore(':')) {
                        "on",
                        "off" -> arg in target.lamps
                        "lt",
                        "gt" ->
                            Signals.legacy(arg.substringBefore(':')) in Signals.numeric &&
                                arg.substringBefore(':') in available &&
                                arg.substringAfter(':').toFloatOrNull()?.isFinite() == true
                        "gear" -> arg in listOf("P", "R", "N", "D")
                        "powertrain" -> arg in listOf("EV", "PHEV")
                        else -> w.condition in listOf("", "night", "day") || w.condition in InstrumentSignals.conditions
                    }
                if (!valid) add("$title 显示条件无效")
                if (w.type == WidgetType.GROUP) continue
                if (w.pageFilter >= 0 && w.pageFilter !in target.pages) add("$title 分页不可用")
                if (w.binding.isNotEmpty() && Signals.wire(w.binding) !in available)
                    add("$title 缺少信号 ${w.binding}")
                if (w.component == ClusterComponent.POWER_RAIL && w.binding !in listOf("", "power_pct"))
                    add("$title 双向功率条仅支持功率百分比")
                val customIndicator = w.component == ClusterComponent.INDICATOR
                if (customIndicator && w.lampKey in listOf("", "ALL_STRIP")) add("$title 请选择单个指示灯")
                if (w.lampKey !in listOf("", "ALL_STRIP") && w.lampKey !in target.lamps &&
                    !(customIndicator && w.lampKey == "hv"))
                    add("$title 缺少指示灯 ${w.lampKey}")
                if (
                    w.type == WidgetType.VIDEO_SLOT &&
                        (w.slotName.isBlank() || !slots.add(w.slotName))
                )
                    add("$title 槽名为空或重复")
                if (
                    (w.type in listOf(WidgetType.PROGRESS_BAR, WidgetType.ARC_GAUGE) || w.component?.isMeter == true) &&
                        (w.min >= w.max || w.binding !in Signals.numeric)
                )
                    add("$title 数值范围或绑定无效")
                if (w.type == WidgetType.IMAGE && w.assetDark.isBlank() && w.assetLight.isBlank())
                    add("$title 尚未选图")
            }
            if (
                ordered.none { w ->
                    w.type == WidgetType.TEXT &&
                        w.binding == "speed_kmh" &&
                        w.topSafety &&
                        w.opacity > 0 &&
                        w.format.contains("%s") &&
                        listOf(w.colorDark, w.colorLight).none {
                            it.startsWith("#00") && it.length == 9
                        } &&
                        lineage.getValue(w.id).all {
                            it.visible && it.condition.isEmpty() && it.pageFilter < 0
                        }
                }
            )
                add("请保留常显、视频置顶的车速数字")
        }
}

fun ThemePackage.forDisplay(target: TargetProfile): ThemePackage {
    val source = variant(target.id)
    val errors = source.scene.problems(target, clipDecorations = true)
    require(errors.isEmpty()) { errors.take(4).joinToString(" · ") }
    if (source.manifest.width == target.width && source.manifest.height == target.height)
        return source
    val k = target.width.toFloat() / source.manifest.width
    return source
        .copy(
            manifest = source.manifest.copy(width = target.width, height = target.height),
            widgets =
                source.widgets.map {
                    it.copy(
                        x = (it.x * k).toInt(),
                        y = (it.y * k).toInt(),
                        width = (it.width * k).toInt().coerceAtLeast(1),
                        height = (it.height * k).toInt().coerceAtLeast(1),
                        fontSize = it.fontSize * k,
                        stroke = it.stroke * k,
                        cornerRadius = it.cornerRadius * k,
                    )
                },
        )
        .also { it.scene }
}
