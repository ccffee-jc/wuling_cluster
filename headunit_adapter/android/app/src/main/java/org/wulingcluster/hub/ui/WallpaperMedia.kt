package org.wulingcluster.hub.ui

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.wulingcluster.theme.WallpaperStyle

private const val FILE_LIMIT = 16L shl 20
private val imageTypes = setOf("jpg", "jpeg", "png", "webp")

/** A non-empty asset is an existing theme path. Other files must be copied before use. */
internal data class WallpaperMedia(val file: File, val asset: String = "") {
    val video get() = file.extension.equals("mp4", true)
    val stock get() = asset.startsWith("assets/") && !asset.startsWith("assets/custom/")
}

/** Draft settings follow saved settings so the latest per-asset edit takes precedence. */
internal class WallpaperVideoDefaults(styles: List<WallpaperStyle>) {
    private val videos = styles.filter { it.kind == "video" && it.asset.isNotEmpty() }
    val posters = videos.filter { it.poster.isNotEmpty() }.associate { it.asset to it.poster }
    private val rates = videos.associate { it.asset to it.fps }

    fun restore(asset: String, poster: String): WallpaperStyle {
        val base = WallpaperStyle(kind = "video", asset = asset, poster = poster)
        return rates[asset]?.let { base.copy(fps = it) } ?: base
    }
}

internal fun scanWallpaperMedia(root: File, folders: List<File>): List<WallpaperMedia> {
    val found = linkedMapOf<String, WallpaperMedia>()
    fun scan(folder: File, theme: Boolean) {
        // Removable drives can disappear or lose read permission mid-scan.
        try {
            folder.walkTopDown().maxDepth(if (theme) 12 else 2)
                .filter { file ->
                    val ext = file.extension.lowercase()
                    val supported = if (!theme) ext == "mp4" || ext in imageTypes
                        else if (folder.name == "videos") ext == "mp4" else ext in imageTypes
                    supported && file.isFile && file.canRead()
                }
                .take(if (theme) 1020 else 500)
                .forEach { file ->
                    val path = if (theme) file.relativeTo(root).invariantSeparatorsPath else ""
                    found.putIfAbsent(file.absolutePath, WallpaperMedia(file, path))
                }
        } catch (_: SecurityException) { /* Other sources remain available. */ }
    }
    scan(File(root, "assets"), true)
    scan(File(root, "videos"), true)
    folders.distinct().forEach { scan(it, false) }
    return found.values.map { it to it.file.lastModified() }.sortedByDescending { it.second }.map { it.first }
}

/** A document provider may supply only one stream, with no filename or known length. */
internal fun <T> InputStream.withWallpaperFile(cache: File, load: (WallpaperMedia) -> T): T {
    val header = ByteArray(12)
    val input = buffered()
    input.mark(header.size)
    var count = 0
    while (count < header.size) {
        val n = input.read(header, count, header.size - count)
        if (n <= 0) break
        count += n
    }
    input.reset()
    val movie = count == header.size && String(header, 4, 4, Charsets.US_ASCII) == "ftyp"
    val temp = File.createTempFile("wallpaper-", if (movie) ".mp4" else ".img", cache)
    try {
        temp.outputStream().use { out ->
            val buffer = ByteArray(32768)
            var size = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                require(size <= FILE_LIMIT) { "单个文件不能超过 16 MiB" }
                out.write(buffer, 0, n)
            }
        }
        return load(WallpaperMedia(temp))
    } finally {
        temp.delete()
    }
}

/** Read on the I/O dispatcher. Only hash files with matching lengths and media types. */
internal class WallpaperBatch(
    private val root: File,
    library: List<WallpaperMedia>,
    private val optimizeVideos: Boolean = false,
    private val load: (WallpaperMedia) -> WallpaperStyle,
) {
    private val candidates = library.filter { it.asset.isNotBlank() }
        .groupByTo(mutableMapOf()) { it.video to it.file.length() }
    private val fingerprints = mutableMapOf<File, ByteArray>()
    private val results = linkedMapOf<String, WallpaperStyle>()
    private val importedVideos = mutableSetOf<List<Byte>>()
    val styles get() = results.values.toList()

    private fun digest(file: File): ByteArray = fingerprints.getOrPut(file) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32768)
        file.inputStream().use { source ->
            while (true) {
                val size = source.read(buffer)
                if (size < 0) break
                hash.update(buffer, 0, size)
            }
        }
        hash.digest()
    }

    fun add(media: WallpaperMedia) {
        val size = media.file.length()
        require(size > 0 && media.file.canRead()) { "文件不可读或为空" }
        require(size <= FILE_LIMIT) { "单个文件不能超过 16 MiB" }
        val key = media.video to size
        val source = if (media.asset.isNotEmpty()) media else candidates[key]?.firstOrNull {
            it.file.canRead() && digest(it.file).contentEquals(digest(media.file))
        } ?: media
        if (source.asset in results) return
        // A re-encoded copy has a different digest and length. Match by the original
        // while its provider stream still exists, and only remember successful loads.
        val original = if (optimizeVideos && source.video) digest(source.file).asList() else null
        if (original != null && original in importedVideos) return
        val style = load(source)
        if (original != null) importedVideos.add(original)
        else if (source.asset.isEmpty()) {
            candidates.getOrPut(key) { mutableListOf() }.add(WallpaperMedia(File(root, style.asset), style.asset))
        }
        results[style.asset] = style
    }
}
