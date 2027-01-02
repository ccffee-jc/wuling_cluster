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
    private val appVersion = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    private val bakeDir = File(context.cacheDir, "theme-bakes")
    private val root = File(context.filesDir, "themes")
    private val archive = ThemeArchive(root, ::inspect, ::imageSize) { WallpaperVideo.inspect(it).durationMs }
    private val prefs = context.getSharedPreferences("cluster_theme_prefs", Context.MODE_PRIVATE)
    private val presets = BuiltInPresets.all() + loadBundledPresets(context)

    init {
        // 只清理旧内置 ID，自制副本有独立的 ID，升级时保留。
        repairSelection(getActiveThemeId().takeUnless { it in BuiltInPresets.retiredIds } ?: BuiltInPresets.DEFAULT_THEME_ID)
    }

    // 仅保留当前正在使用的主题选择，清理旧版残留的上一版回退记录。
    private fun repairSelection(current: String) {
        val hasPrevious = prefs.contains("previous")
        if (getActiveThemeId() == current && !hasPrevious) return
        val editor = prefs.edit().putString("active_theme_id", current)
        if (hasPrevious) editor.remove("previous")
        editor.apply()
    }

    fun getActiveThemeId() = prefs.getString("active_theme_id", null) ?: BuiltInPresets.DEFAULT_THEME_ID
    fun previous(): String? = null
    fun protected(id: String) = id == getActiveThemeId() || presets.any { it.manifest.id == id }

    @Synchronized fun activate(id: String) {
        require(id !in BuiltInPresets.retiredIds) { "该内置主题已移除" }
        val editor = prefs.edit()
        if (prefs.contains("previous")) editor.remove("previous")
        if (id == getActiveThemeId()) {
            if (prefs.contains("previous")) editor.apply()
            return
        }
        check(editor.putString("active_theme_id", id).commit())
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
        val active = getActiveThemeId()
        return (disk + presets).distinctBy { it.manifest.id }.sortedByDescending { it.manifest.id == active }
    }

    fun getTheme(id: String): ThemePackage {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val dir = root.child(id)
        return if (dir.isDirectory) archive.load(dir) else presets.first { it.manifest.id == id }
    }

    /** 启动和切换车型共用同一默认布局。临时不可用的自制主题仍保留在用户目录中。 */
    fun loadActiveTheme(onFailure: (Exception) -> Unit): ThemePackage {
        fun prepare(pkg: ThemePackage) = (target?.let { pkg.forDisplay(it) } ?: pkg).also(::check)
        return try {
            prepare(getTheme(getActiveThemeId()))
        } catch (e: Exception) {
            onFailure(e)
            val fallback = prepare(presets.first { it.manifest.id == BuiltInPresets.DEFAULT_THEME_ID })
            repairSelection(fallback.manifest.id)
            fallback
        }
    }

    @Synchronized fun cloneTheme(source: ThemePackage, name: String, author: String? = null): ThemePackage {
        val id = newThemeId()
        val dir = root.child(id)
        try {
            if (source.rootDirPath.isNotBlank()) File(source.rootDirPath).copyRecursively(dir)
            val resolvedAuthor = author?.trim()?.takeIf { it.isNotEmpty() } ?: source.manifest.author
            val manifest = source.manifest.copy(
                id = id, name = name, author = resolvedAuthor, builtIn = false, schemaVersion = 2,
            )
            return archive.save(source.editable().copy(manifest = manifest, rootDirPath = dir.absolutePath))
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }

    @Synchronized fun saveTheme(pkg: ThemePackage): ThemePackage {
        require(!protected(pkg.manifest.id)) { "请先复制使用中或内置的主题" }
        return archive.save(pkg)
    }

    @Synchronized fun deleteTheme(id: String): Boolean {
        require(!protected(id)) { "不能删除当前使用中或内置的主题" }
        return root.child(id).deleteRecursively()
    }

    private fun inspect(file: File) {
        if (file.extension.equals("mp4", true)) WallpaperVideo.inspect(file) else inspectAsset(file)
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
            val extension = file.extension.lowercase()
            if (extension in themeImageExtensions) {
                val format = if (extension == "jpg") "jpeg" else extension
                require(opt.outMimeType == "image/$format") { "图片类型与扩展名不一致" }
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

    private fun imageSize(file: File): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        require(opts.outWidth > 0 && opts.outHeight > 0) { "无法读取车模图片" }
        return opts.outWidth to opts.outHeight
    }

    @Synchronized fun addCarSkin(id: String, input: InputStream): CarSkin {
        require(!protected(id))
        return importCarSkin(root.child(id), input) { file ->
            val info = requireNotNull(inspectAsset(file))
            info.width to info.height
        }
    }

    fun checkCarImage(id: String, path: String, reference: String?) {
        val dir = root.child(id)
        checkCanvas(dir, dir.child(path), reference)
    }

    private fun checkCanvas(dir: File, file: File, reference: String?) {
        if (reference == null) return
        val expected = imageSize(dir.child(reference))
        require(imageSize(file) == expected) { "车模图片画布须为 ${expected.first} × ${expected.second}" }
    }

    @Synchronized fun addAsset(
        id: String, font: Boolean, input: InputStream, matchCanvasOf: String? = null,
    ): String {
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
                checkCanvas(dir, temp, matchCanvasOf)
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

    /** Import a private copy so the removable drive is no longer needed at playback time. */
    @Synchronized fun addWallpaperVideo(id: String, input: InputStream): WallpaperStyle {
        require(!protected(id))
        val dir = root.child(id)
        val path = "videos/${UUID.randomUUID()}.mp4"
        val file = dir.child(path)
        try {
            input.copyBounded(file, 16L * 1024 * 1024)
            WallpaperVideo.inspect(file)
            return WallpaperStyle(kind = "video", asset = path, poster = savePoster(dir, file, 0L))
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    @Synchronized fun addWallpaperPoster(id: String, asset: String, atMs: Long): String {
        require(!protected(id) && isWallpaperVideo(asset))
        val dir = root.child(id)
        val file = dir.child(asset)
        require(atMs in 0 until WallpaperVideo.inspect(file).durationMs) { "请在视频时长内选择封面" }
        return savePoster(dir, file, atMs)
    }

    private fun savePoster(dir: File, file: File, atMs: Long): String {
        val path = "assets/custom/${UUID.randomUUID()}.jpg"
        val out = dir.child(path)
        val bitmap = WallpaperVideo.poster(file, atMs)
        try {
            out.parentFile?.mkdirs()
            out.outputStream().buffered().use {
                require(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "无法保存视频封面" }
            }
            return path
        } catch (e: Exception) {
            out.delete()
            throw e
        } finally {
            bitmap.recycle()
        }
    }

    @Synchronized fun importThemeZip(input: InputStream) = archive.importZip(input).also(::prewarm)

    @Synchronized fun stageThemeZip(input: InputStream): StagedThemeImport = archive.stageImportZip(input)

    @Synchronized
    fun commitStagedTheme(
        staged: StagedThemeImport,
        overwrite: Boolean,
        versionOverride: String? = null,
        validateCandidate: ((ThemePackage) -> Unit)? = null,
    ): ThemePackage = archive.commitStagedImport(
        staged = staged,
        overwrite = overwrite,
        versionOverride = versionOverride,
    ) { candidate ->
        validateCandidate?.invoke(candidate)
        candidate.manifest
    }.also(::prewarm)

    /** An untrusted catalogue may narrow the package constraints, but can never relax them. */
    @Synchronized
    fun importFromStore(
        input: InputStream,
        version: String,
        models: List<String>,
        minAppVersionCode: Int,
        minAppVersionName: String,
        model: String,
    ): ThemePackage = archive.importZip(input, requireV2 = true) { pkg ->
        val manifest = pkg.manifest.catalogueVersion(version, models, minAppVersionCode, minAppVersionName)
        manifest.checkCompatibility(model, appVersion)
        val staged = pkg.copy(manifest = manifest)
        checkCompatibility(staged)
        validateLayouts(staged)
        manifest
    }.also(::prewarm)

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

    fun checkCompatibility(pkg: ThemePackage) {
        pkg.manifest.checkCompatibility(target?.id.orEmpty(), appVersion)
    }

    fun check(pkg: ThemePackage) {
        checkCompatibility(pkg)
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

    // A copy or re-import loses the built-in renderer ID. Persist real V2 nodes instead of its anchors.
    private fun ThemePackage.editable(): ThemePackage =
        if (manifest.builtIn && manifest.id == L31Constants.AMAP_NAV_VECTOR_THEME_ID)
            copy(widgets = BuiltInPresets.editableNavWidgets())
        else this

    fun exportThemeZip(id: String, outputFile: File, staticCompatible: Boolean = false) {
        val source = getTheme(id).editable()
        if (!staticCompatible) return writePackage(source, outputFile)
        val temp = Files.createTempDirectory(root.toPath(), ".flatten-").toFile()
        try {
            writePackage(source.staticWallpaperCopy(temp), outputFile)
        } finally {
            temp.deleteRecursively()
        }
    }

    fun storeManifest(id: String) = getTheme(id).editable().portableManifest()

    private fun validateLayouts(pkg: ThemePackage) {
        // Publishing for a different instrument is allowed. Check the base even
        // when there is an exact variant for the currently selected instrument.
        val profile = target ?: TargetProfile(
            "MULTI_XG10", 1280, 480, listOf(0, 1, 2, 4, 5),
            F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS.associate { it.key to it.key },
        )
        val common = pkg.copy(manifest = pkg.manifest.copy(variants = emptyMap()))
        common.forDisplay(profile)
        for (model in pkg.manifest.variants.keys) pkg.forDisplay(profile.copy(id = model))
    }

    /** Publish a copy. Neither catalogue fields nor simulated data touch the user's project. */
    @Synchronized
    fun exportForStore(id: String, outputFile: File, manifest: ThemeManifest): Pair<ByteArray, ByteArray> {
        val source = getTheme(id).editable()
        val actual = source.portableManifest()
        require(manifest.name.isNotBlank() && manifest.author.isNotBlank()) { "请填写名称和作者" }
        require(manifest.supportedModels.isNotEmpty()) { "请至少选择一个车型" }
        val published = actual.copy(
            id = if (actual.builtIn) newThemeId() else actual.id,
            name = manifest.name.trim(), author = manifest.author.trim(),
            description = manifest.description.trim(), builtIn = false,
            modelId = manifest.supportedModels.singleOrNull() ?: "MULTI_XG10",
            // The author may change the target list when publishing an edited project.
            supportedModels = emptyList(),
        ).catalogueVersion(manifest.version, manifest.supportedModels, actual.minAppVersionCode, actual.minAppVersionName)
        published.checkCompatibility("", appVersion)
        val copy = source.copy(manifest = published)
        validateLayouts(copy)
        val sample = copy.variant(published.supportedModels.first())
        val day = renderPreview(sample, dark = false, width = 1280)
        val night = renderPreview(sample, dark = true, width = 1280)
        writePackage(copy, outputFile, day)
        return day to night
    }

    private fun renderPreview(pkg: ThemePackage, dark: Boolean, width: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val height = (width.toLong() * pkg.manifest.height / pkg.manifest.width).toInt().coerceIn(1,480)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val renderer = ThemeCanvasRenderer()
        val priorMedia = ThemeMediaState.current
        try {
            // Previews may run on a recycled IO thread. Never publish the last track or cover.
            ThemeMediaState.reset()
            val sample = StandardVehicleState(
                modelId = pkg.manifest.supportedModels.firstOrNull() ?: pkg.manifest.modelId,
                speedKmh = 86, powertrainCode = 1, themeDark = dark, gear = "D", energyFlowRaw = 8,
                clockText = if (dark) "20:18" else "09:21", powerPct = 32, odoKm = 12648, tripKm = 34.2,
            )
            renderer.preview(Canvas(bmp), pkg, sample)
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return bytes.toByteArray()
        } finally {
            ThemeMediaState.current = priorMedia
            renderer.clearCache()
            bmp.recycle()
        }
    }

    private fun writePackage(
        pkg: ThemePackage, outputFile: File,
        preview: ByteArray = renderPreview(pkg, dark = true, width = 480),
    ) {
        val tmp = File.createTempFile("export", ".tmp", outputFile.parentFile)
        try {
            tmp.outputStream().use { archive.exportZip(pkg, it, preview) }
            Files.move(tmp.toPath(),outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
}

object BuiltInPresets {
    const val DEFAULT_THEME_ID = L31Constants.AMAP_NAV_VECTOR_THEME_ID
    const val F510S_ALL_ICONS_PREVIEW_ID = "preset_f510s_all_icons_preview"
    const val F510S_PREVIEW_BODY_ID = "f510s_preview_body"
    internal val retiredIds = setOf(
        F510S_ALL_ICONS_PREVIEW_ID, "preset_f510s_oem_clean", "preset_f510s_nav_wide", "preset_f510s_sport",
    )
    /** 全屏地图 · 液态玻璃 HUD：随 APK assets/builtin_themes/ 打包，由 ThemeRepository 装载。 */
    const val MAP_FULLBLEED_THEME_ID = "nav_fullbleed_hud"
    /** 整屏音乐 · 流动玻璃：动态封面 + 封面派生氛围底图 + 实时歌词。 */
    const val MUSIC_FULLSCREEN_THEME_ID = "music_fullscreen_stage"
    /** Apple 三栏仪表：左侧时速、中间封面歌词、右侧方向盘分页（含自绘地图与红绿灯信号）。 */
    const val APPLE_TRIPLE_THEME_ID = "apple_triple_cluster"
    /** 含图片素材、需从 APK assets 解出的内置主题 ID（不含在纯内存 [all] 列表里）。 */
    val BUNDLED_THEME_IDS: List<String> = listOf(
        MAP_FULLBLEED_THEME_ID, MUSIC_FULLSCREEN_THEME_ID, APPLE_TRIPLE_THEME_ID,
    )
    /** 所有内置主题 ID（纯内存 + assets 打包），外部导入同名 ID 必须重命名以免遮蔽。 */
    val reservedIds: Set<String> get() = all().map { it.manifest.id }.toSet() + BUNDLED_THEME_IDS

    fun all(): List<ThemePackage> = listOf(
        f510sL31AuroraWing(),
        f510sAmapNavVector(),
    )

    internal fun editableNavWidgets(): List<ThemeWidget> = listOf(
        ClusterComponent.NAV_BACKDROP, ClusterComponent.NAV_LEFT_WING, ClusterComponent.NAVIGATION,
        ClusterComponent.NAV_RIGHT_WING, ClusterComponent.NAV_BAY, ClusterComponent.NAV_ODO,
        ClusterComponent.NAV_TOP_BAR,
    ).map { it.create(it.name.lowercase(), 1280, 480) }

    fun f510sAmapNavVector(): ThemePackage = ThemePackage(
        manifest = ThemeManifest(
            id = L31Constants.AMAP_NAV_VECTOR_THEME_ID,
            name = "官方导航 · 矢量仪表",
            description = "L3.1 双翼与三态 45 灯安全顶栏，中央 520×314 自绘官方高德 9.5 巡航/导航/态势示意图",
            modelId = "F510S",
            author = "#ccffee",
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
            author = "#ccffee",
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
}
