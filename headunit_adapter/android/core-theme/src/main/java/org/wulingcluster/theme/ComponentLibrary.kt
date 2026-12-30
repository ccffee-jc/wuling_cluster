package org.wulingcluster.theme

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Private snapshots. Both the library and the document own complete, independent trees and
 * resources. Neither rendering nor sharing needs to resolve a component from this directory.
 * File operations (including insert) should be called off the UI thread.
 */
class ComponentLibrary(filesDir: File) {
    private val root = File(filesDir, "components")
    private val themes = File(filesDir, "themes")
    private val archive = ThemeArchive(root)

    fun list(): List<ThemePackage> =
        root.listFiles().orEmpty().asSequence()
            .filter { it.name.matches(LIBRARY_ID) && it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
            .sortedByDescending { File(it, "project.json").lastModified() }
            .mapNotNull { dir ->
                runCatching { archive.load(dir) }.getOrNull()?.takeIf { it.manifest.id == dir.name }
            }
            .toList()

    fun save(
        source: ThemePackage, rootId: String, name: String, replaceId: String? = null,
    ): ThemePackage {
        val id = replaceId ?: "component_${UUID.randomUUID()}"
        val destination = libraryDirectory(id)
        val label = name.trim()
        require(label.length in 1..256) { "组件名称须为 1 至 256 个字符" }
        val snapshot = source.snapshot(rootId, id, label)
        synchronized(fileLock) {
            val previous = if (replaceId != null) {
                require(destination.isDirectory) { "原组件已删除，请另存为新组件" }
                archive.load(destination).also { require(it.manifest.id == id) }
            } else {
                require(destination.mkdirs()) { "无法创建组件目录" }
                null
            }
            try {
                // The existing project continues to reference its own files until the atomic save.
                val saved = withAssets(snapshot, destination, archive::save)
                if (previous != null) {
                    val unused = previous.assets().toSet() - saved.assets().toSet()
                    unused.forEach { runCatching { destination.child(it).delete() } }
                }
                return saved
            } catch (e: Exception) {
                if (previous == null) destination.deleteRecursively()
                throw e
            }
        }
    }

    fun delete(id: String): Boolean = synchronized(fileLock) {
        val dir = libraryDirectory(id)
        dir.isDirectory && dir.deleteRecursively()
    }

    private fun libraryDirectory(id: String): File {
        require(id.matches(LIBRARY_ID)) { "无效组件标识" }
        return root.child(id).also { require(!Files.isSymbolicLink(it.toPath())) }
    }

    /**
     * Existing image, font, car-skin and video pickers write to themes/<id>. A hidden scratch
     * directory keeps these imports away from the user's theme list, including while editing
     * a copy of an existing template. Only save() publishes the result to the library.
     */
    fun workspace(template: ThemePackage?): ThemePackage = synchronized(fileLock) {
        val id = ".component-${UUID.randomUUID()}"
        val dir = themes.child(id)
        val snapshot = if (template == null) {
            val group = ThemeWidget(UUID.randomUUID().toString(), "新组件", WidgetType.GROUP, 0, 0, 400, 200)
            ThemePackage(
                ThemeManifest(id, group.label, modelId = "MULTI_XG10", width = group.width, height = group.height),
                listOf(group), componentRoots = setOf(group.id),
            )
        } else {
            template.snapshot(template.singleRoot().id, id, template.manifest.name)
        }
        require(dir.mkdirs()) { "无法创建组件工作区" }
        try {
            withAssets(snapshot, dir) { it }
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    fun discardWorkspace(pkg: ThemePackage) {
        val id = pkg.manifest.id
        if (!id.matches(WORKSPACE_ID)) return
        synchronized(fileLock) {
            val dir = themes.child(id)
            if (File(pkg.rootDirPath).absoluteFile == dir.absoluteFile && !Files.isSymbolicLink(dir.toPath())) {
                dir.deleteRecursively()
            }
        }
    }

    /** The inserted root is the first appended node. Duplicate slot names are made unique. */
    fun insert(target: ThemePackage, template: ThemePackage, parentId: String = ""): ThemePackage {
        val parent = parentId.takeIf { it.isNotEmpty() }?.let {
            requireNotNull(target.scene.world[it]) { "找不到父级" }.also { group ->
                require(group.type == WidgetType.GROUP && !group.locked) { "请先选择未锁定的分组" }
            }
        }
        val width = parent?.width ?: target.manifest.width
        val height = parent?.height ?: target.manifest.height
        val initial = template.singleRoot()
        val component = template.snapshot(initial.id, template.manifest.id, template.manifest.name)
        val root = component.widgets.first()
        require(target.widgets.size + component.widgets.size <= 1000) { "添加后节点数量将超过 1000" }
        val scale = min(width.toFloat() / root.width, height.toFloat() / root.height)
        val fitted = if (scale >= 1f) component else component.resizeComponent(
            root.id, (root.width * scale).roundToInt().coerceIn(1, width),
            (root.height * scale).roundToInt().coerceIn(1, height), ComponentResize.STRETCH,
        )
        val ids = fitted.widgets.associate { it.id to UUID.randomUUID().toString() }
        val slots = target.widgets.filter { it.type == WidgetType.VIDEO_SLOT }.mapTo(hashSetOf()) { it.slotName }
        val notices = (target.manifest.thirdPartyNotices + template.manifest.thirdPartyNotices).distinct()
        require(notices.size <= 64) { "组件素材许可条目过多" }
        return synchronized(fileLock) {
            withAssets(fitted, File(target.rootDirPath)) { copied ->
                val nodes = copied.widgets.map { w ->
                    val isRoot = w.id == root.id
                    w.copy(
                        id = ids.getValue(w.id),
                        parentId = if (isRoot) parentId else ids.getValue(w.parentId),
                        x = if (isRoot) (width - w.width) / 2 else w.x,
                        y = if (isRoot) (height - w.height) / 2 else w.y,
                        slotName = if (w.type == WidgetType.VIDEO_SLOT) slots.uniqueName(w.slotName) else w.slotName,
                    )
                }
                target.copy(
                    manifest = target.manifest.copy(thirdPartyNotices = notices),
                    widgets = target.widgets + nodes,
                    componentRoots = target.componentRoots + copied.componentRoots.map(ids::getValue),
                    componentDesign = target.componentDesign + copied.componentDesign.mapKeys { ids.getValue(it.key) },
                ).also { it.scene } // Validate the combined depth, dimensions and identifiers before returning.
            }
        }
    }

    private fun MutableSet<String>.uniqueName(value: String): String {
        val base = value.ifBlank { "center" }
        var trial = base
        var count = 1
        while (!add(trial)) {
            val suffix = "_${++count}"
            trial = base.take(128 - suffix.length) + suffix
        }
        return trial
    }

    private fun ThemePackage.singleRoot(): ThemeWidget =
        requireNotNull(widgets.singleOrNull { it.parentId.isEmpty() }) { "组件需要一个根节点" }

    /** Rebase the selected subtree, retaining nested anchors and the original draw order. */
    private fun ThemePackage.snapshot(rootId: String, id: String, name: String): ThemePackage {
        val selected = requireNotNull(scene.nodes[rootId]) { "找不到组件节点" }
        val subtree = widgets.filter { it.id == rootId || scene.isChild(it.id, rootId) }
        val topSafety = scene.world.getValue(rootId).topSafety
        val group = if (selected.type == WidgetType.GROUP) {
            selected.copy(label = name, parentId = "", anchor = 0, x = 0, y = 0, topSafety = topSafety)
        } else {
            ThemeWidget(
                UUID.randomUUID().toString(), name, WidgetType.GROUP, 0, 0,
                selected.width, selected.height, zIndex = selected.zIndex, topSafety = topSafety,
            )
        }
        val children = subtree.mapNotNull {
            when (it.id) {
                group.id -> null
                rootId -> it.copy(parentId = group.id, x = 0, y = 0, anchor = 0)
                else -> it
            }
        }
        val nodes = listOf(group) + children
        val keys = nodes.mapTo(hashSetOf()) { it.id }
        require(group.width <= 4096 && group.height <= 2160) { "请将组件尺寸缩小到 4096 × 2160 以内" }
        val manifest = ThemeManifest(
            id, name, modelId = manifest.modelId, width = maxOf(32, group.width), height = maxOf(32, group.height),
            thirdPartyNotices = manifest.thirdPartyNotices,
        )
        return ThemePackage(
            manifest, nodes, rootDirPath,
            componentRoots = componentRoots.intersect(keys) + group.id,
            componentDesign = componentDesign.filterKeys { it in keys },
        ).also { it.scene }
    }

    /**
     * Content-based names preserve existing files on replacement and deduplicate repeated
     * insertions. Roll back only files created by this operation if a copy or validation fails.
     */
    private fun <T> withAssets(pkg: ThemePackage, destination: File, use: (ThemePackage) -> T): T {
        val assets = pkg.assets()
        val created = mutableListOf<File>()
        try {
            val paths = mutableMapOf<String, String>()
            if (assets.isNotEmpty()) {
                require(pkg.rootDirPath.isNotBlank() && destination.path.isNotBlank()) { "组件素材目录无效" }
                require(assets.size <= 1020) { "组件素材过多" }
                archive.checkResources(pkg)
                val source = File(pkg.rootDirPath)
                var bytes = 0L
                for (path in assets) {
                    val file = source.child(path)
                    require(file.length() <= 16L shl 20) { "单个素材不能超过 16 MiB" }
                    bytes += file.length()
                    require(bytes < 88L shl 20) { "组件素材总量过大" }
                    val key = file.contentKey()
                    val out = path.substringBefore('/') + "/shared/" + key + "." + file.extension.lowercase()
                    val dest = destination.child(out)
                    if (dest.exists()) {
                        require(dest.isFile && dest.contentKey() == key) { "素材同名冲突" }
                    } else {
                        dest.parentFile?.mkdirs()
                        val tmp = File.createTempFile(".copy-", ".tmp", dest.parentFile)
                        try {
                            file.inputStream().use { it.copyBounded(tmp, 16L shl 20) }
                            Files.move(tmp.toPath(), dest.toPath())
                            created += dest
                        } finally {
                            tmp.delete()
                        }
                    }
                    paths[path] = out
                }
            }
            val copy = pkg.copy(
                rootDirPath = destination.path,
                widgets = if (paths.isEmpty()) pkg.widgets else pkg.widgets.map { it.remapAssets(paths) },
                componentDesign = if (paths.isEmpty()) pkg.componentDesign else pkg.componentDesign.mapValues { (_, d) ->
                    d.mapAssets { paths[it] ?: it }
                },
            )
            return use(copy)
        } catch (e: Exception) {
            created.forEach { it.delete() }
            throw e
        }
    }

    private fun File.contentKey(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().buffered().use { src ->
            val buffer = ByteArray(16384)
            while (true) {
                val n = src.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun ThemeWidget.remapAssets(paths: Map<String, String>): ThemeWidget {
        fun path(value: String) = paths[value] ?: value
        fun style(s: WallpaperStyle) = s.copy(asset = path(s.asset), poster = path(s.poster))
        val skin = carSkin?.takeIf { it.images.isNotEmpty() }
        return copy(
            assetDark = path(assetDark), assetLight = path(assetLight), fontPath = path(fontPath),
            params = skin?.let { CarSkin.of(it.images.mapValues { entry -> path(entry.value) }, it.custom).params(params) }
                ?: params,
            wallpaper = wallpaper?.copy(rules = wallpaper.rules.map {
                it.copy(style = style(it.style), additionalStyles = it.additionalStyles.map(::style))
            }),
            effects = effects?.mapAssets(::path),
        )
    }

    private companion object {
        val LIBRARY_ID = Regex("component_[a-f0-9-]{36}")
        val WORKSPACE_ID = Regex("\\.component-[a-f0-9-]{36}")
        val fileLock = Any()
    }
}

/**
 * Tight bounds around all drawable descendants, including other pages and hidden states.
 * A standalone workspace moves the content to its new canvas origin. In an ordinary theme
 * the children remain fixed in world space even with nested, centre/right-anchored groups.
 */
fun ThemePackage.fitComponentRoot(
    id: String, resizeCanvas: Boolean = manifest.id.startsWith(".component-") && scene.nodes[id]?.parentId == "",
): ThemePackage {
    val root = requireNotNull(scene.nodes[id]) { "找不到组件" }
    require(root.type == WidgetType.GROUP && !scene.world.getValue(id).locked) { "请选择未锁定的组件" }
    val items = scene.ordered.filter { it.type != WidgetType.GROUP && scene.isChild(it.id, id) }
    require(items.isNotEmpty()) { "请先添加组件内容" }
    val left = items.minOf { it.x }
    val top = items.minOf { it.y }
    val width = items.maxOf { it.x + it.width } - left
    val height = items.maxOf { it.y + it.height } - top
    require(width <= 8192 && height <= 8192) { "组件内容范围过大" }
    val resized = root.copy(width = width, height = height)
    val placed = if (resizeCanvas) {
        require(widgets.singleOrNull { it.parentId.isEmpty() }?.id == id) { "仅可调整独立组件的画布" }
        require(width <= 4096 && height <= 2160) { "组件内容超过画布最大尺寸" }
        resized.copy(x = 0, y = 0, anchor = 0)
    } else scene.place(resized, left, top)
    return copy(
        manifest = if (resizeCanvas) manifest.copy(width = maxOf(32, width), height = maxOf(32, height)) else manifest,
        widgets = widgets.map { n ->
            when {
                n.id == id -> placed
                n.parentId != id -> n
                else -> {
                    val w = scene.world.getValue(n.id)
                    n.copy(
                        x = w.x - left - (width - n.width) * (n.anchor % 3) / 2,
                        y = w.y - top - (height - n.height) * (n.anchor / 3) / 2,
                    )
                }
            }
        },
        componentDesign = componentDesign - id,
    ).also { it.scene }
}
