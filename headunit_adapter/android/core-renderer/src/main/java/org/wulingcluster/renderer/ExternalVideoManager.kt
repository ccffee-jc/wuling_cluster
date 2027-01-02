package org.wulingcluster.renderer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.protocol.VideoWindow
import org.wulingcluster.sdk.LayerSpec
import org.wulingcluster.sdk.VideoChannel
import org.wulingcluster.theme.DirtyRects
import org.wulingcluster.theme.ThemePackage

/** Actual, accepted channel. It is deliberately separate from the mutable LayerSpec parcel. */
data class VideoLayerInfo(val spec: LayerSpec, val channel: VideoChannel) {
    internal companion object {
        val drawOrder = compareBy<VideoLayerInfo> { it.channel.id }.thenBy { it.spec.zIndex }
    }
}

/**
 * 多路外部视频合成层管理器：
 * - AIDL 返回标准 Android Surface，底层由 ImageReader 接收最新帧
 * - TCP 10020 WCV1 推送 JPEG 帧，使用普通视频通道
 * - 先按通道再按 zIndex 排序，支持主题槽位、圆角裁切与透明度混合
 */
class ExternalVideoManager(
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val onLayersChanged: (List<VideoLayerInfo>) -> Unit,
    private val onLog: (String, String) -> Unit,
) {
    @Volatile internal var onFrameAvailable: () -> Unit = {}
    @Volatile private var gpuBridge: ExternalGpuSurfaceBridge? = null
    private val version = AtomicLong()
    internal val revision: Long
        get() = version.get()

    internal fun attachGpuBridge(bridge: ExternalGpuSurfaceBridge?) {
        gpuBridge = bridge
    }

    private fun frameAvailable() {
        version.incrementAndGet()
        onFrameAvailable()
    }

    private val readerThread = HandlerThread("ClusterVideoIngress").apply { start() }
    private val readerHandler = Handler(readerThread.looper)

    private class ManagedLayer(
        spec: LayerSpec,
        val sourceType: String,
        val source: Any? = null, // "AIDL_SURFACE" | "TCP_WCV1"
        var imageReader: ImageReader? = null,
        var gpuSlot: ExternalGpuSlot? = null,
        @Volatile var latestBitmap: Bitmap? = null,
        @Volatile var frameCount: Long = 0L,
        @Volatile var lastFrameMs: Long = SystemClock.elapsedRealtime(),
        val owner: IBinder? = null,
        channel: VideoChannel = VideoChannel.NORMAL,
        val ownerUid: Int? = null,
        val token: Any = Any(),
    ) {
        @Volatile var info = VideoLayerInfo(spec, channel)
            private set
        var spec: LayerSpec
            get() = info.spec
            set(value) {
                if (value != info.spec) info = info.copy(spec = value)
            }

        // Local Hub controls have no remote caller. TCP layers are owned by their socket.
        fun canManage(callerUid: Int?): Boolean = callerUid == null || callerUid == ownerUid

        val lock = Any()
        // Each TCP packet owns its byte array. Overwrite pending input, never queue bitmaps.
        var visualFrame = 0L
        var gpuReadbackFrame = 0L
        var pendingImage: Image? = null
        var forceDecode = false
        var packet: ByteArray? = null
        var decoded: ByteArray? = null
        var direct = false
        val decodeOptions = BitmapFactory.Options().apply { inMutable = true }
        var death: IBinder.DeathRecipient? = null
    }

    private val layers = ConcurrentHashMap<String, ManagedLayer>()
    @Volatile private var ordered = emptyList<ManagedLayer>()
    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clipPath = Path()

    @Synchronized
    fun openSurfaceLayer(
        rawSpec: LayerSpec,
        activeTheme: ThemePackage?,
        owner: IBinder?,
        channel: VideoChannel,
        callerUid: Int,
    ): Surface? {
        val spec = resolveSlotSpec(rawSpec, activeTheme)
        val existing = layers[spec.layerId]
        if (existing != null && !existing.canManage(callerUid)) return null

        val w = spec.width.coerceIn(32, screenWidth)
        val h = spec.height.coerceIn(32, screenHeight)
        val layer =
            ManagedLayer(
                spec = spec.copy(width = w, height = h),
                sourceType = "AIDL_SURFACE",
                owner = owner,
                channel = channel,
                ownerUid = callerUid,
            )

        val gpuSlot =
            gpuBridge?.createExternalSurface(w, h) {
                val notify =
                    synchronized(layer.lock) {
                        if (layers[spec.layerId] !== layer) return@synchronized false
                        layer.visualFrame++
                        layer.frameCount++
                        layer.lastFrameMs = SystemClock.elapsedRealtime()
                        layer.spec.visible && layer.spec.alpha > 0f
                    }
                if (notify) frameAvailable()
            }

        val surface: Surface
        if (gpuSlot != null) {
            layer.gpuSlot = gpuSlot
            surface = gpuSlot.surface
        } else {
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            layer.imageReader = reader
            reader.setOnImageAvailableListener(
                { r ->
                    val img =
                        try {
                            r.acquireLatestImage()
                        } catch (_: IllegalStateException) {
                            null
                        } ?: return@setOnImageAvailableListener
                    synchronized(layer.lock) {
                        if (layers[spec.layerId] !== layer) {
                            img.close()
                            return@setOnImageAvailableListener
                        }
                        // maxImages=3 leaves room for acquireLatestImage while one frame is pending.
                        layer.pendingImage?.close()
                        layer.pendingImage = img
                        layer.visualFrame++
                        layer.frameCount++
                        layer.lastFrameMs = SystemClock.elapsedRealtime()
                    }
                    if (layer.spec.visible && layer.spec.alpha > 0f) frameAvailable()
                },
                readerHandler,
            )
            surface = reader.surface
        }
        layers.put(spec.layerId, layer)?.let(::releaseLayer)
        if (owner != null) {
            val death = IBinder.DeathRecipient { removeIfCurrent(layer) }
            layer.death = death
            try {
                owner.linkToDeath(death, 0)
            } catch (_: android.os.RemoteException) {
                removeIfCurrent(layer)
                return null
            }
        }
        val modeLabel = if (gpuSlot != null) "AIDL GPU Surface" else "AIDL Surface"
        onLog(
            "ok",
            "外部视频层已注册 ($modeLabel, ${channel.name}): ${spec.layerId} (${spec.x},${spec.y}) ${w}x${h} Z=${spec.zIndex}",
        )
        notifyChanged()
        return surface
    }

    fun updateLayer(rawSpec: LayerSpec, activeTheme: ThemePackage?, callerUid: Int? = null): Boolean {
        val layer = layers[rawSpec.layerId] ?: return false
        if (!layer.canManage(callerUid)) return false
        val resolved = resolveSlotSpec(rawSpec, activeTheme)
        synchronized(layer.lock) {
            layer.direct = false
            layer.spec =
                resolved.copy(
                    clientPackage = layer.spec.clientPackage,
                    x = resolved.x.coerceIn(0, screenWidth - 32),
                    y = resolved.y.coerceIn(0, screenHeight - 32),
                    width = resolved.width.coerceIn(32, screenWidth),
                    height = resolved.height.coerceIn(32, screenHeight),
                    alpha = resolved.alpha.coerceIn(0f, 1f),
                )
        }
        notifyChanged()
        return true
    }

    fun ingestTcpJpegFrame(
        source: Any,
        rawSpec: LayerSpec,
        jpegBytes: ByteArray,
        activeTheme: ThemePackage?,
    ) {
        val spec = resolveSlotSpec(rawSpec, activeTheme)
        val previous = layers[spec.layerId]
        if (previous != null && previous.source == null) return
        val current = previous?.takeIf { it.source === source }
        if (current != null) {
            synchronized(current.lock) {
                if (current.spec == spec && current.packet.contentEquals(jpegBytes)) {
                    current.lastFrameMs = SystemClock.elapsedRealtime()
                    current.frameCount++
                    return
                }
            }
        }
        val direct =
            JpegPassthrough.matchesLayer(spec, screenWidth, screenHeight) &&
                JpegPassthrough.compatible(jpegBytes, spec.width, spec.height)
        if (!direct) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
            if (
                bounds.outWidth <= 0 ||
                    bounds.outHeight <= 0 ||
                    bounds.outWidth.toLong() * bounds.outHeight > 8_388_608
            )
                return
        }
        val layer = current ?: ManagedLayer(spec, "TCP_WCV1", source = source)
        val changed: Boolean
        synchronized(layer.lock) {
            if (current != null && layers[spec.layerId] !== current) return
            changed = current == null || layer.spec != spec
            layer.spec = spec
            layer.packet = jpegBytes
            layer.visualFrame++
            layer.direct = direct
            layer.frameCount++
            layer.lastFrameMs = SystemClock.elapsedRealtime()
        }
        if (current == null) {
            if (previous == null) {
                if (layers.putIfAbsent(spec.layerId, layer) != null) return
            } else {
                if (!layers.replace(spec.layerId, previous, layer)) return
                releaseLayer(previous)
            }
            onLog("ok", "外部视频层已连入 (TCP WCV1): ${spec.layerId} (${spec.width}x${spec.height})")
        }
        if (changed) notifyChanged() else if (spec.visible && spec.alpha > 0f) frameAvailable()
    }

    /** Called under the layer lock on the compositor thread at most once per accepted packet. */
    private fun bitmap(layer: ManagedLayer): Bitmap? {
        layer.gpuSlot?.let { slot ->
            val frame = layer.visualFrame
            val cached = layer.latestBitmap
            if (cached != null && !cached.isRecycled && layer.gpuReadbackFrame == frame) {
                return cached
            }
            val readback = gpuBridge?.readbackExternalSlot(slot, cached) ?: return cached
            layer.latestBitmap = readback
            layer.gpuReadbackFrame = frame
            return readback
        }
        layer.pendingImage?.let { image ->
            layer.pendingImage = null
            try {
                val plane = image.planes[0]
                val stride = plane.rowStride / plane.pixelStride
                var cached = layer.latestBitmap
                if (cached == null || cached.width != stride || cached.height != image.height) {
                    cached?.recycle()
                    cached = Bitmap.createBitmap(stride, image.height, Bitmap.Config.ARGB_8888)
                    layer.latestBitmap = cached
                }
                val buffer = plane.buffer
                buffer.rewind()
                cached.copyPixelsFromBuffer(buffer)
            } catch (_: RuntimeException) {
                layer.latestBitmap?.recycle()
                layer.latestBitmap = null
            } finally {
                image.close()
            }
        }
        val packet = layer.packet ?: return layer.latestBitmap
        if (layer.decoded === packet) return layer.latestBitmap
        val opts = layer.decodeOptions
        val old = layer.latestBitmap
        opts.inBitmap = old
        val decoded =
            try {
                BitmapFactory.decodeByteArray(packet, 0, packet.size, opts)
            } catch (_: IllegalArgumentException) {
                opts.inBitmap = null
                BitmapFactory.decodeByteArray(packet, 0, packet.size, opts)
            }
        opts.inBitmap = null
        if (decoded !== old) old?.recycle()
        layer.latestBitmap = decoded
        layer.decoded = packet
        return decoded
    }

    /** A direct packet is eligible only in uncomposited OEM PiP. */
    internal fun directLayer(): DrawnLayers? {
        val layer = ordered.singleOrNull() ?: return null
        synchronized(layer.lock) {
            val bytes = layer.packet ?: return null
            val spec = layer.spec
            if (
                layer.forceDecode ||
                    !layer.direct ||
                    !JpegPassthrough.matchesLayer(spec, screenWidth, screenHeight)
            )
                return null
            return DrawnLayers(1, spec, layer.token, bytes)
        }
    }

    /** A hardware decode rejection disables the fast path for the lifetime of this producer. */
    internal fun disableDirect(token: Any) {
        val layer = layers.values.firstOrNull { it.token === token } ?: return
        synchronized(layer.lock) { layer.forceDecode = true }
        frameAvailable()
    }

    internal fun drawDirectPreview(canvas: Canvas, drawn: DrawnLayers): Boolean {
        val spec = drawn.top ?: return false
        val layer = layers[spec.layerId] ?: return false
        synchronized(layer.lock) {
            if (layer.token !== drawn.token || layer.spec != spec || !layer.direct) return false
            val image = bitmap(layer) ?: return false
            canvas.drawBitmap(image, spec.x.toFloat(), spec.y.toFloat(), null)
            return true
        }
    }

    /** Return an absolute wake-up time even when preview and projection are both idle. */
    fun expireStalledLayers(now: Long): Long {
        var next = Long.MAX_VALUE
        for (layer in layers.values) {
            val expiresAt = layer.lastFrameMs + 3000L
            if (now >= expiresAt) removeIfCurrent(layer) else next = minOf(next, expiresAt)
        }
        return next
    }

    fun closeTcpLayer(source: Any, layerId: String?) {
        if (layerId == null) {
            for (layer in layers.values) if (layer.source === source) removeIfCurrent(layer)
        } else layers[layerId]?.takeIf { it.source === source }?.let(::removeIfCurrent)
    }

    /** True when a visible opaque fullscreen normal-channel layer (e.g. CarPlay Ultra) covers the theme. */
    fun hasFullscreenLayer(): Boolean =
        ordered.any { layer ->
            val sp = layer.spec
            layer.info.channel == VideoChannel.NORMAL &&
                layer.frameCount > 0 &&
                sp.visible && sp.alpha >= 0.99f && sp.x <= 0 && sp.y <= 0 &&
                sp.width >= screenWidth && sp.height >= screenHeight && sp.cornerRadius <= 0.5f
        }

    fun closeLayer(layerId: String, callerUid: Int? = null) {
        layers[layerId]?.takeIf { it.canManage(callerUid) }?.let(::removeIfCurrent)
    }

    private fun removeIfCurrent(layer: ManagedLayer) {
        if (!layers.remove(layer.spec.layerId, layer)) return
        releaseLayer(layer)
        onLog("info", "外部视频层已释放：${layer.spec.layerId}")
        notifyChanged()
    }

    private fun releaseLayer(removed: ManagedLayer) {
        removed.death?.let { runCatching { removed.owner?.unlinkToDeath(it, 0) } }
        synchronized(removed.lock) {
            removed.pendingImage?.close()
            removed.pendingImage = null
            removed.gpuSlot?.let { slot ->
                removed.gpuSlot = null
                gpuBridge?.releaseExternalSlot(slot)
            }
            runCatching { removed.imageReader?.close() }
            runCatching { removed.latestBitmap?.recycle() }
            removed.latestBitmap = null
            removed.decoded = null
            removed.packet = null
        }
    }

    internal fun snapshot(): List<LayerStamp> {
        val list = ordered
        if (list.isEmpty()) return emptyList()
        return list.mapNotNull { layer ->
            synchronized(layer.lock) {
                val sp = layer.spec
                if (
                    sp.visible &&
                        sp.alpha > 0f &&
                        sp.x in 0 until screenWidth &&
                        sp.y in 0 until screenHeight &&
                        sp.width > 0 &&
                        sp.height > 0 &&
                        layer.visualFrame > 0
                )
                    LayerStamp(layer.token, sp, layer.visualFrame, layer.info.channel)
                else null
            }
        }
    }

    fun listSpecs(): List<LayerSpec> = ordered.map { it.spec }

    fun listLayersJson(): String {
        val arr = JSONArray()
        for (l in ordered) {
            arr.put(
                l.spec.toJson().apply {
                    put("channel", l.info.channel.id)
                    put("sourceType", l.sourceType)
                    put("frames", l.frameCount)
                }
            )
        }
        return arr.toString()
    }

    data class DrawnLayers(
        val count: Int,
        val top: LayerSpec?,
        val token: Any?,
        val jpeg: ByteArray? = null,
    )

    internal data class GpuLayerExtraction(
        val drawn: DrawnLayers,
        val gpuLayers: List<ExternalGpuLayerDraw>,
    )

    /**
     * Extract GPU-backed external layers in [start, end) without touching CPU Bitmaps.
     * Returns null if any active layer in [start, end) is not GPU-backed (e.g. TCP JPEG or ImageReader).
     */
    internal fun extractGpuLayers(
        snapshot: List<LayerStamp>,
        start: Int = 0,
        end: Int = snapshot.size,
        previous: DrawnLayers? = null,
    ): GpuLayerExtraction? {
        var drawn = previous?.count ?: 0
        var top = previous?.top
        var token = previous?.token
        val out = ArrayList<ExternalGpuLayerDraw>((end - start).coerceAtLeast(0))
        for (index in start until end) {
            val item = snapshot[index]
            val sp = item.spec
            val layer = layers[sp.layerId] ?: continue
            synchronized(layer.lock) {
                if (layer.token !== item.token || layer.spec != sp) return@synchronized
                val slot = layer.gpuSlot ?: return null
                val drawW = sp.width.coerceAtMost(screenWidth - sp.x)
                val drawH = sp.height.coerceAtMost(screenHeight - sp.y)
                if (drawW <= 0 || drawH <= 0) return@synchronized
                out.add(
                    ExternalGpuLayerDraw(
                        slotId = slot.id,
                        x = sp.x,
                        y = sp.y,
                        width = drawW,
                        height = drawH,
                        alpha = sp.alpha.coerceIn(0f, 1f),
                        cornerRadius = sp.cornerRadius.coerceAtLeast(0f),
                    ),
                )
                drawn++
                top = sp
                token = layer.token
            }
        }
        return GpuLayerExtraction(DrawnLayers(drawn, top, token), out)
    }

    fun stillActive(drawn: DrawnLayers): Boolean {
        val spec = drawn.top ?: return false
        val latest = layers[spec.layerId] ?: return false
        return latest.token === drawn.token && latest.spec == spec
    }

    fun pipWindow(spec: LayerSpec): VideoWindow {
        val x = (spec.x.coerceIn(0, screenWidth - 32) and -2)
        val y = (spec.y.coerceIn(0, screenHeight - 32) and -2)
        val w = spec.width.coerceIn(32, screenWidth - x) and -16
        val h = spec.height.coerceIn(32, screenHeight - y) and -16
        return VideoWindow(ClusterOutputMode.OEM_PIP, x, y, w, h)
    }

    internal fun compositeOnto(
        canvas: Canvas,
        snapshot: List<LayerStamp>,
        damage: DirtyRects,
        start: Int = 0,
        end: Int = snapshot.size,
        previous: DrawnLayers? = null,
    ): DrawnLayers {
        var drawn = previous?.count ?: 0
        var top = previous?.top
        var token = previous?.token
        for (index in start until end) {
            val item = snapshot[index]
            val sp = item.spec
            val layer = layers[sp.layerId] ?: continue
            synchronized(layer.lock) {
                if (layer.token !== item.token || layer.spec != sp) return@synchronized
                // The previous composite already contains this layer outside the damage.
                // Preserve its identity for window selection and lease checks without decoding.
                if (
                    !damage.intersects(
                        sp.x,
                        sp.y,
                        sp.x + minOf(sp.width, screenWidth - sp.x),
                        sp.y + minOf(sp.height, screenHeight - sp.y),
                    ) && layer.latestBitmap != null
                ) {
                    drawn++
                    top = sp
                    token = layer.token
                    return@synchronized
                }
                // Consume each source once for all rectangles. A newer pending frame
                // stays queued until its whole footprint is part of the damage.
                val bmp =
                    (if (
                        !damage.full &&
                            item.frame != layer.visualFrame &&
                            layer.latestBitmap != null
                    )
                        layer.latestBitmap
                    else bitmap(layer)) ?: return@synchronized
                if (bmp.isRecycled) return@synchronized
                val dst =
                    RectF(
                        sp.x.toFloat(),
                        sp.y.toFloat(),
                        (sp.x + sp.width.coerceAtMost(screenWidth - sp.x)).toFloat(),
                        (sp.y + sp.height.coerceAtMost(screenHeight - sp.y)).toFloat(),
                    )
                val srcRect =
                    android.graphics.Rect(
                        0,
                        0,
                        sp.width.coerceAtMost(bmp.width),
                        sp.height.coerceAtMost(bmp.height),
                    )
                canvas.save()
                if (sp.cornerRadius > 0.5f) {
                    clipPath.reset()
                    clipPath.addRoundRect(dst, sp.cornerRadius, sp.cornerRadius, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                }
                drawPaint.alpha = (sp.alpha * 255f).toInt().coerceIn(0, 255)
                if (damage.full) {
                    canvas.drawBitmap(bmp, srcRect, dst, drawPaint)
                } else {
                    val a = damage.coordinates
                    for (i in 0 until damage.count * 4 step 4) {
                        if (
                            !dst.intersects(
                                a[i].toFloat(),
                                a[i + 1].toFloat(),
                                a[i + 2].toFloat(),
                                a[i + 3].toFloat(),
                            )
                        )
                            continue
                        canvas.save()
                        canvas.clipRect(a[i], a[i + 1], a[i + 2], a[i + 3])
                        canvas.drawBitmap(bmp, srcRect, dst, drawPaint)
                        canvas.restore()
                    }
                }
                canvas.restore()
                drawn++
                top = sp
                token = layer.token
            }
        }
        return DrawnLayers(drawn, top, token)
    }

    fun updateSlots(theme: ThemePackage) {
        layers.values.forEach { layer ->
            val spec = layer.spec
            if (spec.slotName.isNotBlank()) {
                val slot = theme.findVideoSlot(spec.slotName)
                synchronized(layer.lock) {
                    layer.direct = false
                    layer.spec =
                        if (slot == null) spec.copy(visible = false)
                        else resolveSlotSpec(spec.copy(cornerRadius = 0f), theme)
                }
            }
        }
        notifyChanged()
    }

    fun release() {
        for (id in layers.keys.toList()) closeLayer(id)
        readerThread.quitSafely()
    }

    private fun resolveSlotSpec(spec: LayerSpec, activeTheme: ThemePackage?): LayerSpec {
        if (spec.slotName.isBlank() || activeTheme == null) return spec
        val slot = activeTheme.findVideoSlot(spec.slotName) ?: return spec
        return spec.copy(
            x = slot.x,
            y = slot.y,
            width = slot.width,
            height = slot.height,
            cornerRadius = if (spec.cornerRadius > 0f) spec.cornerRadius else slot.cornerRadius,
        )
    }

    @Synchronized
    private fun notifyChanged() {
        ordered = layers.values.sortedWith(compareBy(VideoLayerInfo.drawOrder) { it.info })
        frameAvailable()
        onLayersChanged(ordered.map { it.info })
    }
}
