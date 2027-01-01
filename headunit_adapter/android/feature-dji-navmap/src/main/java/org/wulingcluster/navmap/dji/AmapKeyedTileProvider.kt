package org.wulingcluster.navmap.dji

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.wulingcluster.theme.NavMapProjection
import org.wulingcluster.theme.NavMapTileLookup
import org.wulingcluster.theme.NavMapTileSlice
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max

/**
 * 独立于 `core-theme` 的可选高德透明抠底瓦片提供者：
 * - `MAX_MEM_TILES = 64` 严格大于单帧上限 `25`，彻底杜绝 LRU 驱逐重绘死循环；
 * - 磁盘解码线程（1 线程）与网络下载线程池（2 线程，队列上限 16）分离，进隧道弱网绝不阻塞已缓存瓦片解码；
 * - 命中磁盘缓存时刷新时间戳（60s 节流），实现真 LRU 磁盘淘汰；
 * - 支持独立开关 `onlineEnabled`，关闭时仅读取本地缓存或直接返回 null。
 */
internal class AmapKeyedTileProvider(
    private val cacheDir: File?,
    private val onTileLoaded: () -> Unit,
    initialOnlineEnabled: Boolean = true,
) : NavMapTileLookup {
    companion object {
        const val LTYPE_ROAD_BLD = 10
        const val MAX_MEM_TILES = 64
        const val MAX_PENDING_DOWNLOADS = 16
        private const val MAX_DISK_BYTES = 12L * 1024L * 1024L
        private const val FAIL_RETRY_MS = 20_000L
        private const val CONNECT_TIMEOUT_MS = 3500
        private const val READ_TIMEOUT_MS = 4500
        private const val MAX_TILE_BYTES = 512 * 1024
        private const val DISK_TRIM_CHECK_EVERY = 32
        private const val DISK_TOUCH_INTERVAL_MS = 60_000L

        private val HOSTS = arrayOf(
            "wprd01.is.autonavi.com",
            "wprd02.is.autonavi.com",
            "wprd03.is.autonavi.com",
            "wprd04.is.autonavi.com",
        )
    }

    private val lifecycleLock = Any()
    private val memCache = LruCache<String, Bitmap>(MAX_MEM_TILES)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val pendingNetCount = AtomicInteger(0)

    private val decodeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wc_navmap_decode").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val netExecutor = ThreadPoolExecutor(
        2,
        2,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(MAX_PENDING_DOWNLOADS),
        { r ->
            Thread(r, "wc_navmap_net").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile private var shutdown = false
    @Volatile private var onlineEnabled = initialOnlineEnabled
    @Volatile private var writesSinceTrim = 0

    init {
        cacheDir?.let { if (!it.exists()) runCatching { it.mkdirs() } }
    }

    fun setOnlineEnabled(enabled: Boolean) {
        onlineEnabled = enabled
    }

    private fun memKey(isDay: Boolean, z: Int, x: Int, y: Int): String =
        "${if (isDay) "10l" else "10d"}_${z}_${x}_${y}"

    private fun diskKey(z: Int, x: Int, y: Int): String = "${LTYPE_ROAD_BLD}_${z}_${x}_${y}"

    override fun getTile(isDay: Boolean, zoom: Int, x: Int, y: Int): NavMapTileSlice? {
        if (shutdown || !onlineEnabled || zoom !in NavMapProjection.MIN_ZOOM..NavMapProjection.MAX_ZOOM) return null
        val maxIdx = (1 shl zoom) - 1
        if (x !in 0..maxIdx || y !in 0..maxIdx) return null
        val mk = memKey(isDay, zoom, x, y)
        memCache.get(mk)?.let { bmp ->
            if (!bmp.isRecycled) return NavMapTileSlice(bmp, 0, 0, bmp.width, bmp.height)
        }
        scheduleLoad(isDay, zoom, x, y, mk)
        for (shift in 1..3) {
            val pz = zoom - shift
            if (pz < NavMapProjection.MIN_ZOOM) break
            val px = x shr shift
            val py = y shr shift
            val parent = memCache.get(memKey(isDay, pz, px, py))
            if (parent != null && !parent.isRecycled) {
                val div = 1 shl shift
                val subX = x - (px shl shift)
                val subY = y - (py shl shift)
                val sw = parent.width / div
                val sh = parent.height / div
                return NavMapTileSlice(parent, subX * sw, subY * sh, (subX + 1) * sw, (subY + 1) * sh)
            }
        }
        return null
    }

    private fun scheduleLoad(isDay: Boolean, z: Int, x: Int, y: Int, mk: String) {
        if (shutdown || !onlineEnabled) return
        val lastFail = failedAt[mk]
        if (lastFail != null && System.currentTimeMillis() - lastFail < FAIL_RETRY_MS) return
        if (!inFlight.add(mk)) return

        val submitted = synchronized(lifecycleLock) {
            if (shutdown) {
                false
            } else {
                try {
                    decodeExecutor.execute {
                        try {
                            if (shutdown || !onlineEnabled) {
                                inFlight.remove(mk)
                                return@execute
                            }
                            val dk = diskKey(z, x, y)
                            val cached = readRawFromDisk(dk)
                            if (cached != null) {
                                finishDecode(mk, cached, isDay)
                                inFlight.remove(mk)
                            } else {
                                enqueueNetworkDownload(isDay, z, x, y, mk, dk)
                            }
                        } catch (_: Throwable) {
                            failedAt[mk] = System.currentTimeMillis()
                            inFlight.remove(mk)
                        }
                    }
                    true
                } catch (_: RejectedExecutionException) {
                    false
                }
            }
        }
        if (!submitted) {
            inFlight.remove(mk)
        }
    }

    private fun enqueueNetworkDownload(isDay: Boolean, z: Int, x: Int, y: Int, mk: String, dk: String) {
        if (shutdown || !onlineEnabled || pendingNetCount.get() >= MAX_PENDING_DOWNLOADS) {
            inFlight.remove(mk)
            return
        }
        val accepted = synchronized(lifecycleLock) {
            if (shutdown) {
                false
            } else {
                try {
                    pendingNetCount.incrementAndGet()
                    netExecutor.execute {
                        try {
                            if (shutdown || !onlineEnabled) return@execute
                            val raw = downloadPng(z, x, y)
                            if (shutdown || !onlineEnabled) return@execute
                            if (raw != null && raw.size > 100) {
                                writeToDisk(dk, raw)
                                finishDecode(mk, raw, isDay)
                            } else {
                                failedAt[mk] = System.currentTimeMillis()
                            }
                        } catch (_: Throwable) {
                            failedAt[mk] = System.currentTimeMillis()
                        } finally {
                            pendingNetCount.decrementAndGet()
                            inFlight.remove(mk)
                        }
                    }
                    true
                } catch (_: RejectedExecutionException) {
                    pendingNetCount.decrementAndGet()
                    false
                }
            }
        }
        if (!accepted) {
            inFlight.remove(mk)
        }
    }

    private fun finishDecode(mk: String, raw: ByteArray, isDay: Boolean) {
        val bmp = decodeKeyedOverlay(raw, isDay)
        if (bmp != null) {
            val notify = synchronized(lifecycleLock) {
                if (shutdown) {
                    false
                } else {
                    memCache.put(mk, bmp)
                    failedAt.remove(mk)
                    true
                }
            }
            if (notify) onTileLoaded()
        } else {
            failedAt[mk] = System.currentTimeMillis()
        }
    }

    /**
     * 将高德 `style=7&ltype=10` 瓦片抠为预乘透明叠加层：
     * - 地面 `[252,249,242]` -> `alpha=0`；
     * - 建筑 `[245,244,237]`（容差 <=2）-> 柔和半透明填充；
     * - 道路/边线 -> 柔化对比度半透明抗锯齿线条；
     * - 新建 `ARGB_8888` 并显式启用 `hasAlpha + premultiplied`，避免不透明 PNG 跳预乘产生红/黄噪点。
     */
    private fun decodeKeyedOverlay(pngBytes: ByteArray, isDay: Boolean): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        val bmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, opts) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()

        val bldDark = 0x2294AFD2
        val bldLight = 0x2064748B
        val roadDarkRgb = 0xBFD2E8
        val roadWhiteLightRgb = 0xFFFFFF
        val roadEdgeLightRgb = 0x475569

        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val bgDist = max(max(abs(r - 252), abs(g - 249)), abs(b - 242))
            if (bgDist <= 2) {
                px[i] = 0
                continue
            }
            val bldDist = max(max(abs(r - 245), abs(g - 244)), abs(b - 237))
            if (bldDist <= 2) {
                px[i] = if (isDay) bldLight else bldDark
                continue
            }
            if (isDay) {
                if (r >= 249 && g >= 249 && b >= 249) {
                    px[i] = (0xB8 shl 24) or roadWhiteLightRgb
                } else {
                    val alpha = ((bgDist - 2) * 120 / 16).coerceIn(32, 118)
                    px[i] = (alpha shl 24) or roadEdgeLightRgb
                }
            } else {
                val alpha = ((bgDist - 2) * 145 / 12).coerceIn(42, 132)
                px[i] = (alpha shl 24) or roadDarkRgb
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setHasAlpha(true)
        out.setPremultiplied(true)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    private fun readRawFromDisk(dk: String): ByteArray? {
        val dir = cacheDir ?: return null
        val f = File(dir, "$dk.png")
        if (!f.exists() || f.length() <= 100 || f.length() > MAX_TILE_BYTES) return null
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
        val now = System.currentTimeMillis()
        if (now - f.lastModified() > DISK_TOUCH_INTERVAL_MS) {
            runCatching { f.setLastModified(now) }
        }
        return bytes
    }

    private fun writeToDisk(dk: String, data: ByteArray) {
        val dir = cacheDir ?: return
        val f = File(dir, "$dk.png")
        val tmp = File(dir, "$dk.${Thread.currentThread().id}.tmp")
        try {
            FileOutputStream(tmp).use {
                it.write(data)
                it.flush()
            }
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                runCatching { tmp.delete() }
                return
            }
            if (++writesSinceTrim >= DISK_TRIM_CHECK_EVERY) {
                writesSinceTrim = 0
                trimDiskCache(dir)
            }
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
        }
    }

    private fun trimDiskCache(dir: File) {
        runCatching {
            val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".png") } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_DISK_BYTES) return
            Arrays.sort(files) { a, b -> a.lastModified().compareTo(b.lastModified()) }
            val target = (MAX_DISK_BYTES * 0.75).toLong()
            for (f in files) {
                if (total <= target) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        }
    }

    private fun downloadPng(z: Int, x: Int, y: Int): ByteArray? {
        val host = HOSTS[(x + y) and 3]
        val urlStr = String.format(
            Locale.ROOT,
            "https://%s/appmaptile?lang=zh_cn&size=1&style=7&x=%d&y=%d&z=%d&ltype=%d",
            host, x, y, z, LTYPE_ROAD_BLD,
        )
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android) WulingCluster")
                useCaches = false
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val ct = conn.contentType.orEmpty().lowercase(Locale.ROOT)
            if (!ct.contains("image")) return null
            conn.inputStream.use { ins ->
                val bos = ByteArrayOutputStream(8192)
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_TILE_BYTES) return null
                    bos.write(buf, 0, n)
                }
                bos.toByteArray()
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun shutdown() {
        synchronized(lifecycleLock) {
            if (shutdown) return
            shutdown = true
            decodeExecutor.shutdownNow()
            netExecutor.shutdownNow()
            memCache.evictAll()
            inFlight.clear()
            failedAt.clear()
        }
    }
}
