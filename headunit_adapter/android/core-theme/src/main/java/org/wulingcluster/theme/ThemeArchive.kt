package org.wulingcluster.theme

import java.io.*
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.*
import org.json.JSONArray
import org.json.JSONObject

internal fun File.child(path: String): File {
    require(
        path.isNotBlank() &&
            path.length <= 256 &&
            path.none { it.isISOControl() || it in "\\:*?\"<>|" } &&
            path.split('/').none { it.isBlank() || it.endsWith('.') || it.endsWith(' ') }
    ) {
        "文件路径无效 $path"
    }
    val result = File(this, path)
    require(result.canonicalFile.toPath().startsWith(canonicalFile.toPath()))
    return result
}

private fun File.readThemeJson(): JSONObject {
    // The private project contains a merged layout and manifest. Individual
    // external documents are capped at 4 MiB in importZip.
    require(length() <= (12L shl 20)) { "主题文档过大" }
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readBytes())).toString()
    return parseThemeJson(text)
}

/** Limit compressed input as well as the sum of inflated bytes, including USB imports. */
private class BoundedThemeInput(src: InputStream) : FilterInputStream(src) {
    private var remaining = 100L shl 20
    override fun read(): Int = super.read().also { if (it >= 0) consume(1) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        super.read(buffer, offset, length).also { if (it > 0) consume(it) }

    private fun consume(size: Int) {
        remaining -= size
        require(remaining >= 0) { "主题压缩包超过 100 MiB" }
    }
}

internal fun InputStream.copyBounded(file: File, limit: Long): Long {
    val buffer = ByteArray(16384)
    var count = 0L
    file.parentFile?.mkdirs()
    file.outputStream().use { out ->
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            count += n
            require(count <= limit) { "素材或解压总量超限" }
            out.write(buffer, 0, n)
        }
    }
    return count
}

private fun File.digest(): String {
    val hash = MessageDigest.getInstance("SHA-256")
    inputStream().use { src ->
        val buf = ByteArray(16384)
        while (true) {
            val n = src.read(buf)
            if (n < 0) break
            hash.update(buf, 0, n)
        }
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

fun newThemeId() = "custom_" + UUID.randomUUID().toString()

internal val themeImageExtensions = setOf("png", "webp", "jpg", "jpeg")

internal fun ThemeWidget.imagePaths() =
    listOf(assetDark, assetLight).filter { it.isNotBlank() } + carSkin?.paths.orEmpty() + effects?.imagePaths.orEmpty() +
        wallpaper?.styles.orEmpty().mapNotNull {
            when (it.kind) {
                "image" -> it.asset
                "video" -> it.poster
                else -> null
            }?.takeIf(String::isNotBlank)
        }

fun ThemePackage.assets() = widgets.flatMap { w ->
    w.imagePaths() + w.fontPath + w.wallpaper?.styles.orEmpty()
        .filter { it.kind == "video" }.map { it.asset }
}.filter { it.isNotBlank() }.distinct()

private val runtime4VehicleSignals = setOf(
    "vehicle.fuel_gauge_percent", "vehicle.energy_flow_code", "vehicle.energy_flow_engine_active",
    "vehicle.energy_flow_engine", "vehicle.last_50km_fuel_l_per_100km", "vehicle.cumulative_fuel_l_per_100km",
    "vehicle.instant_fuel_l_per_100km",
)

/** Feature floors match the repository validator. Check even non-current layouts
 * so switching vehicles cannot silently drop part of an installed theme. */
internal fun ThemePackage.portableManifest(): ThemeManifest {
    require(manifest.minRuntime in 1..ThemeManifest.SUPPORTED_RUNTIME) { "不支持主题运行时 ${manifest.minRuntime}" }
    // A multi-model store listing can include EQ100 even if the layout uses no new features.
    val needsRuntime4 = manifest.modelId == "EQ100" || "EQ100" in manifest.variants
    var runtime = maxOf(if (needsRuntime4) 4 else 2, manifest.minRuntime)
    var advanced = false
    fun inspectSignal(key: String) {
        if (key.isEmpty()) return
        val wire = Signals.wire(key)
        when {
            kotlin.math.abs(LyricBindings.offset(wire) ?: 0) >= 2 -> runtime = maxOf(runtime, 5)
            wire in runtime4VehicleSignals || wire.isAlertBinding -> runtime = maxOf(runtime, 4)
        }
    }
    manifest.requiredSignals.forEach(::inspectSignal)
    fun inspectLayout(layout: ThemePackage) {
        for (widget in layout.widgets) {
            inspectSignal(widget.binding)
            if (widget.condition.isNotEmpty()) inspectSignal(VisibilityRule(widget).key)
            widget.effects?.sources?.forEach(::inspectSignal)
            if (widget.overflow == "ellipsis" ||
                widget.component == ClusterComponent.ENERGY_FLOW ||
                widget.component == ClusterComponent.NAV_MAP)
                runtime = maxOf(runtime, 5)
            if (widget.effects != null || widget.colorRole != null || widget.visual.startsWith("native.") ||
                widget.condition == "state:tire_warning" ||
                widget.condition == "state:flow_engine_on" || widget.condition == "state:flow_engine_off" ||
                widget.condition == "model:EQ100" || widget.condition == "state:eq100_ambient" ||
                widget.carSkin?.images?.keys?.any { it.substringBefore('+') == InstrumentSignals.ambient.key } == true ||
                (widget.params.isNotBlank() && widget.component in listOf(
                    ClusterComponent.NAVIGATION, ClusterComponent.NAV_LANES, ClusterComponent.ASSIST_ROAD)) ||
                (widget.dynamic == DYNAMIC_COVER && widget.assetDark.isBlank() && widget.assetLight.isBlank()))
                runtime = maxOf(runtime, 4)
            if (widget.wallpaper != null) runtime = maxOf(3, runtime)
            if (widget.wallpaper != null || widget.type == WidgetType.INSTRUMENT ||
                widget.dynamic.isNotBlank() || widget.borderWidth > 0f) advanced = true
        }
    }
    inspectLayout(this)
    for (id in manifest.variants.keys) inspectLayout(variant(id))
    val code = maxOf(manifest.minAppVersionCode, when {
        runtime >= 4 -> 10004
        advanced -> 10002
        else -> 1
    })
    return manifest.copy(
        schemaVersion = 2, minRuntime = runtime, minAppVersionCode = code,
        minAppVersionName = if (code >= 10000) {
            "${code / 10000}.${code / 100 % 100}.${code % 100}"
        } else manifest.minAppVersionName,
    )
}

/** Same archive codec for the Android repository and host-side compatibility tests. */
class StagedThemeImport internal constructor(
    internal val stagingDir: File,
    val imported: ThemePackage,
    val existing: ThemePackage?,
) {
    val hasIdConflict: Boolean get() = existing != null

    fun discard() {
        if (stagingDir.exists()) stagingDir.deleteRecursively()
    }
}

class ThemeArchive(
    private val root: File,
    private val inspect: (File) -> Unit = {},
    private val carImageSize: ((File) -> Pair<Int, Int>)? = null,
    private val videoDuration: ((File) -> Long)? = null,
) {
    constructor(root: File, inspect: (File) -> Unit) : this(root, inspect, null)

    init {
        root.mkdirs()
    }

    fun load(dir: File): ThemePackage {
        val draft = File(dir, "project.json")
        val doc = if (draft.exists()) draft.readThemeJson() else null
        val manifest =
            ThemeManifest.fromJson(
                doc?.getJSONObject("manifest") ?: dir.child("manifest.json").readThemeJson()
            )
        val layout = doc?.getJSONObject("layout") ?: dir.child("layout.json").readThemeJson()
        require(manifest.id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "主题 ID 无效" }
        val pkg =
            ThemePackage(
                manifest,
                ThemePackage.parseWidgets(layout, manifest.schemaVersion),
                dir.absolutePath,
            )
        pkg.scene
        (pkg.assets() + manifest.variants.values).forEach { dir.child(it) }
        return pkg.withComponentEditor(doc?.optJSONObject("editor"))
    }

    fun save(document: ThemePackage): ThemePackage {
        val pkg = document.copy(manifest = document.portableManifest()).cleanComponentMetadata()
        val dir = root.child(pkg.manifest.id)
        require(!pkg.manifest.builtIn && dir.canonicalPath == File(pkg.rootDirPath).canonicalPath)
        pkg.scene
        dir.mkdirs()
        val doc =
            JSONObject().put("manifest", pkg.manifest.toJson()).put("layout", pkg.toLayoutJson())
        pkg.componentEditorJson()?.let { doc.put("editor", it) }
        val temp = File.createTempFile("saving", ".tmp", dir)
        try {
            temp.writeText(doc.toString())
            Files.move(
                temp.toPath(),
                File(dir, "project.json").toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temp.delete()
        }
        return pkg
    }

    fun checkResources(pkg: ThemePackage, verify: (File) -> Unit = inspect) {
        val base = File(pkg.rootDirPath)
        val durations = mutableMapOf<String, Long>()
        pkg.widgets.forEach { w ->
            for (s in w.wallpaper?.styles.orEmpty()) {
                if (s.kind == "image") require(s.asset.isNotBlank()) { "${w.label} 请选择壁纸图片" }
                if (s.kind != "video") continue
                require(s.asset.isNotBlank() && s.poster.isNotBlank()) { "${w.label} 请选择视频和封面" }
                videoDuration?.let { duration ->
                    val ms = durations.getOrPut(s.asset) { duration(base.child(s.asset)) }
                    require(s.startMs < ms && s.endMs <= ms) { "${w.label} 壁纸裁剪范围超出视频时长" }
                }
            }
            require(w.fontPath.isEmpty() || w.fontPath.startsWith("fonts/")) { "字体引用无效" }
            require(w.imagePaths().all(::isThemeImage)) { "图片引用无效" }
            require(w.carSkin?.needsBody != true) { "${w.label} 请选择自定义车身底图" }
        }
        pkg.assets().forEach { path ->
            require(isAsset(path)) { "不支持的素材路径 $path" }
            val file = base.child(path)
            require(file.isFile) { "缺少资源 $path" }
            if (videoDuration == null || !isWallpaperVideo(path)) verify(file)
        }
        carImageSize?.let { measure ->
            val sizes = mutableMapOf<String, Pair<Int, Int>>()
            for (w in pkg.widgets) {
                w.carSkin?.checkCanvas { path -> sizes.getOrPut(path) { measure(base.child(path)) } }
            }
        }
    }

    private fun isAsset(path: String) =
        (path.startsWith("fonts/") &&
            path.substringAfterLast('.').lowercase() in listOf("ttf", "otf")) ||
            isThemeImage(path) || isWallpaperVideo(path)

    fun importZip(src: InputStream): ThemePackage = importZip(src) { it.manifest }

    /** Apply catalogue metadata and display checks in staging, before anything is visible. */
    internal fun importZip(
        src: InputStream, requireV2: Boolean = false,
        prepare: (ThemePackage) -> ThemeManifest,
    ): ThemePackage {
        val staged = stageImportZip(src, requireV2)
        return try {
            commitStagedImport(staged, overwrite = false, prepare = prepare)
        } finally {
            staged.discard()
        }
    }

    /** Extract and verify an archive into a hidden staging folder so callers can resolve ID collisions. */
    fun stageImportZip(src: InputStream, requireV2: Boolean = false): StagedThemeImport {
        val dir = Files.createTempDirectory(root.toPath(), ".import-").toFile()
        try {
            val members = mutableSetOf<String>()
            ZipInputStream(BoundedThemeInput(src).buffered()).use { zip ->
                var remaining = 96L * 1024 * 1024
                val seen = mutableSetOf<String>()
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.removeSuffix("/")
                    require(seen.add(name.lowercase()) && seen.size <= 1024) { "压缩包文件过多或文件名重复" }
                    val file = dir.child(name)
                    if (entry.isDirectory) {
                        require(zip.read() == -1)
                        continue
                    }
                    val json =
                        name in listOf("layout.json", "resources.json", "manifest.json") ||
                            (name.startsWith("variants/") && name.endsWith(".json"))
                    require(json || isAsset(name) || name == "preview.png") { "不支持的包内文件 $name" }
                    remaining -=
                        zip.copyBounded(
                            file,
                            minOf(remaining, (if (json) 4L else 16L) * 1024 * 1024),
                        )
                    if (name.startsWith("variants/") || isAsset(name)) members.add(name)
                    if (name == "preview.png") inspect(file)
                }
            }
            val pkg = load(dir)
            require(!requireV2 || pkg.manifest.schemaVersion == 2) { "商店仅支持完整的 V2 主题包" }
            require(pkg.manifest.schemaVersion == 2 || pkg.manifest.variants.isEmpty())
            if (pkg.manifest.schemaVersion == 2) {
                val index = dir.child("resources.json").readThemeJson().getJSONArray("resources")
                val expected = members.toMutableSet()
                require(expected.size == index.length()) { "资源清单与实际素材不符" }
                for (i in 0 until index.length()) {
                    val r = index.getJSONObject(i)
                    val path = r.getString("path")
                    val file = dir.child(path)
                    require(expected.remove(path) && r.getString("id") == path &&
                        (!r.has("size") || r.getLong("size") == file.length()) &&
                        r.getString("sha256") == file.digest()) { "资源清单缺失或内容不符" }
                }
            }
            // Only probe indexed media after the entire resource table is verified.
            val files = resources(pkg)
            if (pkg.manifest.schemaVersion == 1) {
                // Older unindexed archives occasionally bundled unused artwork.
                for (extra in members - files.keys) check(dir.child(extra).delete())
            } else require(files.keys == members) { "主题含未引用的素材" }
            val reservedIds = BuiltInPresets.reservedIds
            val candidateId = pkg.manifest.id
            val existing =
                if (candidateId.startsWith("preset_") || candidateId in reservedIds) null
                else root.child(candidateId).takeIf { it.isDirectory }?.let { existingDir ->
                    runCatching { load(existingDir) }.getOrNull()
                }
            return StagedThemeImport(dir, pkg, existing)
        } catch (e: Exception) {
            if (dir.exists()) dir.deleteRecursively()
            throw e
        }
    }

    /** Commit a staged import either by creating a new theme or atomically overwriting the existing ID. */
    fun commitStagedImport(
        staged: StagedThemeImport,
        overwrite: Boolean,
        versionOverride: String? = null,
        prepare: (ThemePackage) -> ThemeManifest = { it.manifest },
    ): ThemePackage {
        val dir = staged.stagingDir
        require(dir.isDirectory) { "导入暂存目录已失效，请重新选择主题包" }
        val pkg = staged.imported
        val reservedIds = BuiltInPresets.reservedIds
        val sourceId = pkg.manifest.id
        if (overwrite) {
            require(!sourceId.startsWith("preset_") && sourceId !in reservedIds) {
                "内置主题不可覆盖，请选择新增副本"
            }
            val dest = root.child(sourceId)
            val existing =
                if (dest.isDirectory) runCatching { load(dest) }.getOrNull() ?: staged.existing
                else null
            val nextVersion = (versionOverride?.trim()?.ifBlank { null } ?: pkg.manifest.version).trim()
            require(THEME_WORK_VERSION_REGEX.matches(nextVersion)) {
                "主题版本须为三段数字，如 1.0.1"
            }
            if (existing != null) {
                require(nextVersion != existing.manifest.version.trim()) {
                    "覆盖更新需要修改版本号（不能与当前版本 v${existing.manifest.version} 相同）"
                }
            }
            val portable = pkg.copy(manifest = pkg.portableManifest().copy(version = nextVersion))
            val prepared = pkg.copy(
                manifest = prepare(portable).copy(id = sourceId, builtIn = false, version = nextVersion),
            )
            val doc =
                JSONObject()
                    .put("manifest", prepared.manifest.toJson())
                    .put("layout", prepared.toLayoutJson())
            File(dir, "project.json").writeText(doc.toString())
            val backup =
                if (dest.exists()) {
                    Files.createTempDirectory(root.toPath(), ".replace-").toFile().also { check(it.delete()) }
                } else null
            var movedOld = false
            try {
                if (backup != null) {
                    Files.move(dest.toPath(), backup.toPath())
                    movedOld = true
                }
                Files.move(dir.toPath(), dest.toPath())
                backup?.deleteRecursively()
                return prepared.copy(rootDirPath = dest.absolutePath)
            } catch (e: Exception) {
                if (movedOld && !dest.exists() && backup != null && backup.exists()) {
                    runCatching { Files.move(backup.toPath(), dest.toPath()) }
                }
                throw e
            }
        }
        val id =
            sourceId.takeUnless {
                root.child(it).exists() || it.startsWith("preset_") || it in reservedIds
            } ?: newThemeId()
        val dest = root.child(id)
        val baseManifest = pkg.portableManifest().let { m ->
            val override = versionOverride?.trim()?.takeIf { it.isNotEmpty() }
            if (override != null) m.copy(version = override) else m
        }
        val portable = pkg.copy(manifest = baseManifest)
        val prepared = pkg.copy(manifest = prepare(portable).copy(id = id, builtIn = false))
        val doc =
            JSONObject()
                .put("manifest", prepared.manifest.toJson())
                .put("layout", prepared.toLayoutJson())
        File(dir, "project.json").writeText(doc.toString())
        Files.move(dir.toPath(), dest.toPath())
        return prepared.copy(rootDirPath = dest.absolutePath)
    }

    private fun resources(pkg: ThemePackage): Map<String, File> {
        val base = File(pkg.rootDirPath)
        val files = linkedMapOf<String, File>()
        fun add(layout: ThemePackage) {
            checkResources(layout) { file ->
                if (file.relativeTo(base).invariantSeparatorsPath !in files) inspect(file)
            }
            layout.assets().forEach { files[it] = base.child(it) }
        }
        add(pkg)
        for ((id, path) in pkg.manifest.variants) {
            require(path.startsWith("variants/") && path.endsWith(".json"))
            files[path] = base.child(path)
            add(pkg.variant(id))
        }
        return files
    }

    fun exportZip(pkg: ThemePackage, output: OutputStream, preview: ByteArray? = null) {
        val files = resources(pkg)
        val resourceBytes = files.values.sumOf { it.length() }
        require(files.size <= 1020 && resourceBytes < 88L * 1024 * 1024) { "主题资源过多或总量达到 88 MiB" }
        // Mirror import limits. Long lists of wallpaper conditions can exceed the layout
        // limit even when the referenced assets are shared by every node.
        fun checkSize(path: String, size: Long) {
            val limit = if (path.endsWith(".json")) 4 else 16
            require(size <= limit.toLong() * 1024 * 1024) { "$path 超过 $limit MiB" }
        }
        for ((path, file) in files) checkSize(path, file.length())
        var remaining = 96L * 1024 * 1024 - resourceBytes
        ZipOutputStream(output.buffered()).use { zip ->
            fun write(name: String, bytes: ByteArray) {
                checkSize(name, bytes.size.toLong())
                remaining -= bytes.size
                require(remaining >= 0) { "主题解压总量超过 96 MiB" }
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            write("manifest.json", pkg.portableManifest().toJson().toString(2).toByteArray())
            write("layout.json", pkg.toLayoutJson().toString().toByteArray())
            val entries = JSONArray()
            files.forEach { (path, file) ->
                zip.putNextEntry(ZipEntry(path))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                entries.put(
                    JSONObject()
                        .put("id", path)
                        .put("path", path)
                        .put("size", file.length())
                        .put("type", path.substringBefore('/'))
                        .put("sha256", file.digest())
                )
            }
            write(
                "resources.json",
                JSONObject().put("resources", entries).toString(2).toByteArray(),
            )
            if (preview != null) write("preview.png", preview)
        }
    }
}

fun ThemePackage.variant(id: String): ThemePackage {
    val file = manifest.variants[id] ?: return this
    val layout = File(rootDirPath).child(file).readThemeJson()
    return copy(
            manifest =
                manifest.copy(
                    width = layout.getInt("width"),
                    height = layout.getInt("height"),
                    variants = emptyMap(),
                ),
            widgets = ThemePackage.parseWidgets(layout, 2),
            componentRoots = emptySet(),
            componentDesign = emptyMap(),
        )
        .also { it.scene }
}
