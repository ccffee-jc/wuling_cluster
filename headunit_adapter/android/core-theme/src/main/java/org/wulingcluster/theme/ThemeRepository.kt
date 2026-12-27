package org.wulingcluster.theme

import android.content.Context
import android.graphics.*
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.StandardVehicleState

class ThemeRepository(context: Context, private val target: TargetProfile? = null) {
    private val bakeDir = File(context.cacheDir, "theme-bakes")
    private val root = File(context.filesDir, "themes")
    private val archive = ThemeArchive(root, ::inspect)
    private val prefs = context.getSharedPreferences("cluster_theme_prefs", Context.MODE_PRIVATE)
    private val presets = BuiltInPresets.all() + loadBundledPresets(context)
    fun getActiveThemeId() = prefs.getString("active_theme_id", null) ?: BuiltInPresets.DEFAULT_THEME_ID
    fun previous() = prefs.getString("previous", null)
    fun protected(id: String) = id == getActiveThemeId() || id == previous() || presets.any { it.manifest.id == id }

    @Synchronized fun activate(id: String) {
        if (id == getActiveThemeId()) return
        check(prefs.edit().putString("previous", getActiveThemeId()).putString("active_theme_id", id).commit())
    }

    /**
     * 装载随 APK `assets/builtin_themes/<id>/` 分发的内置主题包（layout + manifest + assets）。
     * 首次启动或应用更新（lastUpdateTime 变化）时解出到私有目录，之后按普通主题包加载；
     * 图片素材需要真实文件路径，因此不能像纯内存预设那样直接构造。
     */
    private fun loadBundledPresets(context: Context): List<ThemePackage> {
        val base = File(context.filesDir, "builtin_themes")
        val stamp = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        return BuiltInPresets.BUNDLED_THEME_IDS.mapNotNull { id ->
            val dir = File(base, id)
            runCatching {
                val marker = File(dir, ".asset_stamp")
                if (runCatching { marker.readText() }.getOrNull() != stamp) {
                    dir.deleteRecursively()
                    copyAssetTree(context, "builtin_themes/$id", dir)
                    marker.writeText(stamp)
                }
                val loaded = archive.load(dir)
                require(loaded.manifest.id == id) { "内置主题 ID 不匹配" }
                loaded.copy(manifest = loaded.manifest.copy(builtIn = true))
            }.getOrNull()
        }
    }

    private fun copyAssetTree(context: Context, path: String, dest: File) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            context.assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
        } else {
            dest.mkdirs()
            for (child in children) copyAssetTree(context, "$path/$child", File(dest, child))
        }
    }

    @Synchronized fun listThemes(): List<ThemePackage> {
        val disk = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedByDescending { File(it, "project.json").lastModified() }.mapNotNull { dir ->
                runCatching { archive.load(dir) }.getOrNull()?.takeIf { it.manifest.id == dir.name }
            }
        return (disk + presets).distinctBy { it.manifest.id }.sortedByDescending { it.manifest.id == getActiveThemeId() }
    }

    fun getTheme(id: String): ThemePackage {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val dir = root.child(id)
        return if (dir.isDirectory) archive.load(dir) else presets.first { it.manifest.id == id }
    }

    @Synchronized fun cloneTheme(source: ThemePackage, name: String): ThemePackage {
        val id = newThemeId()
        val dir = root.child(id)
        try {
            if (source.rootDirPath.isNotBlank()) File(source.rootDirPath).copyRecursively(dir)
            val manifest = source.manifest.copy(id = id, name = name, builtIn = false, schemaVersion = 2, minRuntime = 2)
            return archive.save(source.copy(manifest = manifest, rootDirPath = dir.absolutePath))
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }

    @Synchronized fun saveTheme(pkg: ThemePackage): ThemePackage {
        require(!protected(pkg.manifest.id)) { "请先复制使用中或内置的主题" }
        return archive.save(pkg)
    }

    @Synchronized fun deleteTheme(id: String): Boolean {
        require(!protected(id)) { "请保留当前主题和上一版本" }
        return root.child(id).deleteRecursively()
    }

    private fun inspect(file: File) {
        inspectAsset(file)
    }

    private fun inspectAsset(file: File): ImageInfo? {
        if (file.extension.lowercase() in listOf("ttf","otf")) {
            FontAsset.load(file)
            return null
        } else {
            val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, opt)
            require(opt.outWidth > 0 && opt.outHeight > 0 &&
                opt.outWidth.toLong() * opt.outHeight <= 8_388_608 && opt.outMimeType in listOf("image/png","image/jpeg","image/webp")) {
                "图片无效或超过 800 万像素"
            }
            val width = opt.outWidth
            val height = opt.outHeight
            opt.inJustDecodeBounds = false
            opt.inSampleSize = 4
            val probe = requireNotNull(BitmapFactory.decodeFile(file.path, opt)) { "图片解码失败" }
            return try {
                ImageInfo(width,height,!probe.hasAlpha())
            } finally { probe.recycle() }
        }
    }

    @Synchronized fun addAsset(id: String, font: Boolean, input: InputStream): String {
        require(!protected(id))
        val dir = root.child(id)
        val token = UUID.randomUUID().toString()
        val temp = File(dir,".$token")
        try {
            input.copyBounded(temp, 16L * 1024 * 1024)
            val ext = if (font) {
                FontAsset.load(temp)
                FontAsset.extension(temp)
            } else {
                inspect(temp)
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(temp.path,opts)
                when (opts.outMimeType) {
                    "image/jpeg" -> "jpg"
                    "image/webp" -> "webp"
                    else -> "png"
                }
            }
            val path = (if (font) "fonts/" else "assets/custom/") + "$token.$ext"
            val dest = dir.child(path)
            dest.parentFile?.mkdirs()
            Files.move(temp.toPath(),dest.toPath())
            return path
        } finally { temp.delete() }
    }

    @Synchronized fun importThemeZip(input: InputStream) = archive.importZip(input).also(::prewarm)

    /** Incomplete drafts and variants for a different vehicle remain editable. */
    fun prewarm(pkg: ThemePackage) {
        val profile = target ?: return
        runCatching { check(pkg.forDisplay(profile)) }
    }

    private fun inspectAssets(pkg: ThemePackage): Map<String, ImageInfo> {
        val images = mutableMapOf<String,ImageInfo>()
        val rootDir = File(pkg.rootDirPath)
        archive.checkResources(pkg) { file ->
            inspectAsset(file)?.let { images[file.relativeTo(rootDir).invariantSeparatorsPath] = it }
        }
        return images
    }

    private fun compile(pkg: ThemePackage, images: Map<String,ImageInfo>): BakedScene {
        val cache = runCatching {
            BakeCache.create(bakeDir,pkg,target?.id ?: pkg.manifest.modelId,
                android.os.Build.FINGERPRINT + "/" + android.os.LocaleList.getDefault().toLanguageTags())
        }.getOrNull()
        return ThemeCompiler.compile(pkg,images,cache)
    }

    fun check(pkg: ThemePackage) {
        pkg.baked = compile(pkg, inspectAssets(pkg))
    }

    /** Analyze the editor snapshot, even when an incomplete draft cannot yet be applied. */
    fun diagnose(pkg: ThemePackage, preview: StandardVehicleState): BakeReport {
        val issues = mutableListOf<String>()
        val profile = target
        val projected = if (profile == null) pkg else runCatching { pkg.forDisplay(profile) }
            .getOrElse {
                issues.add(it.message ?: "当前草稿还不能应用")
                pkg
            }
        val images = runCatching { inspectAssets(projected) }.getOrElse {
            issues.add(it.message ?: "请检查主题素材")
            emptyMap()
        }
        val plan = if (issues.isEmpty()) compile(projected, images) else ThemeCompiler.compile(projected,images)
        return plan.report(projected,preview,images,issues)
    }

    fun exportThemeZip(id: String, outputFile: File) {
        val pkg = getTheme(id)
        val bytes = ByteArrayOutputStream()
        val bmp = Bitmap.createBitmap(480, (480L * pkg.manifest.height / pkg.manifest.width).toInt().coerceIn(1,480), Bitmap.Config.ARGB_8888)
        ThemeCanvasRenderer().preview(Canvas(bmp), pkg, StandardVehicleState(speedKmh = 86))
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bmp.recycle()
        val tmp = File.createTempFile("export", ".tmp", outputFile.parentFile)
        try {
            archive.exportZip(pkg, tmp.outputStream(), bytes.toByteArray())
            Files.move(tmp.toPath(),outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
}

object BuiltInPresets {
    const val DEFAULT_THEME_ID = "preset_f510s_oem_clean"
    const val F510S_ALL_ICONS_PREVIEW_ID = "preset_f510s_all_icons_preview"
    const val F510S_PREVIEW_BODY_ID = "f510s_preview_body"
    /** 全屏地图 · 液态玻璃 HUD：随 APK assets/builtin_themes/ 打包，由 ThemeRepository 装载。 */
    const val MAP_FULLBLEED_THEME_ID = "nav_fullbleed_hud"
    /** 整屏音乐 · 流动玻璃：动态封面 + 封面派生氛围底图 + 实时歌词。 */
    const val MUSIC_FULLSCREEN_THEME_ID = "music_fullscreen_stage"
    /** 含图片素材、需从 APK assets 解出的内置主题 ID（不含在纯内存 [all] 列表里）。 */
    val BUNDLED_THEME_IDS: List<String> = listOf(MAP_FULLBLEED_THEME_ID, MUSIC_FULLSCREEN_THEME_ID)
    /** 所有内置主题 ID（纯内存 + assets 打包），外部导入同名 ID 必须重命名以免遮蔽。 */
    val reservedIds: Set<String> get() = all().map { it.manifest.id }.toSet() + BUNDLED_THEME_IDS

    fun all(): List<ThemePackage> = listOf(
        f510sL31AuroraWing(),
        f510sAllIconsPreview(),
        f510sOemClean(),
        f510sNavWide(),
        f510sSport(),
        f510sAmapNavVector(),
    )

    fun f510sAmapNavVector(): ThemePackage = ThemePackage(
        manifest = ThemeManifest(
            id = L31Constants.AMAP_NAV_VECTOR_THEME_ID,
            name = "官方导航 · 矢量仪表",
            description = "L3.1 双翼与三态 45 灯安全顶栏，中央 520×314 自绘官方高德 9.5 巡航/导航/态势示意图",
            modelId = "F510S",
            builtIn = true,
        ),
        widgets = listOf(
            ThemeWidget("nav_vec_bg", "官方导航矢量底图", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#090D11", colorLight = "#EDF1F3"),
            ThemeWidget("speed_val", "左翼车速数字", WidgetType.TEXT, 45, 190, 302, 136, zIndex = 12, binding = "speed_kmh", format = "%s", fontSize = 132f, bold = true, colorDark = "#F3F5F4", colorLight = "#161F26", topSafety = true),
            ThemeWidget("lamp_strip", "F510S 三态 45 灯安全顶栏", WidgetType.LAMP, 0, 0, 1280, 104, zIndex = 35, lampKey = "ALL_STRIP", topSafety = true),
        ),
    )

    fun f510sL31AuroraWing(): ThemePackage = ThemePackage(
        manifest = ThemeManifest(
            id = L31Constants.THEME_ID,
            name = "AURORA WING · 流光翼境 (L3.1)",
            description = "L3.1 旗舰座舱：2×2 昼夜光学色板 + 45 灯顶栏、音乐、行程与胎压",
            modelId = "F510S",
            builtIn = true,
        ),
        widgets = listOf(
            ThemeWidget("l31_bg", "流光翼境底图", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#090D11", colorLight = "#EDF1F3"),
            ThemeWidget(
                "l31_center_slot",
                "中央视频槽",
                WidgetType.VIDEO_SLOT,
                L31Constants.MAP_VIEWPORT_X,
                L31Constants.MAP_VIEWPORT_Y,
                L31Constants.MAP_VIEWPORT_W,
                L31Constants.MAP_VIEWPORT_H,
                zIndex = 20,
                slotName = "center",
                cornerRadius = 0f,
            ),
            ThemeWidget("speed_val", "左翼车速数字", WidgetType.TEXT, 45, 190, 302, 136, zIndex = 12, binding = "speed_kmh", format = "%s", fontSize = 132f, bold = true, colorDark = "#F3F5F4", colorLight = "#161F26", topSafety = true),
            ThemeWidget("lamp_strip", "F510S 56/104 双态安全顶栏", WidgetType.LAMP, 0, 0, 1280, 104, zIndex = 35, lampKey = "ALL_STRIP", topSafety = true),
        ),
    )

    fun f510sAllIconsPreview(): ThemePackage = ThemePackage(
        manifest = ThemeManifest(
            id = F510S_ALL_ICONS_PREVIEW_ID,
            name = "F510S 全图标精密预览（bmw-m）",
            description = "全屏定制预览：45 灯顶栏 + 深黑精密三栏座舱（POWER / SPEED / BATTERY·TPMS）",
            modelId = "F510S",
            builtIn = true,
        ),
        widgets = listOf(
            ThemeWidget(F510S_PREVIEW_BODY_ID, "bmw-m 预览主体", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#000000", colorLight = "#000000"),
            ThemeWidget("speed_val", "车速数字", WidgetType.TEXT, 384, 152, 512, 168, zIndex = 12, binding = "speed_kmh", format = "%s", fontSize = 152f, bold = true, colorDark = "#FFFFFF", colorLight = "#FFFFFF", topSafety = true),
            ThemeWidget("slot_center", "居中视频合成槽", WidgetType.VIDEO_SLOT, 384, 118, 512, 268, zIndex = 20, slotName = "center", cornerRadius = 2f),
            ThemeWidget("lamp_strip", "F510S 45槽安全顶栏", WidgetType.LAMP, 0, 0, 1280, 102, zIndex = 35, lampKey = "ALL_STRIP", topSafety = true),
        ),
    )

    fun f510sOemClean(): ThemePackage = ThemePackage(
        manifest = ThemeManifest(
            id = DEFAULT_THEME_ID,
            name = "F510S 原车布局基准（内置）",
            description = "对齐 F510S 黑/白双模式、五分页卡片、45 指示灯与居中 640×384 视频槽位",
            modelId = "F510S",
            builtIn = true,
        ),
        widgets = listOf(
            ThemeWidget("bg", "仪表背景", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#080D15", colorLight = "#EEF2F7"),
            ThemeWidget("speed_arc", "车速弧形表", WidgetType.ARC_GAUGE, 46, 114, 248, 248, zIndex = 5, binding = "speed_kmh", accentColor = "#2F7CF6"),
            ThemeWidget("speed_val", "车速数字", WidgetType.TEXT, 70, 186, 200, 90, zIndex = 12, binding = "speed_kmh", fontSize = 78f, bold = true, topSafety = true),
            ThemeWidget("speed_unit", "车速单位", WidgetType.TEXT, 110, 276, 120, 28, zIndex = 12, format = "km/h", fontSize = 18f, colorDark = "#8D9DB4", colorLight = "#475569"),
            ThemeWidget("gear", "挡位指示", WidgetType.TEXT, 70, 354, 200, 36, zIndex = 12, binding = "gear_strip", fontSize = 24f, bold = true, accentColor = "#2F7CF6"),

            ThemeWidget("center_page", "中央五分页卡片", WidgetType.PAGE_CARD, 326, 52, 628, 376, zIndex = 8, cornerRadius = 16f),
            ThemeWidget("slot_center", "居中视频合成槽", WidgetType.VIDEO_SLOT, 320, 48, 640, 384, zIndex = 20, slotName = "center", cornerRadius = 14f),

            ThemeWidget("power_arc", "功率双向弧", WidgetType.ARC_GAUGE, 986, 114, 248, 248, zIndex = 5, binding = "power_pct", accentColor = "#18A979"),
            ThemeWidget("power_val", "实时功率%", WidgetType.TEXT, 1006, 192, 208, 64, zIndex = 12, binding = "power_pct", format = "%s%%", fontSize = 52f, bold = true),
            ThemeWidget("power_kw", "实时功率kW", WidgetType.TEXT, 1030, 260, 160, 28, zIndex = 12, binding = "power_kw", format = "%s kW", fontSize = 18f, colorDark = "#8D9DB4", colorLight = "#475569"),
            ThemeWidget("soc_bar", "电量进度条", WidgetType.PROGRESS_BAR, 1018, 324, 184, 14, zIndex = 12, binding = "soc", accentColor = "#18A979"),
            ThemeWidget("soc_txt", "电量与纯电续航", WidgetType.TEXT, 996, 348, 228, 28, zIndex = 12, binding = "soc_range", fontSize = 15f, bold = true),
            ThemeWidget("fuel_txt", "燃油续航", WidgetType.TEXT, 1010, 376, 200, 24, zIndex = 12, binding = "fuel_range", format = "燃油 %s km", fontSize = 13f, colorDark = "#8D9DB4", colorLight = "#64748B"),

            ThemeWidget("clock", "顶部时钟", WidgetType.TEXT, 580, 8, 120, 30, zIndex = 30, binding = "clock", fontSize = 20f, bold = true, topSafety = true),
            ThemeWidget("lamp_turn_l", "左转向灯", WidgetType.LAMP, 22, 8, 36, 30, zIndex = 35, lampKey = "turn_left", blinkMs = 420, topSafety = true),
            ThemeWidget("lamp_turn_r", "右转向灯", WidgetType.LAMP, 1222, 8, 36, 30, zIndex = 35, lampKey = "turn_right", blinkMs = 420, topSafety = true),
            ThemeWidget("lamp_strip", "顶部状态与故障灯栏", WidgetType.LAMP, 74, 10, 1130, 26, zIndex = 34, lampKey = "ALL_STRIP", topSafety = true),

            ThemeWidget("odo_trip", "总里程与小计", WidgetType.TEXT, 26, 444, 360, 28, zIndex = 14, binding = "odo_trip", align = "left", fontSize = 15f, colorDark = "#94A3B8", colorLight = "#475569"),
            ThemeWidget("drive_mode", "动力与驾驶模式", WidgetType.TEXT, 480, 444, 320, 28, zIndex = 14, binding = "powertrain_mode", fontSize = 15f, bold = true, accentColor = "#2F7CF6"),
            ThemeWidget("page_badge", "当前分页", WidgetType.TEXT, 1040, 444, 214, 28, zIndex = 14, binding = "page_label", align = "right", fontSize = 14f, colorDark = "#94A3B8", colorLight = "#475569"),
        ),
    )

    fun f510sNavWide(): ThemePackage = ThemePackage(
        manifest = ThemeManifest(
            id = "preset_f510s_nav_wide",
            name = "全景导航宽屏（840×420 合成槽）",
            description = "将关键行车数据收窄到左右边栏，中央 840×420 超大空间留给外部导航视频",
            modelId = "F510S",
            builtIn = true,
        ),
        widgets = listOf(
            ThemeWidget("bg", "极简背景", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#070B12", colorLight = "#EDF1F7"),
            ThemeWidget("slot_center", "全景导航宽屏槽", WidgetType.VIDEO_SLOT, 220, 28, 840, 424, zIndex = 20, slotName = "center", cornerRadius = 16f),
            ThemeWidget("center_page", "待命信息卡", WidgetType.PAGE_CARD, 220, 28, 840, 424, zIndex = 8, cornerRadius = 16f),
            ThemeWidget("speed_val", "车速数字", WidgetType.TEXT, 16, 118, 188, 92, zIndex = 15, binding = "speed_kmh", fontSize = 80f, bold = true, topSafety = true),
            ThemeWidget("speed_unit", "车速单位", WidgetType.TEXT, 40, 214, 140, 26, zIndex = 15, format = "km/h", fontSize = 17f, colorDark = "#94A3B8", colorLight = "#475569"),
            ThemeWidget("gear", "挡位", WidgetType.TEXT, 18, 268, 184, 38, zIndex = 15, binding = "gear_strip", fontSize = 22f, bold = true, accentColor = "#2F7CF6"),
            ThemeWidget("odo_trip", "里程", WidgetType.TEXT, 18, 370, 184, 24, zIndex = 15, binding = "odo_short", fontSize = 14f, colorDark = "#94A3B8", colorLight = "#64748B"),

            ThemeWidget("clock", "时钟", WidgetType.TEXT, 1080, 36, 120, 28, zIndex = 30, binding = "clock", align = "left", fontSize = 18f, bold = true, topSafety = true),
            ThemeWidget("power_kw", "实时功率", WidgetType.TEXT, 1076, 116, 190, 44, zIndex = 15, binding = "power_kw", format = "%s kW", fontSize = 34f, bold = true, accentColor = "#2F7CF6"),
            ThemeWidget("soc_bar", "SOC 进度", WidgetType.PROGRESS_BAR, 1084, 180, 174, 12, zIndex = 15, binding = "soc", accentColor = "#18A979"),
            ThemeWidget("soc_txt", "电量与续航", WidgetType.TEXT, 1076, 216, 190, 34, zIndex = 15, binding = "soc_range", fontSize = 16f, bold = true),
            ThemeWidget("fuel_txt", "燃油续航", WidgetType.TEXT, 1076, 258, 190, 24, zIndex = 15, binding = "fuel_range", format = "燃油 %s km", fontSize = 14f, colorDark = "#94A3B8", colorLight = "#64748B"),

            ThemeWidget("lamp_turn_l", "左转向", WidgetType.LAMP, 22, 34, 34, 30, zIndex = 35, lampKey = "turn_left", blinkMs = 420, topSafety = true),
            ThemeWidget("lamp_turn_r", "右转向", WidgetType.LAMP, 1224, 34, 34, 30, zIndex = 35, lampKey = "turn_right", blinkMs = 420, topSafety = true),
            ThemeWidget("lamp_strip", "状态告警栏", WidgetType.LAMP, 224, 4, 832, 22, zIndex = 35, lampKey = "ALL_STRIP", topSafety = true),
        ),
    )

    fun f510sSport(): ThemePackage = ThemePackage(
        manifest = ThemeManifest(
            id = "preset_f510s_sport",
            name = "商务双环运动（460×200 迷你槽）",
            description = "高对比双环表盘，中央上方支持歌词/精简导航卡片合成，下方常驻车况",
            modelId = "F510S",
            builtIn = true,
        ),
        widgets = listOf(
            ThemeWidget("bg", "深曜背景", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#0D0B10", colorLight = "#F2F4F8"),
            ThemeWidget("speed_arc", "运动速度环", WidgetType.ARC_GAUGE, 46, 92, 316, 316, zIndex = 5, binding = "speed_kmh", accentColor = "#D94848"),
            ThemeWidget("speed_val", "车速数字", WidgetType.TEXT, 104, 186, 200, 90, zIndex = 12, binding = "speed_kmh", fontSize = 82f, bold = true, topSafety = true),
            ThemeWidget("gear", "挡位", WidgetType.TEXT, 154, 316, 100, 42, zIndex = 12, binding = "gear", fontSize = 34f, bold = true, accentColor = "#E67E22"),

            ThemeWidget("slot_center", "中上迷你视频槽", WidgetType.VIDEO_SLOT, 410, 64, 460, 208, zIndex = 20, slotName = "center", cornerRadius = 14f),
            ThemeWidget("center_page", "中央信息卡", WidgetType.PAGE_CARD, 410, 64, 460, 348, zIndex = 8, cornerRadius = 14f),

            ThemeWidget("power_arc", "运动功率环", WidgetType.ARC_GAUGE, 918, 92, 316, 316, zIndex = 5, binding = "power_pct", accentColor = "#E67E22"),
            ThemeWidget("power_val", "实时功率%", WidgetType.TEXT, 976, 188, 200, 72, zIndex = 12, binding = "power_pct", format = "%s%%", fontSize = 60f, bold = true),
            ThemeWidget("soc_txt", "电量与续航", WidgetType.TEXT, 962, 304, 228, 28, zIndex = 12, binding = "soc_range", fontSize = 16f, bold = true),

            ThemeWidget("clock", "时钟", WidgetType.TEXT, 580, 10, 120, 28, zIndex = 30, binding = "clock", fontSize = 20f, bold = true, topSafety = true),
            ThemeWidget("lamp_turn_l", "左转向", WidgetType.LAMP, 22, 10, 36, 28, zIndex = 35, lampKey = "turn_left", blinkMs = 420, topSafety = true),
            ThemeWidget("lamp_turn_r", "右转向", WidgetType.LAMP, 1222, 10, 36, 28, zIndex = 35, lampKey = "turn_right", blinkMs = 420, topSafety = true),
            ThemeWidget("lamp_strip", "指示灯栏", WidgetType.LAMP, 74, 10, 1130, 26, zIndex = 34, lampKey = "ALL_STRIP", topSafety = true),
            ThemeWidget("odo_trip", "总里程", WidgetType.TEXT, 28, 444, 420, 26, zIndex = 14, binding = "odo_trip", align = "left", fontSize = 15f, colorDark = "#94A3B8", colorLight = "#475569"),
        ),
    )
}
