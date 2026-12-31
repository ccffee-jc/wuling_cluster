package org.wulingcluster.theme

import org.json.JSONArray
import org.json.JSONObject
import org.wulingcluster.sdk.StandardVehicleState

/** Ordered overrides, followed by the optional default. No match keeps the legacy background. */
data class Wallpaper(val rules: List<WallpaperRule>, val decorations: Boolean = true) {
    init {
        require(rules.map { it.whenKey }.distinct().size == rules.size) { "壁纸条件重复" }
        require(rules.dropLast(1).none { it.whenKey == "default" }) { "默认壁纸须置于末尾" }
    }

    internal fun match(state: StandardVehicleState, dark: Boolean, navigating: Boolean, cruising: Boolean = false): WallpaperRule? =
        rules.firstOrNull { it.matches(state, dark, navigating, cruising) }

    fun resolve(state: StandardVehicleState, dark: Boolean, navigating: Boolean, cruising: Boolean = false): WallpaperStyle? =
        match(state, dark, navigating, cruising)?.style

    internal val styles get() = rules.flatMap { it.styles }

    internal fun toJson() = JSONObject()
        .put("decorations", decorations)
        .put("rules", JSONArray().apply {
            for (rule in rules) put(JSONObject().put("whenKey", rule.whenKey).put("style", rule.style.toJson()).apply {
                if (rule.additionalStyles.isNotEmpty()) {
                    put("additionalStyles", JSONArray().apply { rule.additionalStyles.forEach { put(it.toJson()) } })
                }
                if (rule.intervalSeconds != 10) put("intervalSeconds", rule.intervalSeconds)
            })
        })

    companion object {
        internal fun fromJson(o: JSONObject): Wallpaper {
            val a = o.getJSONArray("rules")
            require(a.length() <= 30) { "壁纸规则过多" }
            val rules = List(a.length()) { i ->
                val rule = a.getJSONObject(i)
                val more = if (rule.has("additionalStyles")) rule.getJSONArray("additionalStyles") else null
                val count = more?.length() ?: 0
                require(count < WallpaperRule.MAX_ITEMS) { "单个场景最多轮播 20 项" }
                WallpaperRule(rule.getString("whenKey"), WallpaperStyle.fromJson(rule.getJSONObject("style")),
                    List(count) { WallpaperStyle.fromJson(checkNotNull(more).getJSONObject(it)) },
                    if (rule.has("intervalSeconds")) rule.getInt("intervalSeconds") else 10)
            }
            return Wallpaper(rules, o.optBoolean("decorations", true))
        }
    }
}

/** The first item is also the still preview and the fallback for single-image readers. */
data class WallpaperRule(
    val whenKey: String = "default",
    val style: WallpaperStyle = WallpaperStyle(),
    val additionalStyles: List<WallpaperStyle> = emptyList(),
    val intervalSeconds: Int = 10,
) {
    companion object { const val MAX_ITEMS = 20 }

    val styles = listOf(style) + additionalStyles
    private val condition = whenKey.substringBefore('+')
    private val light = whenKey.substringAfter('+', "")
    init {
        require(styles.size <= MAX_ITEMS && intervalSeconds in 5..3600) { "壁纸轮播数量或间隔无效" }
        require(whenKey in setOf("default", "day", "night") ||
            (condition in setOf("parked", "driving", "charging", "navigation", "cruise", "eco", "eco_plus", "normal", "sport") &&
                (whenKey == condition || light == "day" || light == "night"))) { "未知壁纸条件 $whenKey" }
    }

    internal fun matches(s: StandardVehicleState, dark: Boolean, navigating: Boolean, cruising: Boolean = false): Boolean {
        if ((dark && light == "day") || (!dark && light == "night")) return false
        return when (condition) {
            "default" -> true
            "night" -> dark
            "day" -> !dark
            "navigation" -> navigating
            "cruise" -> cruising
            "parked" -> s.gearValid && s.gear == "P" && s.speedKmh == 0
            // D/R 在信号灯前短停时保留行驶壁纸，避免起停频繁重启解码。
            "driving" -> s.speedKmh > 0 || (s.gearValid && (s.gear == "D" || s.gear == "R"))
            "charging" -> s.gearValid && s.gear == "P" && s.speedKmh == 0 &&
                (s.faultPopupId == NavRoadMessages.chargingId(s.modelId) || s.driverAssist?.chargingPage == 3 ||
                    (s.driverAssist?.chargingPage != 4 && s.hasLamp("charging_status")))
            "eco" -> s.driveModeDisplay == DriveModeDisplay.ECO
            "eco_plus" -> s.driveModeDisplay == DriveModeDisplay.ECO_PLUS
            "normal" -> s.driveModeDisplay == DriveModeDisplay.STANDARD
            "sport" -> s.driveModeDisplay == DriveModeDisplay.SPORT
            else -> false
        }
    }
}

private val wallpaperColor = Regex("#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")
internal fun isWallpaperVideo(path: String) = path.startsWith("videos/") && path.endsWith(".mp4", true)
internal fun isThemeImage(path: String) =
    path.startsWith("assets/") && path.substringAfterLast('.').lowercase() in themeImageExtensions

/** Original assets are never rewritten. Offsets are normalized so they survive a change of screen size. */
data class WallpaperStyle(
    val kind: String = "image",
    val asset: String = "",
    val poster: String = "",
    val color: String = "#101820",
    val endColor: String = "#253442",
    val fit: String = "crop",
    val zoom: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val rotation: Int = 0,
    val flipX: Boolean = false,
    val flipY: Boolean = false,
    val dim: Int = 0,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val temperature: Int = 0,
    val hue: Int = 0,
    val blur: Int = 0,
    val opacity: Int = 100,
    val vignette: Int = 0,
    val overlay: String = "#000000",
    val overlayOpacity: Int = 0,
    val shade: String = "none",
    val shadeAmount: Int = 0,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val speed: Float = 1f,
    val fps: Int = 15,
    val loop: Boolean = true,
) {
    init {
        require(kind in setOf("image", "video", "solid", "gradient") &&
            fit in setOf("crop", "fit", "stretch", "center")) { "壁纸类型或适配方式无效" }
        require(zoom in 1f..5f && offsetX in -1f..1f && offsetY in -1f..1f &&
            rotation in setOf(0, 90, 180, 270)) { "壁纸裁剪参数无效" }
        require(dim in 0..100 && brightness in -100..100 && contrast in -100..100 &&
            saturation in -100..100 && temperature in -100..100 && hue in 0..360 && blur in 0..30 &&
            opacity in 0..100 && vignette in 0..100 && overlayOpacity in 0..100 && shadeAmount in 0..100 &&
            shade in setOf("none", "top", "bottom", "left", "right", "center", "edges")) { "壁纸调色参数无效" }
        require(color.matches(wallpaperColor) && endColor.matches(wallpaperColor) &&
            overlay.matches(wallpaperColor)) { "壁纸颜色应为 #RRGGBB 或 #AARRGGBB" }
        require(startMs >= 0 && (endMs == 0L || endMs > startMs) &&
            speed in setOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f) && fps in FPS_OPTIONS) { "壁纸播放参数无效" }
        if (asset.isNotBlank()) {
            require(if (kind == "video") isWallpaperVideo(asset) else kind == "image" && isThemeImage(asset)) {
                "壁纸素材类型无效"
            }
        }
        require(poster.isEmpty() || (kind == "video" && isThemeImage(poster))) { "壁纸封面无效" }
    }

    internal fun toJson() = JSONObject().apply {
        put("kind", kind)
        if (asset.isNotEmpty()) put("asset", asset)
        if (poster.isNotEmpty()) put("poster", poster)
        put("color", color)
        put("endColor", endColor)
        put("fit", fit)
        put("zoom", zoom.toDouble())
        put("offsetX", offsetX.toDouble())
        put("offsetY", offsetY.toDouble())
        put("rotation", rotation)
        put("flipX", flipX)
        put("flipY", flipY)
        put("dim", dim)
        put("brightness", brightness)
        put("contrast", contrast)
        put("saturation", saturation)
        put("temperature", temperature)
        put("hue", hue)
        put("blur", blur)
        put("opacity", opacity)
        put("vignette", vignette)
        put("overlay", overlay)
        put("overlayOpacity", overlayOpacity)
        put("shade", shade)
        put("shadeAmount", shadeAmount)
        put("startMs", startMs)
        put("endMs", endMs)
        put("speed", speed.toDouble())
        put("fps", fps)
        put("loop", loop)
    }

    companion object {
        internal const val MAX_FPS = 60
        val FPS_OPTIONS = listOf(5, 10, 15, 20, 30, 45, MAX_FPS)

        internal fun fromJson(o: JSONObject) = WallpaperStyle(
            kind = o.optString("kind", "image"),
            asset = o.optString("asset", ""),
            poster = o.optString("poster", ""),
            color = o.optString("color", "#101820"),
            endColor = o.optString("endColor", "#253442"),
            fit = o.optString("fit", "crop"),
            zoom = o.optDouble("zoom", 1.0).toFloat(),
            offsetX = o.optDouble("offsetX", 0.0).toFloat(),
            offsetY = o.optDouble("offsetY", 0.0).toFloat(),
            rotation = o.optInt("rotation", 0),
            flipX = o.optBoolean("flipX"),
            flipY = o.optBoolean("flipY"),
            dim = o.optInt("dim", 0),
            brightness = o.optInt("brightness", 0),
            contrast = o.optInt("contrast", 0),
            saturation = o.optInt("saturation", 0),
            temperature = o.optInt("temperature", 0),
            hue = o.optInt("hue", 0),
            blur = o.optInt("blur", 0),
            opacity = o.optInt("opacity", 100),
            vignette = o.optInt("vignette", 0),
            overlay = o.optString("overlay", "#000000"),
            overlayOpacity = o.optInt("overlayOpacity", 0),
            shade = o.optString("shade", "none"),
            shadeAmount = o.optInt("shadeAmount", 0),
            startMs = o.optLong("startMs", 0L),
            endMs = o.optLong("endMs", 0L),
            speed = o.optDouble("speed", 1.0).toFloat(),
            fps = o.optInt("fps", 15),
            loop = o.optBoolean("loop", true),
        )
    }
}
