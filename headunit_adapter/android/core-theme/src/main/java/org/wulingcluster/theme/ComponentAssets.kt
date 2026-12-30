package org.wulingcluster.theme

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/**
 * The built-in catalogue uses the same V2 drawing nodes as an authored theme. Only the
 * catalogue index is read eagerly. Layouts are decoded once and never own a user's files.
 */
internal object ComponentAssets {
    private const val ROOT = "/org/wulingcluster/theme/components/"
    private val pathPattern = Regex("[a-z0-9_-]+/[a-z0-9_-]+\\.json")
    private val identifier = Regex("[a-z][a-z0-9_-]{0,63}")

    private fun json(path: String): JSONObject {
        val input = requireNotNull(javaClass.getResourceAsStream(ROOT + path)) { "缺少内置布局 $path" }
        return input.bufferedReader(Charsets.UTF_8).use { parseThemeJson(it.readText()) }
    }

    /** Keep the group and its default geometry exactly as the author saved them. */
    internal class Layout(val doc: ThemePackage) {
        val root = doc.widgets.first()
        val children by lazy {
            doc.widgets.drop(1).map {
                it.copy(parentId = if (it.parentId == root.id) "" else it.parentId,
                    zIndex = it.zIndex - root.zIndex)
            }
        }

        fun withChildren(items: List<ThemeWidget>, width: Int, height: Int): ThemePackage {
            val frame = root.copy(width = width, height = height)
            val nodes = items.map {
                it.copy(parentId = it.parentId.ifEmpty { frame.id }, zIndex = frame.zIndex + it.zIndex)
            }
            return doc.copy(widgets = listOf(frame) + nodes, manifest = doc.manifest.copy(
                width = width.coerceIn(32, 4096), height = height.coerceIn(32, 2160)))
        }
    }

    internal fun decode(layout: JSONObject, id: String): Layout {
        require(identifier.matches(id)) { "内置组件标识无效 $id" }
        val nodes = ThemePackage.parseWidgets(layout, 2)
        val root = nodes.firstOrNull()
        require(root != null && root.parentId.isEmpty() && root.type == WidgetType.GROUP &&
            !root.locked && root.label.isNotBlank() && nodes.drop(1).all { it.parentId.isNotEmpty() }) {
            "内置布局 $id 需要唯一、可编辑的根分组"
        }
        val manifest = ThemeManifest("template_$id", root.label, modelId = "MULTI_XG10",
            width = root.width.coerceIn(32, 4096), height = root.height.coerceIn(32, 2160))
        val doc = ThemePackage(manifest, nodes, componentRoots = setOf(root.id))
        doc.scene // Check IDs, parents, depth, geometry and behaviour rules before publishing.
        return Layout(doc)
    }

    private class Entry(o: JSONObject) {
        val kind = if (o.has("kind")) ClusterComponent.valueOf(o.getString("kind")) else null
        val id = kind?.name?.lowercase() ?: o.getString("id")
        val family = o.optString("family", "layout")
        val group = kind?.group ?: ComponentGroup.valueOf(o.getString("group"))
        val accents: Set<String> = o.optJSONArray("accent")?.let { a ->
            (0 until a.length()).mapTo(linkedSetOf()) { a.getString(it) }
        }.orEmpty()
        private val variants = listOf("layout", "compact", "footer").filter { o.has(it) }.associateWith { key ->
            val path = o.getString(key)
            require(pathPattern.matches(path) && path.substringBefore('/') == id) { "无效的布局路径 $path" }
            lazy {
                val layout = decode(json(path), id)
                require(layout.doc.scene.nodes.keys.containsAll(accents)) { "强调色节点不存在 $path" }
                require(kind == null || layout.doc.assets().isEmpty()) { "原生组件不能依赖外部文件 $path" }
                layout
            }
        }
        init {
            require(identifier.matches(id) && "layout" in variants && family in
                setOf("basic", "complex", "road", "special", "gauge", "layout")) { "内置组件目录项无效 $id" }
        }
        fun layout(variant: String) = variants.getValue(variant).value
    }

    private val entries = json("catalog.json").let { index ->
        require(index.getInt("schemaVersion") == 2)
        val rows = index.getJSONArray("components")
        List(rows.length()) { Entry(rows.getJSONObject(it)) }.also { entries ->
            require(entries.distinctBy { it.id }.size == entries.size) { "内置组件标识重复" }
        }
    }
    private val native = entries.filter { it.kind != null }.associateBy { checkNotNull(it.kind) }
    private val byFamily = native.keys.groupBy { native.getValue(it).family }.mapValues { it.value.toSet() }
    val kinds: Set<ClusterComponent> get() = native.keys
    fun kinds(family: String): Set<ClusterComponent> = byFamily[family].orEmpty()
    fun accents(kind: ClusterComponent) = native.getValue(kind).accents
    fun layout(kind: ClusterComponent, variant: String = "layout") = native.getValue(kind).layout(variant)
    fun children(kind: ClusterComponent, variant: String = "layout") = layout(kind, variant).children

    // Additional author-defined templates need no new native component or renderer.
    private val bundled = entries.filter { it.kind == null }
    fun groupOf(pkg: ThemePackage) = bundled.firstOrNull { "template_" + it.id == pkg.manifest.id }?.group

    fun bundled(cacheDir: File): List<ThemePackage> = bundled.map { item ->
        val doc = item.layout("layout").doc
        materialize(doc, File(cacheDir, "component-assets/" + item.id)) { path ->
            javaClass.getResourceAsStream(ROOT + item.id + "/" + path)
        }
    }

    /** Only trusted catalogue entries can request bundled assets. The regular library
     * insert then copies these into the project and rewrites references for sharing. */
    @Synchronized internal fun materialize(
        doc: ThemePackage, dir: File, source: (String) -> java.io.InputStream?,
    ): ThemePackage {
        val files = doc.assets()
        if (files.isEmpty()) return doc.copy()
        require(files.size <= 1020)
        var remaining = 88L shl 20
        for (path in files) {
            require(path.startsWith("assets/") || path.startsWith("fonts/"))
            val file = dir.child(path)
            file.parentFile?.mkdirs()
            val tmp = File.createTempFile(".component-", ".tmp", file.parentFile)
            try {
                remaining -= requireNotNull(source(path)) { "缺少组件素材 $path" }.use {
                    it.copyBounded(tmp, minOf(16L shl 20, remaining))
                }
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        }
        return doc.copy(rootDirPath = dir.absolutePath)
    }
}
