package org.wulingcluster.theme

import org.json.JSONArray
import org.json.JSONObject

/** 动态组件 key：[ThemeWidget.dynamic] 取这些值时由运行时实时内容绘制，而不是静态素材。 */
const val DYNAMIC_COVER = "media.cover"
const val DYNAMIC_COVER_AMBIENT = "media.cover_ambient"

enum class WidgetType {
    GROUP,
    BACKGROUND, // 全屏或区域背景（支持图片或渐变）
    IMAGE, // 静态/主题切换图片（如原厂左右装饰弧、车模）
    TEXT, // 动态数据文本（车速/功率/SOC/挡位/里程/时钟/胎压）
    ARC_GAUGE, // 圆弧仪表（车速弧、功率正负双向弧）
    PROGRESS_BAR, // 进度条（SOC 电池条、燃油条）
    LAMP, // 指示灯/故障灯（支持原厂 PNG 或内置色块徽章、可选闪烁）
    PAGE_CARD, // 分页内容区（随 curPage 切换 5 页内容）
    VIDEO_SLOT, // 外部第三方视频合成槽位占位（声明默认位置/尺寸/圆角/Z序）
    INSTRUMENT, // 可移植的仪表组件，由 component 指定
}

data class ThemeWidget(
    val id: String,
    val label: String,
    val type: WidgetType,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val zIndex: Int = 10,
    val visible: Boolean = true,
    val binding: String =
        "", // 如 speed_kmh, power_pct, power_kw, soc, gear, odo_km, trip_km, clock, ev_range,
            // fuel_range, tire_kpa_0..3
    val format: String = "%s", // 显示格式化，如 "%s km/h"
    val assetDark: String = "", // 相对主题根目录路径，如 "assets/Bg_1.png"
    val assetLight: String = "", // 如 "assets/Bg_2.png"
    val fontPath: String = "", // 如 "fonts/Montserrat_Semi_Bold.ttf"
    val fontSize: Float = 24f,
    val bold: Boolean = false,
    val align: String = "center", // left / center / right
    val colorDark: String = "#E8EDF4",
    val colorLight: String = "#080D11",
    val accentColor: String = "#2F7CF6",
    val lampKey: String = "", // 绑定故障/状态灯 key，如 abs_fault / turn_left
    val blinkMs: Int = 0, // >0 时闪烁周期（如转向灯 420ms）
    val pageFilter: Int = -1, // >=0 时仅在该分页号显示
    val slotName: String = "", // VIDEO_SLOT 名称，如 "center"
    val cornerRadius: Float = 14f,
    val topSafety: Boolean = false, // true 时渲染在外部视频层之上（安全护栏层）
    val parentId: String = "",
    val locked: Boolean = type == WidgetType.BACKGROUND,
    val anchor: Int = 0, // 0..8 left/top through right/bottom, in parent
    val opacity: Int = 100,
    val imageFit: String = "stretch",
    val condition: String = "",
    val min: Float = if (binding == "power_pct") -100f else 0f,
    val max: Float = if (binding == "speed_kmh") 180f else 100f,
    val arcStart: Float = 138f,
    val arcSweep: Float = 264f,
    val stroke: Float = 12f,
    val reverse: Boolean = false,
    val precision: Int = -1,
    val overflow: String = "fit",
    val component: ClusterComponent? = null,
    val modeTint: Boolean = false,
    /** 自绘视觉扩展 key（如 nav.fullbleed）；空则回退 [ClusterComponent.defaultVisualKey]。 */
    val visual: String = "",
    /** 自绘视觉参数 JSON 文本（节点 params 组件字段），缺省保持既有画面。 */
    val params: String = "",
    /**
     * 运行时动态内容 key：
     * - `media.cover`：IMAGE 取当前曲目实时封面，无封面时回退静态素材；
     * - `media.cover_ambient`：BACKGROUND 由当前封面实时派生模糊氛围底图（含随播放漂移的光晕），无封面时回退静态素材。
     * 空串为普通静态组件。
     */
    val dynamic: String = "",
    /** 玻璃卡片描边（BACKGROUND）：夜间/日间颜色、不透明度 0..100、线宽（<=0 不描边）。 */
    val borderColorDark: String = "#FFFFFF",
    val borderColorLight: String = "#000000",
    val borderOpacity: Int = 20,
    val borderWidth: Float = 0f,
    /** 本地壁纸样式。缺省时完整保留旧版背景和图片适配行为。 */
    val wallpaper: Wallpaper? = null,
    val effects: WidgetEffects? = null,
) {
    /** 解析一次复用：热路径不重复解析 JSON。 */
    val paramsValue: ThemeVisualParams by lazy(LazyThreadSafetyMode.NONE) { ThemeVisualParams(params) }

    val carSkin: CarSkin? = if (component == ClusterComponent.CAR) CarSkin.parse(params) else null

    fun toJson(): JSONObject =
        JSONObject().apply {
            put("id", id)
            put("label", label)
            put("type", type.name)
            put("x", x)
            put("y", y)
            put("width", width)
            put("height", height)
            put("zIndex", zIndex)
            put("visible", visible)
            put("binding", binding)
            put("format", format)
            put("assetDark", assetDark)
            put("assetLight", assetLight)
            put("fontPath", fontPath)
            put("fontSize", fontSize.toDouble())
            put("bold", bold)
            put("align", align)
            put("colorDark", colorDark)
            put("colorLight", colorLight)
            put("accentColor", accentColor)
            put("lampKey", lampKey)
            put("blinkMs", blinkMs)
            put("pageFilter", pageFilter)
            put("slotName", slotName)
            put("cornerRadius", cornerRadius.toDouble())
            put("topSafety", topSafety)
            put("parentId", parentId)
            put("locked", locked)
            put("anchor", anchor)
            put("opacity", opacity)
            put("imageFit", imageFit)
            put("condition", condition)
            put("min", min.toDouble())
            put("max", max.toDouble())
            put("arcStart", arcStart.toDouble())
            put("arcSweep", arcSweep.toDouble())
            put("stroke", stroke.toDouble())
            put("reverse", reverse)
            put("precision", precision)
            put("overflow", overflow)
            component?.let { put("component", it.name) }
            if (modeTint) put("modeTint", true)
            if (visual.isNotBlank()) put("visual", visual)
            if (params.isNotBlank()) {
                val parsed = runCatching { JSONObject(params) }.getOrNull()
                put("params", parsed ?: params)
            }
            if (dynamic.isNotBlank()) put("dynamic", dynamic)
            wallpaper?.let { put("wallpaper", it.toJson()) }
            effects?.let { put("effects", it.toJson()) }
            if (borderWidth > 0f) {
                put("borderColorDark", borderColorDark)
                put("borderColorLight", borderColorLight)
                put("borderOpacity", borderOpacity)
                put("borderWidth", borderWidth.toDouble())
            }
        }

    companion object {
        private fun readMax(o: JSONObject): Float {
            val binding = o.optString("binding")
            val max = o.optDouble("max", if (binding == "speed_kmh") 180.0 else 100.0)
            // 早期主题把油量默认量程 0..8 写入了布局。保留其他自定义量程。
            if (binding == "fuel_bars" && o.optDouble("min", 0.0) == 0.0 && max == 8.0) return 100f
            return max.toFloat()
        }

        fun fromJson(o: JSONObject): ThemeWidget =
            ThemeWidget(
                id = o.optString("id", "w_${System.nanoTime()}"),
                label = o.optString("label", o.optString("id", "组件")),
                type = WidgetType.valueOf(o.getString("type")),
                x = o.optInt("x", 0),
                y = o.optInt("y", 0),
                width = o.optInt("width", 100),
                height = o.optInt("height", 40),
                zIndex = o.optInt("zIndex", 10),
                visible = o.optBoolean("visible", true),
                binding = o.optString("binding", ""),
                format = o.optString("format", "%s"),
                assetDark = o.optString("assetDark", ""),
                assetLight = o.optString("assetLight", ""),
                fontPath = o.optString("fontPath", ""),
                fontSize = o.optDouble("fontSize", 24.0).toFloat(),
                bold = o.optBoolean("bold", false),
                align = o.optString("align", "center"),
                colorDark = o.optString("colorDark", "#E8EDF4"),
                colorLight = o.optString("colorLight", "#080D11"),
                accentColor = o.optString("accentColor", "#2F7CF6"),
                lampKey = o.optString("lampKey", ""),
                blinkMs = o.optInt("blinkMs", 0),
                pageFilter = o.optInt("pageFilter", -1),
                slotName = o.optString("slotName", ""),
                cornerRadius = o.optDouble("cornerRadius", 14.0).toFloat(),
                topSafety = o.optBoolean("topSafety", false),
                parentId = o.optString("parentId"),
                locked = o.optBoolean("locked", o.optString("type") == "BACKGROUND"),
                anchor = o.optInt("anchor", 0),
                opacity = o.optInt("opacity", 100),
                imageFit = o.optString("imageFit", "stretch"),
                condition = o.optString("condition"),
                min =
                    o.optDouble("min", if (o.optString("binding") == "power_pct") -100.0 else 0.0)
                        .toFloat(),
                max = readMax(o),
                arcStart = o.optDouble("arcStart", 138.0).toFloat(),
                arcSweep = o.optDouble("arcSweep", 264.0).toFloat(),
                stroke = o.optDouble("stroke", 12.0).toFloat(),
                reverse = o.optBoolean("reverse"),
                precision = o.optInt("precision", -1),
                overflow = o.optString("overflow", "legacy"),
                component = if (o.has("component")) ClusterComponent.valueOf(o.getString("component")) else null,
                modeTint = o.optBoolean("modeTint"),
                visual = o.optString("visual", ""),
                params = rawParams(o.opt("params")),
                dynamic = o.optString("dynamic", ""),
                effects = if (o.has("effects")) parseWidgetEffects(o.getJSONObject("effects")) else null,
                wallpaper = if (o.has("wallpaper")) Wallpaper.fromJson(o.getJSONObject("wallpaper")) else null,
                borderColorDark = o.optString("borderColorDark", "#FFFFFF"),
                borderColorLight = o.optString("borderColorLight", "#000000"),
                borderOpacity = o.optInt("borderOpacity", 20),
                borderWidth = o.optDouble("borderWidth", 0.0).toFloat(),
            )

        private fun rawParams(value: Any?): String = when (value) {
            null, JSONObject.NULL, "" -> ""
            is JSONObject -> value.toString()
            // Legacy writers nested an encoded JSON object in a string. Parse it
            // with the same limits as the rest of the archive before use.
            is String -> parseThemeJson(value).toString()
            else -> throw IllegalArgumentException("主题参数须为 JSON 对象")
        }
    }
}

data class ThemeManifest(
    val id: String,
    val name: String,
    val description: String = "",
    val modelId: String = "F510S",
    val width: Int = 1280,
    val height: Int = 480,
    val author: String = "五菱车友",
    val version: String = "1.0.0",
    val builtIn: Boolean = false,
    val requiredSignals: List<String> = emptyList(),
    val schemaVersion: Int = 2,
    val minRuntime: Int = 2,
    val variants: Map<String, String> = emptyMap(),
    // Empty means an older, undeclared model list. A published “全部” is a snapshot
    // of specific model IDs, so it never promises support for future instruments.
    val supportedModels: List<String> = emptyList(),
    val minAppVersionCode: Int = 1,
    val minAppVersionName: String = "",
    val thirdPartyNotices: List<String> = emptyList(),
) {
    fun checkCompatibility(model: String, appVersionCode: Long) {
        require(schemaVersion in 1..2 && minRuntime in 1..SUPPORTED_RUNTIME) { "请升级仪表基座，当前不支持该主题格式" }
        require(minAppVersionCode in 1..appVersionCode) {
            val version = minAppVersionName.ifBlank { "内部版本 $minAppVersionCode" }
            "此主题需要仪表基座 $version 或更高版本"
        }
        if (model !in listOf("", "auto", "MULTI_XG10") && supportedModels.isNotEmpty()) {
            require(model in supportedModels) { "此主题不支持 $model，适用车型为 ${supportedModels.joinToString()}" }
        }
    }

    fun toJson(): JSONObject =
        JSONObject().apply {
            put("id", id)
            put("name", name)
            put("description", description)
            put("modelId", modelId)
            put("width", width)
            put("height", height)
            put("author", author)
            put("version", version)
            put("schemaVersion", 2)
            put("minRuntime", minRuntime)
            put("requiredSignals", JSONArray(requiredSignals))
            put("variants", JSONObject(variants))
            if (supportedModels.isNotEmpty()) put("supportedModels", JSONArray(supportedModels))
            put("minAppVersionCode", minAppVersionCode)
            put("minAppVersionName", minAppVersionName)
            if (thirdPartyNotices.isNotEmpty()) put("thirdPartyNotices", JSONArray(thirdPartyNotices))
        }

    companion object {
        const val SUPPORTED_RUNTIME = 5

        fun fromJson(o: JSONObject): ThemeManifest {
            fun strings(key: String, maxCount: Int): List<String> {
                if (!o.has(key)) return emptyList()
                val array = o.getJSONArray(key)
                require(array.length() <= maxCount) { "$key 数量超限" }
                return List(array.length()) {
                    requireNotNull(array.get(it) as? String) { "$key 必须是文本列表" }
                }
            }
            fun number(key: String, fallback: Int): Int {
                if (!o.has(key)) return fallback
                val n = o.get(key)
                require(n is Number && n.toString().toIntOrNull() != null) { "$key 必须是整数" }
                return n.toInt()
            }
            val models = strings("supportedModels", 32)
            val modelKey = Regex("[A-Za-z0-9_-]{1,64}")
            require(models.distinct().size == models.size && models.all(modelKey::matches)) { "适用车型无效" }
            val variants = if (o.has("variants")) o.getJSONObject("variants") else JSONObject()
            require(variants.length() <= 32) { "车型布局过多" }
            return ThemeManifest(
                id = o.optString("id", "custom_theme"),
                name = o.optString("name", "自定义主题"),
                description = o.optString("description", ""),
                modelId = o.optString("modelId", "F510S"),
                width = number("width", 1280),
                height = number("height", 480),
                author = o.optString("author", "user"),
                version = o.optString("version", "1.0.0"),
                schemaVersion = number("schemaVersion", 1),
                minRuntime = number("minRuntime", 1),
                requiredSignals = strings("requiredSignals", 512),
                variants = variants.keys().asSequence().associateWith { key ->
                    val path = variants.getString(key)
                    require(modelKey.matches(key) && path.startsWith("variants/") && path.endsWith(".json")) {
                        "车型布局引用无效"
                    }
                    path
                },
                supportedModels = models,
                minAppVersionCode = number("minAppVersionCode", 1),
                minAppVersionName = o.optString("minAppVersionName", ""),
                thirdPartyNotices = strings("thirdPartyNotices", 64),
            ).also { m ->
                require(m.minAppVersionCode >= 1 && m.version.length <= 64 && m.minAppVersionName.length <= 64 &&
                    m.name.length <= 256 && m.author.length <= 256 && m.description.length <= 8192 &&
                    m.modelId.length <= 64 && m.requiredSignals.all { it.length <= 128 }) { "主题清单信息无效" }
            }
        }
    }
}

val THEME_WORK_VERSION_REGEX = Regex("""(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3})){2}""")

/** 递增三段主题版本号末位（如 1.0.0 -> 1.0.1），用于同 ID 覆盖时给出默认新版本。 */
fun nextThemeVersion(version: String): String {
    val clean = version.trim()
    if (!THEME_WORK_VERSION_REGEX.matches(clean)) {
        return if (clean == "1.0.1") "1.0.2" else "1.0.1"
    }
    val current = clean.split('.').fold(0L) { acc, part -> acc * 10000L + part.toLong() }
    val max = 9999_9999_9999L
    if (current >= max) return "1.0.0"
    val next = current + 1L
    return "${next / 100000000L}.${next / 10000L % 10000L}.${next % 10000L}"
}

/** A store may rename a release but may not expand the package's declared compatibility. */
internal fun ThemeManifest.catalogueVersion(
    release: String, models: List<String>, code: Int, displayName: String,
): ThemeManifest {
    require(THEME_WORK_VERSION_REGEX.matches(release)) {
        "主题版本须为三段数字，如 1.0.0"
    }
    require(code > 0 && displayName.length <= 64) { "最低基座版本无效" }
    val targets = when {
        supportedModels.isEmpty() -> models
        models.isEmpty() -> supportedModels
        else -> supportedModels.filter { it in models }.also {
            require(it.isNotEmpty()) { "主题包适用车型与仓库记录不符" }
        }
    }
    val merged = copy(
        version = release, supportedModels = targets,
        minAppVersionCode = maxOf(minAppVersionCode, code),
        minAppVersionName = if (code > minAppVersionCode) displayName else minAppVersionName,
    )
    return ThemeManifest.fromJson(merged.toJson())
}

data class ThemePackage(
    val manifest: ThemeManifest,
    val widgets: List<ThemeWidget>,
    val rootDirPath: String = "", // 空表示纯内存内置主题，否则为解压目录路径
    // Editor-only group markers. The layout itself is always a complete, portable scene.
    val componentRoots: Set<String> = emptySet(),
    val componentDesign: Map<String, ComponentDesign> = emptyMap(),
) {
    val scene by lazy { Scene(this) }
    // Static component instances are a view of the authored document. Keep their generated
    // child IDs out of the editor, files and undo history. A copy gets its own projection.
    internal val renderLayout by lazy { OfficialTemplates.renderLayout(this) }
    val components by lazy { widgets.mapNotNull { it.component }.toSet() }
    val usesNavigationWidgets by lazy {
        components.any { it.group == ComponentGroup.NAV } ||
            widgets.any { w -> w.binding.isNavBinding || VisibilityRule(w).key.isNavBinding ||
                w.effects?.sources?.any { it.isNavBinding } == true ||
                w.wallpaper?.rules?.any { it.whenKey.substringBefore('+') in listOf("navigation", "cruise") } == true }
    }
    internal val usesRuntimeBindings by lazy {
        widgets.any { it.binding.isRuntimeBinding || VisibilityRule(it).key.isRuntimeBinding ||
            it.effects?.sources?.any { key -> key.isRuntimeBinding } == true }
    }
    val usesNavBay by lazy {
        ClusterComponent.NAV_BAY in components || widgets.any {
            VisibilityRule(it).key.isBayBinding || it.binding.isBayBinding ||
                it.effects?.sources?.any { key -> key.isBayBinding } == true
        }
    }
    val usesOfficialWidgets by lazy {
        usesNavBay || components.any { it.isOfficialWing || it.isOfficialRoad } ||
            widgets.any { it.isWingLeaf || it.colorRole != null }
    }
    val usesRoadWidgets by lazy { components.any { it.usesRoad } }
    /** 包含驻车充电文字的自制组件，独立于高德桥接与官方顶栏能力。 */
    val usesRoadMessageWidgets by lazy {
        components.any {
            it == ClusterComponent.NAVIGATION || it == ClusterComponent.NAV_LANES ||
                it == ClusterComponent.ASSIST_ROAD || it == ClusterComponent.ROAD_MESSAGES
        }
    }
    val usesMusicWidgets by lazy {
        components.any { it.group == ComponentGroup.MEDIA } ||
            widgets.any { it.binding.isMediaBinding || VisibilityRule(it).key.isMediaBinding ||
                it.effects?.sources?.any { key -> key.isMediaBinding } == true }
    }
    /** 使用实时封面派生的氛围底图（播放期间需要持续动画重绘）。 */
    val usesMediaAmbient by lazy { widgets.any { it.dynamic == DYNAMIC_COVER_AMBIENT } }
    /** 使用实时曲目封面。 */
    val usesMediaCover by lazy { widgets.any { it.dynamic == DYNAMIC_COVER } }

    // A copied preview retains the old background ID. Once it uses editable instruments
    // its V2 scene must be drawn, otherwise the fullscreen renderer drops the new nodes.
    internal val fullscreenPreview by lazy {
        manifest.id == BuiltInPresets.F510S_ALL_ICONS_PREVIEW_ID ||
            (widgets.any { it.id == BuiltInPresets.F510S_PREVIEW_BODY_ID } &&
                widgets.none { it.component != null || it.modeTint || it.effects != null ||
                    it.binding in InstrumentSignals.names || '.' in it.binding || it.condition in InstrumentSignals.conditions ||
                    VisibilityRule(it).key.any { ch -> ch == '.' || ch == ':' } ||
                    VisibilityRule(it).key in InstrumentSignals.numeric
                })
    }

    // Derived state belongs only to this immutable package. Editing/copying or exporting
    // never carries a previous device's projection into the new document.
    @Volatile internal var baked: BakedScene? = null

    fun findVideoSlot(slotName: String = "center"): ThemeWidget? =
        scene.ordered.firstOrNull {
            it.type == WidgetType.VIDEO_SLOT &&
                it.visible &&
                (slotName.isEmpty() || it.slotName == slotName)
        }

    fun toLayoutJson(): JSONObject =
        JSONObject()
            .put(
                "nodes",
                JSONArray().also { array -> widgets.forEach { array.put(SceneFormat.encode(it)) } },
            )

    companion object {
        fun parseWidgets(layout: JSONObject, version: Int): List<ThemeWidget> {
            require(version in 1..2) { "不支持主题格式 v$version" }
            val arr = layout.getJSONArray(if (version == 1) "widgets" else "nodes")
            require(arr.length() <= 1000) { "节点数量超限" }
            return List(arr.length()) {
                val obj = arr.getJSONObject(it)
                if (version == 1) ThemeWidget.fromJson(obj) else SceneFormat.decode(obj)
            }
        }
    }
}
