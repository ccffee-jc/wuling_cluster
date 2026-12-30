package org.wulingcluster.hub.store

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.StatFs
import android.util.LruCache
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.themeVehicleModels
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage

/** No background polling. Each operation captures a single repository and credential scope. */
class StoreRepository private constructor(context: Context) {
    companion object {
        @Volatile private var instance: StoreRepository? = null

        fun get(context: Context): StoreRepository = instance ?: synchronized(this) {
            instance ?: StoreRepository(context.applicationContext).also { instance = it }
        }
    }

    private val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val prefs = context.getSharedPreferences("theme_store", Context.MODE_PRIVATE)
    private val identity = StoreIdentity(context.noBackupFilesDir)
    private val downloadDir = File(context.cacheDir, "store-downloads")
    // 用户清除时保存的是空字符串，只有从未设置过才使用默认源。
    private val current = MutableStateFlow(prefs.getString("source", "https://theme.ccffee.fun").orEmpty())
    val source: StateFlow<String> = current.asStateFlow()

    private val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
    val appVersionCode = packageInfo.longVersionCode.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val appVersionName = packageInfo.versionName.orEmpty()
    val model: String get() {
        val link = Hub.link.value
        val id = if (link.vehicleFresh) link.deviceInfo.modelId else Hub.targetSelection.value
        return id.takeIf { it in themeVehicleModels }.orEmpty()
    }

    private val sources = ConcurrentHashMap<String, StoreInfo>()
    private val downloads = Mutex()
    private val images = Semaphore(2)
    private val previews = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun saveSource(url: String) {
        val canonical = if (url.isBlank()) "" else canonicalSource(url, debug)
        prefs.edit().putString("source", canonical).apply()
        current.value = canonical
    }

    suspend fun info(url: String = source.value): StoreInfo = withContext(Dispatchers.IO) {
        val address = canonicalSource(url, debug)
        val info = try {
            StoreHttp(address).json("info").toStoreInfo()
        } catch (e: JSONException) {
            throw IllegalArgumentException("仪表源缺少必要信息，请检查接口版本", e)
        }
        if (sources.size > 16) sources.clear()
        sources[address] = info
        info
    }

    private inner class Endpoint(val http: StoreHttp, val info: StoreInfo) {
        val scope = http.source + "#" + info.repositoryId

        fun checkActive() {
            check(source.value == http.source && sources[http.source]?.repositoryId == info.repositoryId) {
                "仪表源已变更，请重试"
            }
        }

        suspend fun token(required: Boolean = false) = identity.token(scope, required) {
            checkActive()
            http.json("identity", "POST").getString("token")
        }
    }

    private suspend fun <T> request(block: suspend Endpoint.() -> T): T {
        val address = canonicalSource(source.value, debug)
        return withContext(Dispatchers.IO) {
            val endpoint = Endpoint(StoreHttp(address), sources[address] ?: info(address))
            endpoint.checkActive()
            try {
                endpoint.block()
            } catch (e: JSONException) {
                throw IllegalArgumentException("仪表源返回的数据不完整，请检查接口版本", e)
            }
        }
    }

    suspend fun categories(): List<String> = request { info.categories }

    suspend fun themes(
        q: String = "",
        model: String = "",
        category: String = "",
        sort: String = "recommended",
        compatible: Boolean = false,
        liked: Boolean = false,
        page: Int = 1,
        pageSize: Int = 12,
    ): StorePage = request {
        val viewer = token()
        if (liked && viewer == null) return@request StorePage(emptyList(), 0)
        val size = pageSize.coerceIn(1, 50)
        val params = query(
            "q" to q.trim().take(128), "model" to model, "category" to category,
            "sort" to sort, "page" to page.coerceAtLeast(1), "pageSize" to size,
            "runtime" to STORE_RUNTIME, "appVersionCode" to appVersionCode,
            "compatible" to 1.takeIf { compatible }, "liked" to 1.takeIf { liked },
        )
        val result = http.json("themes?$params", token = viewer)
        val items = result.items(size, JSONObject::toStoreTheme)
        StorePage(items, result.optInt("total", items.size).coerceAtLeast(0))
    }

    suspend fun theme(id: String): StoreTheme = request {
        http.json("themes/" + storeId(id), token = token()).toStoreTheme()
    }

    suspend fun versions(themeId: String): List<StoreVersion> = request {
        http.json("themes/" + storeId(themeId) + "/versions").items(1000, JSONObject::toStoreVersion)
    }

    suspend fun like(themeId: String, liked: Boolean): Pair<Boolean, Int> = request {
        check(info.like) { "仪表源未开放点赞" }
        val response = http.json("themes/" + storeId(themeId) + "/like", if (liked) "PUT" else "DELETE", token(true))
        response.getBoolean("liked") to response.getInt("likeCount").coerceAtLeast(0)
    }

    suspend fun uploads(page: Int = 1, pageSize: Int = 20): List<StoreUpload> = request {
        val author = token() ?: return@request emptyList()
        val size = pageSize.coerceIn(1, 50)
        val params = query("page" to page.coerceAtLeast(1), "pageSize" to size)
        http.json("me/uploads?$params", token = author).items(size, JSONObject::toStoreUpload)
    }

    suspend fun submission(id: String): StoreUpload? = request {
        val author = token() ?: return@request null
        try {
            http.json("uploads/" + storeId(id), token = author).toStoreUpload()
        } catch (e: StoreHttpException) {
            if (e.status == 404) null else throw e
        }
    }

    suspend fun withdraw(id: String) {
        request { http.json("uploads/" + storeId(id), "DELETE", token(true)) }
    }

    suspend fun preview(versionId: String, night: Boolean = false, thumb: Boolean = false): Bitmap? = request {
        val mode = if (night) "night" else "day"
        val params = query("mode" to mode, "thumb" to 1.takeIf { thumb })
        val path = "versions/" + storeId(versionId) + "/preview?$params"
        val key = "$scope/$path"
        previews.get(key) ?: images.withPermit {
            previews.get(key)?.let { return@withPermit it }
            val bytes = try {
                http.image(path)
            } catch (ex: StoreHttpException) {
                if (ex.status == 404) return@withPermit null
                throw ex
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outMimeType == "image/png" && bounds.outWidth in 1..8192 &&
                bounds.outHeight in 1..8192 && bounds.outWidth.toLong() * bounds.outHeight <= 8_388_608) {
                "预览图尺寸或格式不支持"
            }
            bounds.inJustDecodeBounds = false
            val limit = if (thumb) 512 else 1280
            bounds.inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) > limit * bounds.inSampleSize) {
                bounds.inSampleSize *= 2
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)?.also { previews.put(key, it) }
        }
    }

    fun incompatibility(version: StoreVersion) = incompatibilityReason(version, appVersionCode, model)

    // Only small metadata is persisted, never package bytes or access tokens.
    private val records = prefs.all.filterKeys { it.startsWith("record:") }.values
        .mapNotNull { runCatching { StoreRecord.decode(it as String) }.getOrNull() }
        .associateByTo(ConcurrentHashMap(), ::recordKey)

    private fun recordKey(record: StoreRecord) =
        "record:" + scopeKey(listOf(record.source, record.repositoryId, record.localId, record.uploaded).joinToString("#"))

    private fun saveRecord(record: StoreRecord) {
        val key = recordKey(record)
        records[key] = record
        prefs.edit().putString(key, record.encode()).apply()
    }

    private fun sameSource(record: StoreRecord): Boolean {
        val url = source.value
        val id = sources[url]?.repositoryId
        return record.source == url && (id == null || record.repositoryId == id)
    }

    fun origin(localId: String): StoreRecord? = records.values.asSequence()
        .filter { it.localId == localId }
        .maxWithOrNull(compareBy<StoreRecord> { sameSource(it) }.thenBy { it.createdAt })

    // Side-loading can reuse the original ID once a theme has been deleted.
    fun forgetLocal(localId: String) {
        val editor = prefs.edit()
        for ((key, record) in records) {
            if (record.localId == localId && records.remove(key, record)) editor.remove(key)
        }
        editor.apply()
    }

    fun installed(themeId: String): StoreRecord? {
        val local = Hub.themes.value
        return records.values.asSequence()
            .filter { !it.uploaded && it.themeId == themeId && sameSource(it) }
            .filter { r -> local.any { it.manifest.id == r.localId } }
            .maxByOrNull { it.createdAt }
    }

    suspend fun download(
        theme: StoreTheme,
        version: StoreVersion,
        progress: (Float) -> Unit = {},
    ): ThemePackage = request {
        check(info.download) { "仪表源未开放下载" }
        incompatibility(version)?.let { throw IllegalArgumentException(it) }
        downloads.withLock {
            checkActive()
            val dir = downloadDir.apply { mkdirs() }
            val key = scopeKey(scope + "#" + version.sha256)
            val file = File(dir, "$key.part")
            // One partial transfer at a time. A failed request cannot accumulate unbounded ZIPs.
            dir.listFiles()?.filter { it != file && it.name.endsWith(".part") }?.forEach { it.delete() }
            check(StatFs(dir.path).availableBytes >= version.size - file.length() + (112L shl 20)) { "车机存储空间不足" }
            http.download("versions/" + storeId(version.id) + "/download", file, version.size, version.sha256, progress)
            try {
                currentCoroutineContext().ensureActive()
                checkActive()
                val pkg = file.inputStream().use {
                    Hub.themeRepo.importFromStore(
                        it, version.version, version.supportedModels, version.minAppVersionCode,
                        version.minAppVersionName, model.ifBlank { "MULTI_XG10" },
                    )
                }
                saveRecord(StoreRecord(
                    theme.id, version.version, http.source, false, pkg.manifest.id,
                    theme.name, theme.author, theme.description, version.supportedModels,
                    theme.category, theme.tags, version.id, version.sha256,
                    System.currentTimeMillis(), info.repositoryId,
                ))
                Hub.refreshThemes()
                pkg
            } finally {
                file.delete()
            }
        }
    }

    suspend fun upload(
        localId: String,
        manifest: ThemeManifest,
        category: String,
        tags: List<String>,
        changelog: String,
        themeId: String = "",
        inviteCode: String = "",
        file: File,
        day: ByteArray,
        night: ByteArray,
        progress: (Float) -> Unit = {},
    ): StoreUpload = request {
        check(info.upload) { "仪表源未开放上传" }
        require(file.length() in 1..info.maxUploadBytes) { "主题包为空或超出仪表源大小限制" }
        val fields = mapOf(
            "name" to manifest.name, "author" to manifest.author, "description" to manifest.description,
            "version" to manifest.version, "category" to category, "tags" to JSONArray(tags).toString(),
            "models" to JSONArray(manifest.supportedModels).toString(), "changeLog" to changelog,
            "inviteCode" to inviteCode,
        )
        val path = if (themeId.isBlank()) "uploads" else "themes/" + storeId(themeId) + "/versions"
        val auth = token(true)
        checkActive()
        val result = http.json(path, "POST", auth, StoreForm(file, day, night, fields), progress).toStoreUpload()
        saveRecord(StoreRecord(
            result.themeId, result.version, http.source, true, localId, result.name, manifest.author,
            manifest.description, manifest.supportedModels, category, tags, result.id,
            createdAt = System.currentTimeMillis(), repositoryId = info.repositoryId,
        ))
        result
    }
}
