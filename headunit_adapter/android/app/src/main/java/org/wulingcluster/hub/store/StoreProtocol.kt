package org.wulingcluster.hub.store

import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.wulingcluster.theme.ThemeManifest

data class StoreInfo(
    val repositoryId: String,
    val name: String,
    val description: String,
    val themeCount: Int,
    val upload: Boolean,
    val reviewRequired: Boolean,
    val like: Boolean,
    val download: Boolean,
    val inviteRequired: Boolean,
    val maxUploadBytes: Long,
    val version: String,
    val categories: List<String> = emptyList(),
    val updateReviewRequired: Boolean = reviewRequired,
    val models: List<String> = listOf("F510S", "F510C", "F410S"),
)

data class StoreVersion(
    val id: String,
    val version: String,
    val minAppVersionCode: Int,
    val minAppVersionName: String,
    val supportedModels: List<String>,
    val size: Long,
    val sha256: String,
    val minRuntime: Int,
    val schemaVersion: Int,
    val changelog: String,
    val publishedAt: String,
    val hasDay: Boolean,
    val hasNight: Boolean,
)

data class StoreTheme(
    val id: String,
    val name: String,
    val author: String,
    val description: String,
    val category: String,
    val tags: List<String>,
    val likes: Int,
    val downloads: Int,
    val liked: Boolean,
    val latest: StoreVersion,
    val owned: Boolean,
)

data class StorePage(
    val items: List<StoreTheme>,
    val total: Int,
)

data class StoreUpload(
    val id: String,
    val themeId: String,
    val name: String,
    val version: String,
    val status: String,
    val reason: String,
    val createdAt: String,
    val likes: Int,
    val downloads: Int,
)

data class StoreRecord(
    val themeId: String,
    val version: String,
    val source: String,
    val uploaded: Boolean,
    val localId: String,
    val name: String,
    val author: String,
    val description: String,
    val supportedModels: List<String>,
    val category: String,
    val tags: List<String>,
    val versionId: String = "",
    val sha256: String = "",
    val createdAt: Long = 0,
    val repositoryId: String = "",
) {
    internal fun encode() = JSONObject()
        .put("themeId", themeId).put("version", version).put("source", source)
        .put("uploaded", uploaded).put("localId", localId).put("name", name)
        .put("author", author).put("description", description).put("models", JSONArray(supportedModels))
        .put("category", category).put("tags", JSONArray(tags)).put("versionId", versionId)
        .put("sha256", sha256).put("createdAt", createdAt).put("repositoryId", repositoryId)
        .toString()

    internal companion object {
        fun decode(raw: String) = with(JSONObject(raw)) {
            StoreRecord(
                getString("themeId"), getString("version"), getString("source"),
                getBoolean("uploaded"), getString("localId"), getString("name"),
                getString("author"), getString("description"), strings("models"),
                getString("category"), strings("tags"), optString("versionId"),
                optString("sha256"), optLong("createdAt"), optString("repositoryId"),
            )
        }
    }
}

internal const val MAX_STORE_BYTES = 100L * 1024 * 1024
internal const val STORE_RUNTIME = ThemeManifest.SUPPORTED_RUNTIME
private val identifier = Regex("[A-Za-z0-9_-]{1,128}")
private val semanticVersion = Regex("[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}")
private val digest = Regex("[0-9a-f]{64}")
private val unsafeText = Regex("[\\p{Cc}\\p{Cf}&&[^\\n]]")
private val pathSegment = Regex("[A-Za-z0-9._~-]{1,128}")

/** Remote IDs never supply URLs. The only cleartext exception is debug ADB reverse. */
internal fun canonicalSource(raw: String, debug: Boolean): String {
    val address = raw.trim()
    require(address.isNotEmpty()) { "请先在设置中填写仪表源地址" }
    require(address.length <= 512) { "仪表源地址过长" }
    val error = "请输入有效的 HTTPS 仪表源地址，不要包含账号、密码、参数或片段"
    val uri = runCatching { URI(address).parseServerAuthority() }.getOrNull()
        ?: throw IllegalArgumentException(error)
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT) ?: throw IllegalArgumentException(error)
    val path = uri.rawPath.orEmpty().trimEnd('/')
    require(
        (scheme == "https" || debug && scheme == "http" && host == "127.0.0.1") &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.port == -1 || uri.port in 1..65535) && !host.endsWith('.') &&
            '%' !in host && (path.isEmpty() || path.drop(1).split('/').all {
                it != "." && it != ".." && it.matches(pathSegment)
            })
    ) { error }
    val standardPort = if (scheme == "https") 443 else 80
    val port = uri.port.takeUnless { it == -1 || it == standardPort }?.let { ":$it" }.orEmpty()
    return "$scheme://$host$port$path"
}

internal fun storeId(value: String) = value.also {
    require(identifier.matches(it)) { "仪表源返回的编号无效" }
}

internal fun query(vararg fields: Pair<String, Any?>) =
    fields.filter { it.second != null && it.second != "" }.joinToString("&") {
        it.first + "=" + URLEncoder.encode(it.second.toString(), "UTF-8")
    }

private fun String.display(max: Int = 160, multiline: Boolean = false): String {
    val clean = take(max).replace(unsafeText, "").trim()
    return if (multiline) clean else clean.replace('\n', ' ')
}
private fun JSONObject.text(key: String, max: Int = 160) =
    (opt(key) as? String).orEmpty().display(max, key in listOf("description", "changeLog", "reason"))
private fun JSONObject.strings(key: String, maxCount: Int = 64): List<String> {
    val values = optJSONArray(key) ?: return emptyList()
    require(values.length() <= maxCount) { "仪表源返回的数据过多" }
    return List(values.length()) { (values.opt(it) as? String).orEmpty().display() }
        .filter(String::isNotBlank).distinct()
}
private fun JSONObject.positiveInt(key: String): Int {
    val value = get(key)
    require(value is Number && value.toString().toIntOrNull() != null && value.toInt() > 0) {
        "仪表源返回的兼容性信息无效"
    }
    return value.toInt()
}
private fun JSONObject.releaseNumber() = getString("version").also {
    require(it.matches(semanticVersion)) { "主题版本号无效" }
}

internal fun JSONObject.toStoreInfo(): StoreInfo {
    require(optString("type") == "wuling-theme-repository") { "当前地址不是有效的仪表主题源" }
    require(positiveInt("apiVersion") == 1) { "仪表源协议版本不兼容，请升级基座或更换仪表源" }
    val flags = getJSONObject("features")
    require(!optBoolean("maintenance")) { "仪表源正在维护，请稍后重试" }
    require(flags.optBoolean("browse", true)) { "仪表源暂未开放浏览" }
    return StoreInfo(
        storeId(getString("repositoryId")), text("name").ifBlank { "仪表商店" },
        text("description", 2048), optInt("themeCount").coerceAtLeast(0),
        flags.optBoolean("upload"), flags.optBoolean("reviewRequired", true),
        flags.optBoolean("like"), flags.optBoolean("download"),
        flags.optBoolean("inviteRequired"),
        optLong("maxUploadBytes", MAX_STORE_BYTES).coerceIn(0L, MAX_STORE_BYTES),
        text("version").ifEmpty { "API v1" }, strings("categories", 256),
        flags.optBoolean("updateReviewRequired", flags.optBoolean("reviewRequired", true)),
        if (has("models")) strings("models", 64).map(::storeId) else listOf("F510S", "F510C", "F410S"),
    )
}

internal fun JSONObject.toStoreVersion(): StoreVersion {
    val hash = getString("sha256").lowercase(Locale.ROOT)
    val bytes = getLong("size")
    require(hash.matches(digest) && bytes > 0) { "主题文件摘要或大小无效" }
    return StoreVersion(
        storeId(getString("id")), releaseNumber(), positiveInt("minAppVersionCode"),
        text("minAppVersionName", 64), strings("models", 32).map(::storeId), bytes, hash, positiveInt("minRuntime"),
        positiveInt("schemaVersion"), text("changeLog", 4096), text("publishedAt"),
        optBoolean("hasDay"), optBoolean("hasNight"),
    )
}

internal fun JSONObject.toStoreTheme() = StoreTheme(
    storeId(getString("id")), text("name"), text("author"), text("description", 8192),
    text("category"), strings("tags"), optInt("likeCount").coerceAtLeast(0),
    optInt("downloadCount").coerceAtLeast(0), optBoolean("liked"),
    getJSONObject("latest").toStoreVersion(), optBoolean("owned"),
)

internal fun JSONObject.toStoreUpload() = StoreUpload(
    storeId(getString("id")), storeId(getString("themeId")), text("name"),
    releaseNumber(), text("status"), text("reason", 2048), text("createdAt"),
    optInt("likeCount").coerceAtLeast(0), optInt("downloadCount").coerceAtLeast(0),
)

internal fun <T> JSONObject.items(max: Int, convert: (JSONObject) -> T): List<T> {
    val list = getJSONArray("items")
    require(list.length() <= max) { "仪表源返回的列表过长" }
    return List(list.length()) { convert(list.getJSONObject(it)) }
}

internal fun incompatibilityReason(v: StoreVersion, versionCode: Int, model: String): String? = when {
    v.size !in 1..MAX_STORE_BYTES -> "主题包大小超出限制"
    v.schemaVersion != 2 -> "主题格式不支持，请升级基座"
    v.minRuntime !in 1..STORE_RUNTIME -> "请升级基座以支持主题运行时 " + v.minRuntime
    v.minAppVersionCode < 1 -> "主题的最低基座版本无效"
    v.minAppVersionCode > versionCode -> "请升级基座至 " +
        v.minAppVersionName.ifBlank { "版本代码 " + v.minAppVersionCode } + " 或更高版本"
    model.isNotBlank() && v.supportedModels.isNotEmpty() && model !in v.supportedModels ->
        "当前车型不兼容"
    else -> null
}
