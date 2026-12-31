package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/**
 * 轻量级高德 GCJ-02 透明叠加瓦片加载器（供 `wuling_cluster` `ClusterComponent.NAV_MAP` 叠加在官方导航全景之上）：
 * - 拉取 `style=7&ltype=10`（2=路网 + 8=建筑物轮廓，**零地物底块、零烘焙文字**）；
 * - 解码时将地面背景色 `[252, 249, 242]` 抠为 `alpha=0` 完全透明，
 *   保留清晰道路网线条与柔和半透明建筑轮廓（随 `isDay` 自动适配深/浅仪表背景）；
 * - 磁盘缓存共享 `10_{z}_{x}_{y}.png`（上限 20MB），内存缓存 `LruCache`（ARGB_8888, 64 张 ≈ 16MB）。
 */
internal class F410sMapTileProvider(
    private val cacheDir: File?,
    private val onTileLoaded: () -> Unit,
) {
    companion object {
        const val TILE_PX = 256
        const val MIN_ZOOM = 10
        const val MAX_ZOOM = 17
        const val LTYPE_ROAD_BLD = 10

        private const val MAX_MEM_TILES = 24
        private const val MAX_DISK_BYTES = 8L * 1024L * 1024L
        private const val FAIL_RETRY_MS = 20_000L
        private const val CONNECT_TIMEOUT_MS = 4000
        private const val READ_TIMEOUT_MS = 5000
        private const val MAX_TILE_BYTES = 512 * 1024
        private const val DISK_TRIM_CHECK_EVERY = 32

        private val HOSTS = arrayOf(
            "wprd01.is.autonavi.com",
            "wprd02.is.autonavi.com",
            "wprd03.is.autonavi.com",
            "wprd04.is.autonavi.com",
        )

        fun lonToWorldX(lon: Double, z: Int): Double =
            (lon + 180.0) / 360.0 * (TILE_PX * (1 shl z).toDouble())

        fun latToWorldY(lat: Double, z: Int): Double {
            val clamped = lat.coerceIn(-85.05112878, 85.05112878)
            val rad = Math.toRadians(clamped)
            return (1.0 - kotlin.math.ln(kotlin.math.tan(rad) + 1.0 / kotlin.math.cos(rad)) / Math.PI) *
                0.5 * (TILE_PX * (1 shl z).toDouble())
        }
    }

    class TileLookup(
        val bitmap: Bitmap,
        val srcLeft: Int,
        val srcTop: Int,
        val srcRight: Int,
        val srcBottom: Int,
    )

    private val memCache = LruCache<String, Bitmap>(MAX_MEM_TILES)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wc_navmap_tile").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    @Volatile private var shutdown = false
    @Volatile private var writesSinceTrim = 0

    init {
        cacheDir?.let { if (!it.exists()) runCatching { it.mkdirs() } }
    }

    private fun memKey(isDay: Boolean, z: Int, x: Int, y: Int): String =
        "${if (isDay) "10l" else "10d"}_${z}_${x}_${y}"

    private fun diskKey(z: Int, x: Int, y: Int): String = "${LTYPE_ROAD_BLD}_${z}_${x}_${y}"

    fun getOverlayTile(isDay: Boolean, z: Int, x: Int, y: Int): TileLookup? {
        if (shutdown || z !in MIN_ZOOM..MAX_ZOOM) return null
        val maxIdx = (1 shl z) - 1
        if (x !in 0..maxIdx || y !in 0..maxIdx) return null
        val mk = memKey(isDay, z, x, y)
        memCache.get(mk)?.let { bmp ->
            if (!bmp.isRecycled) return TileLookup(bmp, 0, 0, bmp.width, bmp.height)
        }
        scheduleLoad(isDay, z, x, y, mk)
        for (shift in 1..3) {
            val pz = z - shift
            if (pz < MIN_ZOOM) break
            val px = x shr shift
            val py = y shr shift
            val parent = memCache.get(memKey(isDay, pz, px, py))
            if (parent != null && !parent.isRecycled) {
                val div = 1 shl shift
                val subX = x - (px shl shift)
                val subY = y - (py shl shift)
                val sw = parent.width / div
                val sh = parent.height / div
                return TileLookup(parent, subX * sw, subY * sh, (subX + 1) * sw, (subY + 1) * sh)
            }
        }
        return null
    }

    private fun scheduleLoad(isDay: Boolean, z: Int, x: Int, y: Int, mk: String) {
        if (shutdown) return
        val lastFail = failedAt[mk]
        if (lastFail != null && System.currentTimeMillis() - lastFail < FAIL_RETRY_MS) return
        if (!inFlight.add(mk)) return
        executor.execute {
            try {
                if (shutdown) return@execute
                val dk = diskKey(z, x, y)
                var raw = readRawFromDisk(dk)
                if (raw == null) {
                    raw = downloadPng(z, x, y)
                    if (raw != null && raw.size > 100) writeToDisk(dk, raw)
                }
                val bmp = raw?.let { decodeKeyedOverlay(it, isDay) }
                if (bmp != null) {
                    memCache.put(mk, bmp)
                    failedAt.remove(mk)
                    onTileLoaded()
                } else {
                    failedAt[mk] = System.currentTimeMillis()
                }
            } catch (_: Throwable) {
                failedAt[mk] = System.currentTimeMillis()
            } finally {
                inFlight.remove(mk)
            }
        }
    }

    /**
     * 将高德 `style=7&ltype=10` 瓦片抠成透明叠加层：
     * - 地面 `[252,249,242]` → `alpha=0` 完全透明（露出官方导航全景背景）；
     * - 建筑 `[245,244,237]` → 极淡半透明填充；
     * - 道路及建筑边线 → 抗锯齿清晰半透明线条。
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
            // 收紧建筑色容差至 <=2，避免将抗锯齿细路像素 [249,248,246]/[248,245,238] 误判为极淡建筑
            val bldDist = max(max(abs(r - 245), abs(g - 244)), abs(b - 237))
            if (bldDist <= 2) {
                px[i] = if (isDay) bldLight else bldDark
                continue
            }
            // 柔化非主路线瓦片道路对比度，保留连续参考路网且不放大乡道底图 3–5m 偏差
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
        // AutoNavi ltype=10 PNG 无 alpha 通道，decodeByteArray 返回 hasAlpha=false 的 Bitmap，
        // 若直接 setPixels 会跳过预乘导致 R/G/B > A 产生黄/红噪点；新建 ARGB_8888 + hasAlpha=true 再写入。
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setHasAlpha(true)
        out.setPremultiplied(true)
        out.setPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return out
    }

    private fun readRawFromDisk(dk: String): ByteArray? {
        val dir = cacheDir ?: return null
        val f = File(dir, "$dk.png")
        if (!f.exists() || f.length() <= 100 || f.length() > MAX_TILE_BYTES) return null
        return runCatching { f.readBytes() }.getOrNull()
    }

    private fun writeToDisk(dk: String, data: ByteArray) {
        val dir = cacheDir ?: return
        val f = File(dir, "$dk.png")
        val tmp = File(dir, "$dk.tmp")
        try {
            FileOutputStream(tmp).use {
                it.write(data)
                it.flush()
            }
            if (f.exists()) f.delete()
            tmp.renameTo(f)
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
            val files = dir.listFiles() ?: return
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
        shutdown = true
        executor.shutdownNow()
        memCache.evictAll()
    }
}
