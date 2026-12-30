package org.wulingcluster.hub.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** All requests are anonymous. Neither release descriptions nor redirects can choose an arbitrary host. */
internal class UpdateClient(
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    suspend fun latest(selected: UpdateSource, installed: Long): AppRelease = withContext(Dispatchers.IO) {
        var known: AppRelease? = null
        for (source in sources(selected)) {
            val candidate = try {
                val out = ByteArrayOutputStream()
                fetch(source.latestUrl, source, out)
                ReleaseCatalog.parse(source, out.toString("UTF-8"))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                continue
            }
            // A successful GitHub release may still be waiting for its Gitee mirror.
            if (candidate.versionCode > installed) return@withContext candidate
            if (candidate.versionCode > (known?.versionCode ?: 0)) known = candidate
        }
        known ?: throw IOException("暂时无法获取正式版，请检查网络或切换更新线路")
    }

    suspend fun download(
        selected: UpdateSource,
        release: AppRelease,
        file: File,
        progress: (UpdateSource, Long) -> Unit,
    ): UpdateSource = withContext(Dispatchers.IO) {
        // Metadata and APK hosts can fail independently. Pin both attempts to the exact same bytes.
        val routes = sources(selected)
        for (source in routes) {
            ensureActive()
            progress(source, 0)
            var complete = false
            try {
                file.outputStream().buffered().use { out ->
                    fetch(release.downloadUrl(source), source, out, release) { progress(source, it) }
                }
                ensureActive()
                complete = true
                return@withContext source
            } catch (e: IOException) {
                ensureActive()
                if (source == routes.last()) throw IOException("下载失败，请检查网络与可用空间，或切换线路重试", e)
            } finally {
                if (!complete) file.delete()
            }
        }
        throw IOException("没有可用的下载线路")
    }

    private fun sources(selected: UpdateSource) =
        if (selected == UpdateSource.AUTO) listOf(UpdateSource.GITEE, UpdateSource.GITHUB) else listOf(selected)

    private fun allowed(url: URL, source: UpdateSource): Boolean {
        if (url.protocol != "https" || url.port !in listOf(-1, 443) || url.userInfo != null) return false
        val host = url.host.lowercase()
        return when (source) {
            UpdateSource.GITEE -> host == "gitee.com" || host.endsWith(".gitee.com")
            UpdateSource.GITHUB -> host == "github.com" || host == "api.github.com" ||
                host.endsWith(".githubusercontent.com")
            UpdateSource.AUTO -> false
        }
    }

    private suspend fun fetch(
        address: String,
        source: UpdateSource,
        out: OutputStream,
        apk: AppRelease? = null,
        progress: (Long) -> Unit = {},
    ) {
        val limit = apk?.size ?: 512L * 1024
        val timeout = if (apk == null) 12_000L else 240_000L
        withTimeoutOrNull(timeout) {
            var url = URL(address)
            repeat(6) {
                ensureActive()
                if (!allowed(url, source)) throw IOException("不可信的更新地址")
                val http = connect(url).apply {
                    instanceFollowRedirects = false
                    connectTimeout = if (apk == null) 4500 else 9000
                    readTimeout = if (apk == null) 6500 else 15000
                    useCaches = false
                    setRequestProperty("User-Agent", "WulingClusterHub")
                    setRequestProperty("Accept-Encoding", "identity")
                }
                val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { http.disconnect() }
                }
                try {
                    when (http.responseCode) {
                        301, 302, 303, 307, 308 -> {
                            val location = http.getHeaderField("Location") ?: throw IOException("无效的跳转")
                            url = URL(url, location)
                            return@repeat
                        }
                        200 -> Unit
                        else -> throw IOException("HTTP ${http.responseCode}")
                    }
                    val len = http.getHeaderField("Content-Length")?.toLongOrNull()
                    if (len != null && (len > limit || (apk != null && len != limit))) {
                        throw IOException("文件大小不符")
                    }
                    val hash = apk?.let { MessageDigest.getInstance("SHA-256") }
                    var count = 0L
                    http.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            count += n
                            if (count > limit) throw IOException("文件超出限制")
                            hash?.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                            progress(count)
                        }
                    }
                    if (apk != null && (count != limit ||
                            hash!!.digest().joinToString("") { "%02x".format(it) } != apk.sha256)) {
                        throw IOException("安装包校验失败")
                    }
                    return@withTimeoutOrNull true
                } finally {
                    closer.cancel()
                }
            }
            throw IOException("跳转次数过多")
        } ?: throw IOException("更新请求超时")
    }
}
