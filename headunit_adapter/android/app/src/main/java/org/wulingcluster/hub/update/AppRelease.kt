package org.wulingcluster.hub.update

import org.json.JSONObject

internal enum class UpdateSource(val label: String) {
    AUTO("自动"), GITEE("Gitee"), GITHUB("GitHub");

    val repository: String get() = when (this) {
        GITEE -> "gitee.com/cc_ff_ee/wuling_cluster_update"
        GITHUB -> "github.com/ccffee-jc/wuling_cluster"
        AUTO -> error("需要指定更新来源")
    }

    val latestUrl: String get() = when (this) {
        GITEE -> "https://gitee.com/api/v5/repos/${repository.substringAfter('/')}/releases/latest"
        GITHUB -> "https://api.github.com/repos/${repository.substringAfter('/')}/releases/latest"
        AUTO -> error("需要指定更新来源")
    }
}

internal data class AppRelease(
    val tag: String,
    val versionCode: Long,
    val size: Long,
    val sha256: String,
    val notes: String,
    val source: UpdateSource,
) {
    val fileName get() = "WulingClusterHub-$tag.apk"
    fun downloadUrl(from: UpdateSource) = "https://${from.repository}/releases/download/$tag/$fileName"
    fun cached() = JSONObject().put("tag", tag).put("source", source.name)
        .put("size", size).put("hash", sha256).put("notes", notes).toString()
}

internal object ReleaseCatalog {
    private val tagPattern = Regex("""v(0|[1-9]\d{0,5})\.(0|[1-9]\d?)\.(0|[1-9]\d?)""")
    private val digestPattern = Regex("[a-fA-F0-9]{64}")
    private val footer = Regex("""\nversionCode: (\d+)\nsize: (\d+)\nSHA256: ([a-fA-F0-9]{64})$""")
    private const val MAX_APK_BYTES = 128L * 1024 * 1024

    fun restore(raw: String?): AppRelease? = raw?.let {
        runCatching {
            val data = JSONObject(it)
            val source = UpdateSource.valueOf(data.getString("source"))
            val tag = data.getString("tag")
            val size = data.getLong("size")
            val hash = data.getString("hash")
            require(source != UpdateSource.AUTO && size in 1..MAX_APK_BYTES && digestPattern.matches(hash))
            AppRelease(tag, versionCode(tag), size, hash, data.getString("notes"), source)
        }.getOrNull()
    }

    // Keep this identical to the stable tag calculation in Release Signed APK.
    fun versionCode(tag: String): Long {
        val (major, minor, patch) = requireNotNull(tagPattern.matchEntire(tag)).destructured
        return (major.toLong() * 10000 + minor.toLong() * 100 + patch.toLong()).also {
            require(it in 1..2_100_000_000L)
        }
    }

    fun parse(source: UpdateSource, raw: String): AppRelease {
        val data = JSONObject(raw)
        require(data.get("prerelease") == false && !data.optBoolean("draft"))
        val tag = data.getString("tag_name")
        val code = versionCode(tag)
        val assets = data.getJSONArray("assets")
        val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.single {
            it.optString("name") == "WulingClusterHub-$tag.apk"
        }
        var body = data.optString("body").replace("\r\n", "\n").trim()
        val size: Long
        val digest: String
        if (source == UpdateSource.GITEE) {
            val info = requireNotNull(footer.find(body))
            val (version, length, hash) = info.destructured
            require(version.toLong() == code)
            size = length.toLong()
            digest = hash
            body = body.take(info.range.first)
        } else {
            require(source == UpdateSource.GITHUB && asset.getString("state") == "uploaded")
            size = asset.getLong("size")
            val value = asset.getString("digest")
            require(value.startsWith("sha256:"))
            digest = value.removePrefix("sha256:")
        }
        require(size in 1..MAX_APK_BYTES && digestPattern.matches(digest))
        val release = AppRelease(tag, code, size, digest.lowercase(), notes(body), source)
        // Never trust an arbitrary asset URL or a link in a changelog.
        require(asset.getString("browser_download_url") == release.downloadUrl(source))
        return release
    }

    private fun notes(body: String): String =
        body.substringAfter("### 本次更新", "")
            .substringBefore("<details>").substringBefore("### 附件说明")
            .replace(Regex("""\[查看 [^\n]*?完整差异]\([^\n]*\)"""), "")
            .replace(Regex("""\\([\\\x60*_\[\]~|!#])"""), "$1")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
            .lineSequence().map { line ->
                if (line.startsWith("- ")) "• " + line.drop(2).trim() else line.removePrefix("#### ").trim()
            }
            .joinToString("\n").trim().take(12000).ifBlank { "此版本暂无详细更新说明。" }
}
