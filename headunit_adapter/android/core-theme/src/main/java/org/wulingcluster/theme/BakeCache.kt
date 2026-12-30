package org.wulingcluster.theme

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * Device-local drawing order decisions. One byte per node/page/mode, never the source graph,
 * bitmaps or vehicle samples. Cache failures must not block display.
 */
internal class BakeCache private constructor(private val file: File, private val key: ByteArray) {
    fun backdrop(page: Int, dark: Boolean): File =
        File(
            file.parentFile,
            file.nameWithoutExtension + "-$page-" + (if (dark) "n" else "d") + ".pixels",
        )

    companion object {
        private const val VERSION = 2
        private const val MAX_BYTES = 2L * 1024 * 1024
        private const val MAX_FILES = 64

        fun create(
            dir: File,
            theme: ThemePackage,
            model: String,
            platform: String = "",
        ): BakeCache {
            val hash = MessageDigest.getInstance("SHA-256")
            fun field(value: String) {
                hash.update(value.toByteArray(Charsets.UTF_8))
                hash.update(0)
            }
            field("theme-bake-$VERSION")
            field(model)
            field(platform)
            field(theme.manifest.toJson().toString())
            // A new template can change the painted leaves without changing the saved instrument.
            field(theme.renderLayout.toLayoutJson().toString())
            val buffer = ByteArray(16384)
            for (path in theme.assets().sorted()) {
                val asset = File(theme.rootDirPath).child(path)
                field(path)
                field(asset.length().toString())
                asset.inputStream().use { stream ->
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        hash.update(buffer, 0, count)
                    }
                }
            }
            val key = hash.digest()
            val name = key.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            return BakeCache(File(dir, "$name.bake"), key)
        }
    }

    fun read(
        keys: List<Pair<Int, Boolean>>,
        nodes: List<BakedNode>,
    ): Map<Pair<Int, Boolean>, BakeLayout>? =
        runCatching {
                val size = key.size + nodes.size * keys.size
                if (file.length() != size + 4L) return null
                val bytes = ByteArray(size)
                java.io.DataInputStream(file.inputStream().buffered()).use { stream ->
                    stream.readFully(bytes)
                    if (stream.readInt() != CRC32().apply { update(bytes) }.value.toInt())
                        return null
                }
                if (!bytes.copyOf(key.size).contentEquals(key)) return null
                var at = key.size
                keys.associateWith { (page, dark) ->
                    val layout = BakeLayout(bytes.copyOfRange(at, at + nodes.size))
                    at += nodes.size
                    for ((i, node) in nodes.withIndex()) {
                        val role = layout[i]
                        if (node.possible(page, dark) == (role == Layer.ABSENT)) return null
                        if (role == Layer.ABSENT || role == Layer.DRAW) continue
                        if (
                            node.widget.topSafety ||
                                (if (role == Layer.TRACK) !node.track else !node.still)
                        )
                            return null
                    }
                    layout
                }
            }
            .getOrNull()

    fun write(layouts: Map<Pair<Int, Boolean>, BakeLayout>) {
        runCatching {
            val dir = checkNotNull(file.parentFile)
            dir.mkdirs()
            val temp = File.createTempFile("bake-", ".tmp", dir)
            try {
                java.io.DataOutputStream(temp.outputStream().buffered()).use { stream ->
                    val crc = CRC32()
                    stream.write(key)
                    crc.update(key)
                    for (layout in layouts.values) {
                        stream.write(layout.roles)
                        crc.update(layout.roles)
                    }
                    stream.writeInt(crc.value.toInt())
                }
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temp.delete()
            }
            var bytes = 0L
            dir.listFiles()
                ?.filter { it.extension == "bake" }
                ?.sortedByDescending { it.lastModified() }
                ?.forEachIndexed { i, entry ->
                    bytes += entry.length()
                    if (i >= MAX_FILES || bytes > MAX_BYTES) entry.delete()
                }
        }
    }
}
