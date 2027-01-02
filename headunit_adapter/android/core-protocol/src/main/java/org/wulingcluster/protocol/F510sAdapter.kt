package org.wulingcluster.protocol

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.wulingcluster.sdk.AverageConsumption
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.F510Tpms
import org.wulingcluster.sdk.StandardVehicleState

internal const val DEVICE_INFO_SOURCE = "MSG_DEVICE_INFO(0x03)"
private const val F510S_POWER_ZERO_RAW = 1020
private const val F510S_POWER_TENTHS_PER_KW = 10

/**
 * pkt10[+0x20] 的功率分辨率为 0.1 kW，原始值以 102.0 kW 为零点（raw = 1020）。
 * 标准车况和仪表界面使用整数 kW，因此换算后四舍五入到最近的整数。
 */
internal fun decodeF510sPowerKw(raw: Int): Int {
    val deciKw = (raw and 0x7FFF) - F510S_POWER_ZERO_RAW
    val magnitude =
        (kotlin.math.abs(deciKw) + F510S_POWER_TENTHS_PER_KW / 2) / F510S_POWER_TENTHS_PER_KW
    return if (deciKw < 0) -magnitude else magnitude
}

/**
 * F510S（星光 S）双端口适配驱动：
 * - 车机作为 TCP Server 监听 0.0.0.0:10010（控制与视频）与 0.0.0.0:10011（车身遥测只读）
 * - 支持自动车型识别、5 秒读超时防半开、自动重连、持久化 SET_GATE 恢复与方向盘五分页键事件解析
 */
class F510sAdapter(
    private val port10010: Int = 10010,
    private val port10011: Int = 10011,
    private val listener: VehicleAdapterListener,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    /** 多固件车型档案：TargetRegistry.AUTO 或具体 InstrumentTarget.id。 */
    private val targetSelection: () -> String = { TargetRegistry.AUTO },
    pageCycleStore: PageCycleStore? = null,
    oemHoldStore: OemHoldStore? = null,
    private val headUnitModelHint: InstrumentTarget? = null,
) : VehicleAdapter {

    private val running = AtomicBoolean(false)
    private val seq10010 = AtomicInteger(1)
    private val connEpoch10010 = AtomicInteger(0)
    private val connEpoch10011 = AtomicInteger(0)
    private val ioExec = Executors.newCachedThreadPool()

    @Volatile private var srv10010: ServerSocket? = null
    @Volatile private var srv10011: ServerSocket? = null
    @Volatile private var sock10010: Socket? = null
    @Volatile private var sock10011: Socket? = null
    @Volatile private var out10010: BufferedOutputStream? = null
    private val writeLock10010 = Any()
    // Socket.soTimeout only covers reads. Bound writes separately so a receiver that
    // stops consuming JPEGs cannot prevent the telemetry watchdog or STOP from running.
    private val writeTimer =
        ScheduledThreadPoolExecutor(1) { task ->
                Thread(task, "ClusterWriteTimeout").apply { isDaemon = true }
            }
            .apply {
                removeOnCancelPolicy = true
                setKeepAliveTime(5, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
            }
    private val header = ByteBuffer.allocate(Xg10Protocol.HDR_SIZE)
    private val probe = RestartProbe()
    private var firstFrame: Int? = null
    private var firstFrameConfirmed = false

    // 持久化记忆策略（断连不覆盖，下次上电 anim_done=1 自动恢复）
    @Volatile private var persistGateEnabled = true
    @Volatile private var restoreWithSplash = false
    @Volatile private var desiredGateOn = true
    @Volatile private var gateRestoreSentThisConn = false
    @Volatile private var gateSplashInFlight = false
    @Volatile private var seenFirstTelemThisConn = false
    private var helloTick = 0L
    private val decodedRate = DecodedFrameRate()
    private val powerCycle = InstrumentPowerCycle()

    // A START ack echoes the request seq on both the F510S firmware and simulator.
    private data class Pending(val seq: Int, val since: Long)

    private enum class OverlayState { IDLE, ALLOCATING, WRITING, ACTIVATING, READY, UNLOADING, FAILED }

    private var startRequest: Pending? = null
    private var stopRequest: Pending? = null
    private var gateRequest: Pending? = null
    private var window: VideoWindow? = null
    @Volatile private var activeSession: Int? = null
    @Volatile private var activeSessionIsH264 = false
    private var startIsH264 = false
    private var stopIsH264 = false
    private var lastH264PingSeq = 0

    // V1.19 RAM overlay H.264 decoder loader state (falls back cleanly to MJPEG on any error)
    @Volatile private var preferH264 = false
    @Volatile private var h264WmodBytes: ByteArray? = null
    private var overlayState = OverlayState.IDLE
    private var overlayReq: Pending? = null
    private var overlayLoadAddr = 0
    private var overlayRelocated: WmodRelocator.Relocated? = null
    private var overlayWriteOffset = 0
    private val h264FramePrefix = Xg10Protocol.packModCallHeader(Xg10Protocol.MOD_OP_H264_FRAME, 0)

    private val linkRef = AtomicReference(ClusterLinkSnapshot())
    private val telemetry = VehicleFreshness()
    private val latency = DeliveryMonitor()
    private val videoGate = VideoAckGate()

    // 上一帧车况
    private var previousPayload: ByteArray? = null
    private val eq100Power = InstrumentPowerFilter(4100)
    private val f410sPower = InstrumentPowerFilter(1020)
    private val f410sPercent = InstrumentPowerFilter(100)
    private var previousSelection: String? = null
    private val pageTracker = InstrumentPageTracker(pageCycleStore)
    private val returnGesture = ReturnToOemGesture()
    private val oemPause = OemPagePause(oemHoldStore)
    private var autoResumeAfterPaging = false
    private var gestureResume = true
    private val controlPages = NativePageBurst()
    private val vehiclePages = NativePageBurst()
    private var disallowedUntil = Long.MIN_VALUE

    // 发送帧率统计
    private var fpsWindowStart = 0L
    private var fpsWindowFrames = 0
    private var lastFrameKb = 0f
    @Volatile private var totalSentFrames = 0L

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        listener.onProtocolLog("info", "F510sAdapter 启动监听: TCP $port10010 & TCP $port10011")
        ioExec.execute { acceptLoop10010() }
        ioExec.execute { acceptLoop10011() }
        ioExec.execute {
            while (running.get()) {
                Thread.sleep(100)
                checkTimeouts()
            }
        }
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { srv10010?.close() }
        runCatching { srv10011?.close() }
        runCatching { sock10010?.close() }
        runCatching { sock10011?.close() }
        srv10010 = null
        srv10011 = null
        sock10010 = null
        out10010 = null
        synchronized(this) {
            resetControl()
            telemetry.reset()
            updateLink {
                it.copy(
                    port10010Connected = false,
                    decodedFps = null,
                    port10011Connected = false,
                    local10010 = null,
                    local10011 = null,
                    vehicleFresh = false,
                    sessionReady = false,
                )
            }
        }
        listener.onProtocolLog("warn", "F510sAdapter 已停止")
    }

    override fun setPersistEnabled(enabled: Boolean, playSplashOnRestore: Boolean) {
        persistGateEnabled = enabled
        restoreWithSplash = playSplashOnRestore
    }

    @Synchronized
    override fun setPagingRecovery(autoResume: Boolean, gestureResume: Boolean) {
        if (this.gestureResume != gestureResume) {
            this.gestureResume = gestureResume
            returnGesture.resetSequence()
            seedOemPage()
        }
        if (autoResumeAfterPaging == autoResume) return
        autoResumeAfterPaging = autoResume
        // 停在原车页时打开计时，从设置生效时重新给足 5 秒。
        if (oemPause.active) currentSample()?.let { oemPause.begin(it, elapsedMs(), stay = !autoResume) }
    }

    @Synchronized
    override fun requestGate(enable: Boolean, playSplash: Boolean) {
        // 明确操作投屏开关时，之前的五连翻计时不再有效。
        oemPause.cancel()
        sendGateRequest(enable, playSplash)
    }

    private fun sendGateRequest(enable: Boolean, playSplash: Boolean) {
        returnGesture.resetSequence()
        resetPageBursts()
        desiredGateOn = enable
        if (enable && currentSample() == null) {
            gateRestoreSentThisConn = false
            listener.onProtocolLog("warn", "等待有效车况后才能投屏")
            return
        }
        if (!enable) stopSession()
        gateSplashInFlight = true
        val seq = seq10010.getAndIncrement()
        gateRequest = Pending(seq, elapsedMs())
        if (
            !send10010(
                Xg10Protocol.MSG_SET_GATE,
                Xg10Protocol.packSetGate(enable, playSplash),
                seq = seq,
            )
        ) {
            gateRequest = null
            gateSplashInFlight = false
        }
    }

    @Synchronized
    private fun restoreGateIfNeeded() {
        val link = linkRef.get()
        if (!link.port10010Connected || !link.port10011Connected || !link.animDone || !link.vehicleFresh) return
        val sample = currentSample() ?: return
        // 短时掉线不能撤销用户停留原车的选择。只有确认仪表重新上电才重新检查投屏偏好。
        if (powerCycle.observe(sample, helloTick) && !desiredGateOn && !gateSplashInFlight &&
            !oemPause.active && !oemPause.pendingHold
        ) {
            desiredGateOn = true
            gateRestoreSentThisConn = false
            listener.onProtocolLog("info", "仪表重新上电，重新检查投屏恢复设置")
        }
        if (oemPause.pendingHold) {
            if (oemPause.reattach(sample, elapsedMs(), stay = !autoResumeAfterPaging)) {
                if (link.allowDisp && gestureResume) oemPause.cancel()
                else {
                    desiredGateOn = false
                    if (link.allowDisp && !gateSplashInFlight) sendGateRequest(false, false)
                }
            }
        }
        if (oemPause.active) return
        if (
            !link.allowDisp &&
                persistGateEnabled &&
                desiredGateOn &&
                !gateRestoreSentThisConn &&
                !gateSplashInFlight
        ) {
            gateRestoreSentThisConn = true
            requestGate(true, restoreWithSplash)
        }
    }

    @Synchronized
    override fun setH264Overlay(enabled: Boolean, wmodBytes: ByteArray?) {
        if (wmodBytes != null) h264WmodBytes = wmodBytes
        val changed = preferH264 != enabled
        preferH264 = enabled
        if (!changed) return
        if (enabled && overlayState == OverlayState.FAILED) {
            overlayState = OverlayState.IDLE
        }
        listener.onProtocolLog("info", "视频编码模式切换为: ${if (enabled) "H.264 (自动回退 MJPEG)" else "MJPEG"}")
        if (running.get()) {
            ioExec.execute {
                synchronized(this@F510sAdapter) {
                    if (activeSession != null || startRequest != null) {
                        stopSession()
                    } else if (!preferH264 && overlayState == OverlayState.READY && stopRequest == null && overlayReq == null) {
                        startUnloadOverlay()
                    }
                }
            }
        }
    }

    private fun wantsH264(link: ClusterLinkSnapshot): Boolean =
        preferH264 &&
            h264WmodBytes != null &&
            (link.deviceInfo.caps and Xg10Protocol.CAP_RAM_OVERLAY) != 0 &&
            overlayState != OverlayState.FAILED

    private fun startAllocOverlay(): Boolean {
        val wmod = h264WmodBytes ?: return false
        val hdr = WmodRelocator.parseHeader(wmod) ?: run {
            listener.onProtocolLog("warn", "H.264 .wmod 头部无效，回退 MJPEG")
            overlayState = OverlayState.FAILED
            return false
        }
        val seq = seq10010.getAndIncrement()
        overlayState = OverlayState.ALLOCATING
        overlayReq = Pending(seq, elapsedMs())
        overlayLoadAddr = 0
        overlayRelocated = null
        overlayWriteOffset = 0
        val ok = send10010(Xg10Protocol.MSG_MOD_ALLOC, Xg10Protocol.packModAlloc(hdr.memSize, hdr.rxHint), seq = seq)
        if (!ok) {
            overlayState = OverlayState.FAILED
            overlayReq = null
        }
        return ok
    }

    private fun startUnloadOverlay() {
        val seq = seq10010.getAndIncrement()
        overlayState = OverlayState.UNLOADING
        overlayReq = Pending(seq, elapsedMs())
        overlayRelocated = null
        if (!send10010(Xg10Protocol.MSG_MOD_UNLOAD, seq = seq)) {
            overlayState = OverlayState.IDLE
            overlayReq = null
            updateLink { it.copy(h264Loaded = false, activeCodec = VideoCodec.MJPEG) }
        }
    }

    private fun failOverlayToMjpeg(reason: String, needUnload: Boolean = false) {
        listener.onProtocolLog("warn", "H.264 模块加载失败（$reason），自动回退 MJPEG")
        overlayRelocated = null
        overlayLoadAddr = 0
        overlayReq = null
        if (needUnload) {
            val seq = seq10010.getAndIncrement()
            overlayState = OverlayState.UNLOADING
            overlayReq = Pending(seq, elapsedMs())
            if (!send10010(Xg10Protocol.MSG_MOD_UNLOAD, seq = seq)) {
                overlayState = OverlayState.FAILED
                overlayReq = null
            }
        } else {
            overlayState = OverlayState.FAILED
        }
        updateLink { it.copy(h264Loaded = false, activeCodec = VideoCodec.MJPEG) }
    }

    private fun resetControl() {
        decodedRate.reset()
        if (oemPause.active) desiredGateOn = true
        oemPause.detach(resumeTimerOnReconnect = persistGateEnabled)
        returnGesture.resetSequence()
        resetPageBursts()
        videoGate.reset()
        startRequest = null
        stopRequest = null
        activeSession = null
        activeSessionIsH264 = false
        startIsH264 = false
        stopIsH264 = false
        lastH264PingSeq = 0
        overlayState = OverlayState.IDLE
        overlayReq = null
        overlayLoadAddr = 0
        overlayRelocated = null
        overlayWriteOffset = 0
        window = null
        gateRequest = null
        gateSplashInFlight = false
    }

    // Only the compositor requests sessions. The reader acknowledges them but never starts
    // another session from cached coordinates. STOP must be acknowledged before the next START.
    @Synchronized
    override fun prepareSession(window: VideoWindow, sample: VehicleSample): Int? {
        val link = linkRef.get()
        if (
            oemPause.active || oemPause.pendingHold ||
                !link.port10010Connected ||
                !link.allowDisp ||
                !link.animDone ||
                gateSplashInFlight ||
                !telemetry.accepts(sample, elapsedMs()) ||
                stopRequest != null
        )
            return null
        if (
            window.x < 0 ||
                window.y < 0 ||
                window.width <= 0 ||
                window.height <= 0 ||
                window.x + window.width > link.deviceInfo.screenWidth ||
                window.y + window.height > link.deviceInfo.screenHeight
        ) {
            stopSession()
            return null
        }

        val useH264 = wantsH264(link)
        if (useH264) {
            when (overlayState) {
                OverlayState.IDLE -> {
                    if (activeSession != null || startRequest != null) {
                        stopSession()
                        return null
                    }
                    startAllocOverlay()
                    return null
                }
                OverlayState.ALLOCATING, OverlayState.WRITING, OverlayState.ACTIVATING, OverlayState.UNLOADING ->
                    return null
                OverlayState.READY -> {
                    if (this.window == window && activeSessionIsH264) return activeSession
                    if (startRequest != null || activeSession != null) {
                        stopSession()
                        return null
                    }
                    val seq = seq10010.getAndIncrement()
                    this.window = window
                    startIsH264 = true
                    startRequest = Pending(seq, elapsedMs())
                    val cfg = Xg10Protocol.packStartSession(
                        window.x, window.y, window.mode.keepLayer1, 0, window.hudThreshold,
                    )
                    val payload = Xg10Protocol.packModCall(Xg10Protocol.MOD_OP_H264_START, 1, cfg)
                    if (!send10010(Xg10Protocol.MSG_MOD_CALL, payload, seq = seq)) resetControl()
                    return null
                }
                OverlayState.FAILED -> Unit // Fall through to MJPEG
            }
        } else {
            if (overlayState == OverlayState.READY) {
                if (activeSession != null || startRequest != null) {
                    stopSession()
                    return null
                }
                startUnloadOverlay()
                return null
            }
            if (overlayState != OverlayState.IDLE && overlayState != OverlayState.FAILED) {
                return null
            }
        }

        if (this.window == window && !activeSessionIsH264) return activeSession
        if (startRequest != null || activeSession != null) {
            stopSession()
            return null
        }
        val seq = seq10010.getAndIncrement()
        this.window = window
        startIsH264 = false
        startRequest = Pending(seq, elapsedMs())
        val command =
            Xg10Protocol.packStartSession(
                window.x,
                window.y,
                window.mode.keepLayer1,
                0,
                window.hudThreshold,
            )
        if (!send10010(Xg10Protocol.MSG_START_SESSION, command, seq = seq)) resetControl()
        return null
    }

    @Synchronized
    override fun stopSession() = stopSession(keepNativePages = false)

    private fun stopSession(keepNativePages: Boolean) {
        if (!keepNativePages) resetPageBursts()
        videoGate.reset()
        if (activeSession == null && startRequest == null) return
        val wasH264 = activeSessionIsH264 || startIsH264
        activeSession = null
        activeSessionIsH264 = false
        startRequest = null
        startIsH264 = false
        window = null
        val seq = seq10010.getAndIncrement()
        stopIsH264 = wasH264
        stopRequest = Pending(seq, elapsedMs())
        val ok = if (wasH264) {
            send10010(Xg10Protocol.MSG_MOD_CALL, Xg10Protocol.packModCall(Xg10Protocol.MOD_OP_H264_STOP, 0), seq = seq)
        } else {
            send10010(Xg10Protocol.MSG_STOP_SESSION, seq = seq)
        }
        if (!ok) {
            stopRequest = null
            stopIsH264 = false
        }
        decodedRate.reset()
        updateLink { it.copy(sessionReady = false, outputFps = 0f, decodedFps = null, activeCodec = VideoCodec.MJPEG) }
    }

    @Synchronized
    override fun keepAlive(session: Int, sample: VehicleSample): Boolean {
        if (
            session != activeSession ||
                videoGate.busy || !firstFrameConfirmed ||
                !linkRef.get().allowDisp ||
                !telemetry.accepts(sample, elapsedMs()) ||
                (window?.mode == ClusterOutputMode.FULL_THEME &&
                    sample.criticalKey != telemetry.current(elapsedMs())?.criticalKey)
        )
            return false
        return if (activeSessionIsH264) {
            val seq = seq10010.getAndIncrement()
            lastH264PingSeq = seq
            send10010(Xg10Protocol.MSG_MOD_CALL, Xg10Protocol.packModCall(Xg10Protocol.MOD_OP_PING, 0), seq = seq)
        } else {
            send10010(Xg10Protocol.MSG_PING)
        }
    }

    @Synchronized
    override fun mayEncodeRestart(sample: VehicleSample): Boolean {
        val current = telemetry.current(elapsedMs()) ?: return false
        // Require the raw P byte before probing a new encoding.
        return probe.status.permits(current.state) &&
            probe.status.permits(sample.state) &&
            (probe.status == RestartSupport.ACCEPTED ||
                previousPayload?.get(16 + 0x3c) == 'P'.code.toByte())
    }

    override fun sendVideoFrame(
        session: Int,
        sample: VehicleSample,
        jpegBytes: ByteArray,
        wantAck: Boolean,
        length: Int,
        restart: Boolean,
    ): Boolean = sendFrame(session, sample, jpegBytes, wantAck, length, restart, null)

    override fun supportsFrameConfirmation(sample: VehicleSample): Boolean =
        sample.state.modelId == "F510C" ||
            sample.state.modelId == "F510S" ||
            sample.state.modelId == "F410S" || sample.state.modelId == "EQ100"

    override fun sendConfirmedFrame(
        session: Int, sample: VehicleSample, jpegBytes: ByteArray, length: Int,
        restart: Boolean, receipt: VideoReceipt,
    ) = sendFrame(session, sample, jpegBytes, !receipt.sampled || receipt.forceAck, length, restart, receipt)

    private fun sendFrame(
        session: Int, sample: VehicleSample, jpegBytes: ByteArray, wantAck: Boolean,
        length: Int, restart: Boolean, receipt: VideoReceipt?,
    ): Boolean {
        val seq: Int
        val flags: Int
        val isH264: Boolean
        val ackRequested: Boolean
        val write: DeliveryMonitor.Write
        synchronized(this) {
            val link = linkRef.get()
            isH264 = activeSessionIsH264
            val minLen = if (isH264) 5 else 16
            val maxLen = minOf(jpegBytes.size, if (isH264) Xg10Protocol.MAX_H264_BYTES else Xg10Protocol.MAX_JPEG_BYTES)
            if (
                session != activeSession || !link.port10010Connected || !link.allowDisp ||
                    !link.animDone || gateSplashInFlight ||
                    !telemetry.accepts(sample, elapsedMs()) ||
                    length !in minLen..maxLen
            )
                return false
            if (
                !isH264 && restart &&
                    (window?.mode != ClusterOutputMode.FULL_THEME || !mayEncodeRestart(sample))
            )
                return false
            if (videoGate.busy) return false
            if (receipt != null && (window?.mode != ClusterOutputMode.FULL_THEME ||
                    !supportsFrameConfirmation(sample) ||
                    sample.criticalKey != telemetry.current(elapsedMs())?.criticalKey)
            ) return false
            if (firstFrame != null && videoGate.paced != (receipt != null)) {
                // Never mix two delivery policies in a session if device identification changed.
                stopSession()
                return false
            }
            seq = seq10010.getAndIncrement()
            if (receipt != null && receipt.state != VideoReceipt.State.WAITING) return false
            val now = elapsedMs()
            val requireAck = wantAck || !firstFrameConfirmed || videoGate.needsSample ||
                (!isH264 && (probe.status == RestartSupport.PROBING || (restart && probe.status != RestartSupport.ACCEPTED)))
            // The monitor also requests an ACK on every turn or critical vehicle edge.
            write = latency.begin(seq, sample, requireAck, now)
            ackRequested = requireAck || write.requestAck
            flags = if (isH264) {
                if (ackRequested) 0 else Xg10Protocol.FLAG_NO_ACK
            } else {
                if (ackRequested) Xg10Protocol.FLAG_WANT_ACK else 0
            }
            if (receipt != null && !videoGate.reserve(
                    connEpoch10010.get(), session, sample.generation, seq, now, length, receipt,
                    requireAck = ackRequested,
                )
            ) {
                latency.complete(write, false, now)
                return false
            }
            if (!isH264 && restart) {
                probe.sent(session, seq, now)
                publishRestartSupport()
            }
            if (firstFrame == null) firstFrame = seq
        }
        // Never hold the vehicle-state monitor across a potentially blocking video write.
        // The single writer rechecks the session under the wire lock before emitting bytes.
        val ok = if (isH264) {
            send10010(Xg10Protocol.MSG_MOD_CALL, jpegBytes, flags, seq, length, session, prefix = h264FramePrefix)
        } else {
            send10010(Xg10Protocol.MSG_VIDEO_MJPEG, jpegBytes, flags, seq, length, session)
        }
        val finished = elapsedMs()
        synchronized(this) {
            latency.complete(write, ok, finished)
            if (!ok) {
                videoGate.failed(seq)
                listener.onProtocolLog("warn", "视频写入 失败，耗时 ${finished - write.issuedAt} ms")
            }
            if (!ok || session != activeSession) return false
            if (!ackRequested) receipt?.written()
            lastFrameKb = length / 1024f
            totalSentFrames++
            fpsWindowFrames++
        }
        return true
    }

    override fun currentLink(): ClusterLinkSnapshot = linkRef.get()

    @Synchronized override fun currentSample(): VehicleSample? = telemetry.current(elapsedMs())

    @Synchronized override fun latencySnapshot(): DeliveryLatency = latency.snapshot()

    @Synchronized override fun confirmationSnapshot() = videoGate.describe(latency.confirmation(), elapsedMs())

    private fun publishRestartSupport() {
        if (probe.status == linkRef.get().restartSupport) return
        updateLink { it.copy(restartSupport = probe.status) }
        if (probe.status == RestartSupport.DISABLED)
            listener.onProtocolLog("warn", "分段 JPEG 未获确认，已切回常规编码")
        else if (probe.status == RestartSupport.ACCEPTED)
            listener.onProtocolLog("ok", "仪表已确认分段 JPEG 解码")
    }

    private fun expireVideo(now: Long): Boolean {
        if (!videoGate.expire(now)) return false
        listener.onProtocolLog("warn", "视频回执 等待达到 ${VideoAckGate.TIMEOUT_MS} ms，停止会话")
        stopSession()
        return true
    }

    private fun expireProbe(now: Long): Boolean {
        if (probe.status != RestartSupport.PROBING) return false
        val expired = probe.expire(now, activeSession)
        if (expired) stopSession()
        publishRestartSupport()
        return expired
    }

    @Synchronized
    private fun checkTimeouts() {
        val now = elapsedMs()
        expireProbe(now)
        if (decodedRate.expire(now)) updateLink { it.copy(decodedFps = null) }
        val dt = now - fpsWindowStart
        if (activeSession != null && dt >= 1000L) {
            val fps = fpsWindowFrames * 1000f / dt
            fpsWindowFrames = 0
            fpsWindowStart = now
            if (fps != 0f || linkRef.get().outputFps != 0f) {
                updateLink {
                    it.copy(
                        sentFrames = totalSentFrames,
                        lastFrameKb = lastFrameKb,
                        outputFps = fps,
                    )
                }
            }
        }
        if (linkRef.get().vehicleFresh && telemetry.current(now) == null) {
            invalidateVehicle("车况更新超时")
        }
        if (autoResumeAfterPaging && oemPause.active) resumeAfterPaging(now)
        expireVideo(now)
        val pending = stopRequest ?: startRequest ?: overlayReq
        // 开关可能伴随欢迎画面，给足时间。持续收到心跳但缺少开关回执时也不能永久卡住。
        val gate = gateRequest
        if ((pending != null && now - pending.since > 2500) ||
            (gate != null && now - gate.since > 5500)
        ) {
            if (overlayReq != null && stopRequest == null && startRequest == null) {
                failOverlayToMjpeg("热加载握手超时", needUnload = false)
            } else {
                listener.onProtocolLog("warn", "视频会话 控制指令超时，断开等待重连")
                runCatching { sock10010?.close() }
            }
        }
    }

    @Synchronized
    private fun invalidateVehicle(reason: String, disconnect: Boolean = false) {
        val wasFresh = linkRef.get().vehicleFresh
        if (disconnect) returnGesture.disconnect()
        if (oemPause.active) {
            oemPause.detach(resumeTimerOnReconnect = persistGateEnabled)
            // 新连接先核对原车停留记录，再决定是否按上电偏好恢复。
            if (gateRequest == null) {
                desiredGateOn = true
                gateRestoreSentThisConn = false
            }
        }
        telemetry.reset(keepTick = !disconnect)
        stopSession()
        updateLink {
            it.copy(
                vehicleFresh = false,
                dispMode = 0,
                port10011Connected = it.port10011Connected && !disconnect,
                remote10011 = if (disconnect) "" else it.remote10011,
                local10011 = if (disconnect) null else it.local10011,
            )
        }
        if (wasFresh) listener.onProtocolLog("warn", "$reason，停止会话并恢复原车仪表")
    }

    @Synchronized
    private fun updateLink(block: (ClusterLinkSnapshot) -> ClusterLinkSnapshot) {
        val next = block(linkRef.get())
        linkRef.set(next)
        listener.onLinkChanged(next)
    }

    private fun send10010(
        msgType: Int,
        payload: ByteArray = ByteArray(0),
        flags: Int = 0,
        seq: Int = seq10010.getAndIncrement(),
        length: Int = payload.size,
        expectedSession: Int? = null,
        prefix: ByteArray? = null,
    ): Boolean {
        synchronized(writeLock10010) {
            val socket = sock10010 ?: return false
            val out = out10010 ?: return false
            if (expectedSession != null) {
                val link = linkRef.get()
                if (expectedSession != activeSession || !link.port10010Connected ||
                    !link.allowDisp || !link.animDone || gateSplashInFlight
                ) return false
            }
            val prefixLen = prefix?.size ?: 0
            val timeout =
                writeTimer.schedule(
                    { runCatching { socket.close() } },
                    1000L,
                    TimeUnit.MILLISECONDS,
                )
            return try {
                Xg10Protocol.writeHeader(header, msgType, seq, prefixLen + length, flags)
                out.write(header.array())
                if (prefix != null && prefixLen > 0) out.write(prefix, 0, prefixLen)
                if (length > 0) out.write(payload, 0, length)
                out.flush()
                true
            } catch (e: Exception) {
                runCatching { socket.close() }
                false
            } finally {
                timeout.cancel(false)
            }
        }
    }

    // ==================== TCP 10010 Accept & Session Loop ====================

    private fun acceptLoop10010() {
        while (running.get()) {
            try {
                val server =
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress("0.0.0.0", port10010))
                    }
                srv10010 = server
                while (running.get()) {
                    val sock = server.accept()
                    val epoch = connEpoch10010.incrementAndGet()
                    synchronized(writeLock10010) { runCatching { sock10010?.close() } }
                    ioExec.execute { handleClient10010(sock, epoch) }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    listener.onProtocolLog("warn", "10010 Server 重建中: ${e.message}")
                    Thread.sleep(1000)
                }
            }
        }
    }

    private fun handleClient10010(sock: Socket, epoch: Int) {
        val remote = sock.remoteSocketAddress.toString()
        sock.tcpNoDelay = true
        sock.soTimeout = 5500 // 5 秒读超时，防止锁车异常掉电半开连接
        synchronized(this) {
            if (connEpoch10010.get() != epoch) {
                sock.close()
                return
            }
            resetControl()
            probe.connected()
            sock10010 = sock
            out10010 = BufferedOutputStream(sock.getOutputStream(), 128 * 1024)
            gateRestoreSentThisConn = false
            seenFirstTelemThisConn = false
            // After reconnect require a new packet; never display a previous connection's state.
            telemetry.reset(keepTick = true)
            updateLink {
                it.copy(
                    port10010Connected = true,
                    decodedFps = null,
                    // 0x03 声明只属于给出它的控制连接，重连后重新按软件号识别。
                    deviceInfo =
                        if (it.deviceInfo.detectedBy == DEVICE_INFO_SOURCE)
                            it.deviceInfo.copy(
                                modelId = "XG10", displayName = "未知 XG10 仪表",
                                detectedBy = "auto", swVersion = "",
                            )
                        else it.deviceInfo,
                    restartSupport = probe.status,
                    remote10010 = remote,
                    local10010 = sock.localAddress,
                    vehicleFresh = false,
                    animDone = false,
                    allowDisp = false,
                    sessionReady = false,
                )
            }
        }
        listener.onProtocolLog("ok", "10010 仪表已连入: $remote")

        try {
            val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 32 * 1024))
            while (running.get() && !sock.isClosed && connEpoch10010.get() == epoch) {
                val frame = Xg10Protocol.readFrame(input)
                synchronized(this) {
                    if (connEpoch10010.get() != epoch) return
                    when (frame.msgType) {
                        Xg10Protocol.MSG_HELLO_TELEMETRY ->
                            Xg10Protocol.parseTelemetry(frame.payload)?.let { reported ->
                                val prev = linkRef.get()
                                helloTick = reported.uptimeMs
                                val t = filterNativeResume(reported, prev)
                                observeNativePaging(t, prev)
                                if (
                                    seenFirstTelemThisConn &&
                                        !gateSplashInFlight &&
                                        t.animDone &&
                                        t.allowDisp != prev.allowDisp
                                ) {
                                    if (t.allowDisp && !oemPause.pendingHold) oemPause.cancel()
                                    desiredGateOn = t.allowDisp
                                }
                                // PING also succeeds on an idle cluster. Its HELLO is authoritative
                                // if a watchdog or a reset removed our acknowledged session.
                                if (
                                    !t.allowDisp ||
                                        !t.animDone ||
                                        (activeSession != null && t.videoState == 0 && (!activeSessionIsH264 || firstFrameConfirmed))
                                ) {
                                    if (activeSession != null)
                                        listener.onProtocolLog("warn", "视频会话 仪表已退出显示")
                                    if (!t.animDone && t.videoState != 0 && (activeSession != null || startRequest != null)) {
                                        stopSession()
                                    } else {
                                        decodedRate.reset()
                                        videoGate.reset()
                                        resetPageBursts()
                                        startRequest = null
                                        startIsH264 = false
                                        activeSession = null
                                        activeSessionIsH264 = false
                                        window = null
                                    }
                                }
                                seenFirstTelemThisConn = true
                                updateLink {
                                    it.copy(
                                        animDone = t.animDone,
                                        allowDisp = t.allowDisp,
                                        sessionReady = activeSession != null,
                                        outputFps = if (activeSession == null) 0f else it.outputFps,
                                        clusterDecodedFrames = t.decodedFrames,
                                        decodedFps = if (activeSession == null) null
                                            else decodedRate.observe(t.uptimeMs, t.decodedFrames, elapsedMs()),
                                        clusterErrFrames = t.errFrames,
                                        h264Capable = (t.caps and Xg10Protocol.CAP_RAM_OVERLAY) != 0,
                                        h264Loaded = overlayState == OverlayState.READY,
                                        activeCodec = if (activeSession != null && activeSessionIsH264) VideoCodec.H264 else VideoCodec.MJPEG,
                                        deviceInfo =
                                            it.deviceInfo.copy(
                                                screenWidth = t.screenW,
                                                screenHeight = t.screenH,
                                                caps = t.caps,
                                            ),
                                    )
                                }
                                restoreGateIfNeeded()
                                if (!prev.animDone && t.animDone) seedOemPage()
                            }
                        Xg10Protocol.MSG_DEVICE_INFO -> {
                            // 可选扩展包：UTF-8 JSON
                            // {"modelId":"F510S","displayName":"...","swVersion":"..."}
                            runCatching {
                                val o = org.json.JSONObject(String(frame.payload, Charsets.UTF_8))
                                // 缺少车型的扩展包不能把 F510C 锁定成默认 F510S。
                                val declaredId = o.optString("modelId", "").trim().ifEmpty {
                                    TargetRegistry.detectBySw(o.optString("swVersion", ""))?.id
                                        ?: return@runCatching
                                }
                                val known = TargetRegistry.byId(declaredId)
                                val declaredName = o.optString("displayName", "").ifBlank {
                                    known?.displayName ?: "五菱液晶仪表"
                                }
                                val dev =
                                    linkRef
                                        .get()
                                        .deviceInfo
                                        .copy(
                                            modelId = known?.id ?: declaredId,
                                            displayName = declaredName,
                                            detectedBy = DEVICE_INFO_SOURCE,
                                            swVersion = o.optString("swVersion", ""),
                                        )
                                updateLink { it.copy(deviceInfo = dev) }
                                listener.onProtocolLog(
                                    "ok",
                                    "收到扩展机型声明 0x03: ${dev.modelId} (${dev.displayName})",
                                )
                            }
                        }

                        Xg10Protocol.MSG_MOD_INFO ->
                            Xg10Protocol.parseModInfo(frame.payload)?.let { info ->
                                if (overlayState == OverlayState.ALLOCATING && overlayReq?.seq == frame.seq) {
                                    overlayLoadAddr = info.loadAddr
                                }
                            }

                        Xg10Protocol.MSG_MOD_DATA -> Unit

                        Xg10Protocol.MSG_ACK ->
                            Xg10Protocol.parseAck(frame.payload)?.let { ack ->
                                handleAck(frame.seq, ack.reqType, ack.errCode)
                            }
                        else -> Unit
                    }
                }
            }
        } catch (e: SocketTimeoutException) {
            listener.onProtocolLog("warn", "10010 读超时（仪表可能已下电），等待下次重连")
        } catch (_: Exception) {
            listener.onProtocolLog("warn", "10010 仪表已断开: $remote")
        } finally {
            runCatching { sock.close() }
            synchronized(this) {
                if (connEpoch10010.get() == epoch && sock10010 === sock) {
                    out10010 = null
                    sock10010 = null
                    resetControl()
                    updateLink {
                        it.copy(
                            port10010Connected = false,
                            decodedFps = null,
                            remote10010 = "",
                            local10010 = null,
                            animDone = false,
                            allowDisp = false,
                            sessionReady = false,
                            outputFps = 0f,
                            h264Capable = false,
                            h264Loaded = false,
                            activeCodec = VideoCodec.MJPEG,
                        )
                    }
                }
            }
        }
    }

    private fun handleStartAck(seq: Int, ok: Boolean, isH264: Boolean) {
        startRequest = null
        startIsH264 = false
        if (ok) {
            videoGate.reset()
            activeSession = seq
            activeSessionIsH264 = isH264
            firstFrame = null
            firstFrameConfirmed = false
            fpsWindowStart = elapsedMs()
            fpsWindowFrames = 0
            val baseline = currentSample()
            if (baseline == null || !linkRef.get().allowDisp) stopSession()
            else {
                latency.start(seq, baseline)
                resetPageBursts()
                controlPages.observe(baseline.state.curPage, baseline.state.uptimeMs)
                vehiclePages.observe(baseline.state.curPage, baseline.state.uptimeMs)
                updateLink {
                    it.copy(
                        sessionReady = true,
                        activeCodec = if (isH264) VideoCodec.H264 else VideoCodec.MJPEG,
                    )
                }
            }
        } else {
            window = null
            if (isH264) failOverlayToMjpeg("H264_START 返回错误", needUnload = true)
        }
    }

    private fun handleVideoFrameAck(seq: Int, ok: Boolean, error: Int, isH264: Boolean) {
        val start = activeSession ?: return
        if (seq - start <= 0) return
        val now = elapsedMs()
        if (!isH264 && expireProbe(now)) return
        if (videoGate.paced) {
            if (expireVideo(now)) return
            val current = telemetry.current(now) ?: return
            if (!videoGate.acknowledge(connEpoch10010.get(), start, current.generation, seq, now, ok))
                return
            if (!ok) listener.onProtocolLog("warn", "视频回执 仪表拒绝帧(${if (isH264) "H.264" else "MJPEG"})，代码 $error")
        }
        latency.acknowledge(start, seq, ok, now)
        if (!isH264) {
            probe.acknowledge(start, seq, error)
            publishRestartSupport()
        }
        if (ok && seq == firstFrame) firstFrameConfirmed = true
        if (error == Xg10Protocol.ERR_DECODE_FAIL || error == Xg10Protocol.ERR_BAD_FRAME)
            updateLink { it.copy(rejectedSession = start) }
        // A rejected last frame must never leave an older image alive via PING.
        if (!ok) {
            val waitForHello = error == Xg10Protocol.ERR_DISALLOWED && window?.mode == ClusterOutputMode.FULL_THEME
            if (waitForHello) disallowedUntil = now + 500L
            stopSession(keepNativePages = waitForHello)
        }
    }

    private fun sendNextOverlayChunk() {
        val rel = overlayRelocated ?: run {
            failOverlayToMjpeg("镜像丢失", needUnload = true)
            return
        }
        val rem = rel.image.size - overlayWriteOffset
        if (rem <= 0) {
            val seq = seq10010.getAndIncrement()
            overlayState = OverlayState.ACTIVATING
            overlayReq = Pending(seq, elapsedMs())
            val payload = Xg10Protocol.packModActivate(rel.image.size, rel.entryOff, rel.crc32, 0)
            if (!send10010(Xg10Protocol.MSG_MOD_ACTIVATE, payload, seq = seq)) {
                failOverlayToMjpeg("发送 ACTIVATE 失败", needUnload = false)
            }
            return
        }
        val chunkLen = minOf(4096, rem)
        val seq = seq10010.getAndIncrement()
        overlayState = OverlayState.WRITING
        overlayReq = Pending(seq, elapsedMs())
        val payload = Xg10Protocol.packModWrite(overlayWriteOffset, rel.image, overlayWriteOffset, chunkLen)
        overlayWriteOffset += chunkLen
        if (!send10010(Xg10Protocol.MSG_MOD_WRITE, payload, seq = seq)) {
            failOverlayToMjpeg("发送 WRITE 失败", needUnload = false)
        }
    }

    private fun handleAck(seq: Int, request: Int, error: Int) {
        val ok = error == Xg10Protocol.ERR_OK
        when (request) {
            Xg10Protocol.MSG_SET_GATE -> {
                if (gateRequest?.seq != seq) return
                gateRequest = null
                gateSplashInFlight = false
                if (ok) {
                    updateLink { it.copy(allowDisp = desiredGateOn) }
                    if (!desiredGateOn) seedOemPage()
                } else {
                    if (oemPause.active) {
                        oemPause.cancel()
                        desiredGateOn = linkRef.get().allowDisp
                    }
                    if (error == Xg10Protocol.ERR_BUSY) gateRestoreSentThisConn = false
                }
            }
            Xg10Protocol.MSG_STOP_SESSION -> {
                if (stopIsH264 || stopRequest?.seq != seq) return
                stopRequest = null
                if (!ok) runCatching { sock10010?.close() }
                else seedOemPage()
            }
            Xg10Protocol.MSG_START_SESSION -> {
                if (startIsH264 || startRequest?.seq != seq) return
                handleStartAck(seq, ok, isH264 = false)
            }
            Xg10Protocol.MSG_VIDEO_MJPEG -> {
                if (!activeSessionIsH264) handleVideoFrameAck(seq, ok, error, isH264 = false)
            }
            Xg10Protocol.MSG_MOD_ALLOC -> {
                if (overlayState != OverlayState.ALLOCATING || overlayReq?.seq != seq) return
                overlayReq = null
                if (!ok || overlayLoadAddr == 0) {
                    failOverlayToMjpeg("ALLOC err=$error", needUnload = false)
                    return
                }
                val wmod = h264WmodBytes
                val rel = if (wmod != null) WmodRelocator.relocate(wmod, overlayLoadAddr) else null
                if (rel == null) {
                    failOverlayToMjpeg("重定位失败", needUnload = true)
                    return
                }
                overlayRelocated = rel
                overlayWriteOffset = 0
                sendNextOverlayChunk()
            }
            Xg10Protocol.MSG_MOD_WRITE -> {
                if (overlayState != OverlayState.WRITING || overlayReq?.seq != seq) return
                overlayReq = null
                if (!ok) {
                    failOverlayToMjpeg("WRITE err=$error", needUnload = true)
                    return
                }
                sendNextOverlayChunk()
            }
            Xg10Protocol.MSG_MOD_ACTIVATE -> {
                if (overlayState != OverlayState.ACTIVATING || overlayReq?.seq != seq) return
                overlayReq = null
                overlayRelocated = null
                if (!ok) {
                    failOverlayToMjpeg("ACTIVATE err=$error", needUnload = true)
                    return
                }
                overlayState = OverlayState.READY
                listener.onProtocolLog("ok", "H.264 硬解模块已热加载到仪表 RAM @0x${(overlayLoadAddr.toLong() and 0xFFFFFFFFL).toString(16).uppercase()}")
                updateLink { it.copy(h264Loaded = true) }
            }
            Xg10Protocol.MSG_MOD_UNLOAD -> {
                if (overlayReq?.seq == seq) overlayReq = null
                overlayRelocated = null
                overlayLoadAddr = 0
                if (overlayState == OverlayState.UNLOADING) {
                    overlayState = if (preferH264) OverlayState.FAILED else OverlayState.IDLE
                }
                updateLink { it.copy(h264Loaded = false, activeCodec = VideoCodec.MJPEG) }
            }
            Xg10Protocol.MSG_MOD_CALL -> {
                if (startIsH264 && startRequest?.seq == seq) {
                    handleStartAck(seq, ok, isH264 = true)
                    return
                }
                if (stopIsH264 && stopRequest?.seq == seq) {
                    stopRequest = null
                    stopIsH264 = false
                    if (!ok) runCatching { sock10010?.close() }
                    else {
                        seedOemPage()
                        if (!preferH264 && overlayState == OverlayState.READY && overlayReq == null) {
                            startUnloadOverlay()
                        }
                    }
                    return
                }
                if (seq == lastH264PingSeq) return
                if (activeSessionIsH264) handleVideoFrameAck(seq, ok, error, isH264 = true)
            }
        }
        if (!ok) listener.onProtocolLog("warn", "指令 $request 返回 err=$error")
    }

    // ==================== TCP 10011 Accept & Vehicle Telemetry Loop ====================

    private fun acceptLoop10011() {
        while (running.get()) {
            try {
                val server =
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress("0.0.0.0", port10011))
                    }
                srv10011 = server
                while (running.get()) {
                    val sock = server.accept()
                    val epoch = connEpoch10011.incrementAndGet()
                    runCatching { sock10011?.close() }
                    sock10011 = sock
                    ioExec.execute { handleClient10011(sock, epoch) }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    listener.onProtocolLog("warn", "10011 Server 重建中: ${e.message}")
                    Thread.sleep(1000)
                }
            }
        }
    }

    private fun resetPageBursts() {
        disallowedUntil = Long.MIN_VALUE
        controlPages.reset()
        vehiclePages.reset()
    }

    private fun supportsNativePaging(model: String) =
        model == "F510S" || model == "F510C" || model == "F410S"

    /** 五页固件自行切换许可。禁用反向手势时不向合成器放行这一帧，也不取消原有计时。 */
    private fun filterNativeResume(t: Xg10Protocol.Telemetry, prev: ClusterLinkSnapshot): Xg10Protocol.Telemetry {
        if (!t.allowDisp || prev.allowDisp || !seenFirstTelemThisConn || !t.animDone ||
            gestureResume || !supportsNativePaging(prev.deviceInfo.modelId) || oemPause.pendingHold ||
            (desiredGateOn && (gateSplashInFlight || persistGateEnabled))
        ) return t
        if (!gateSplashInFlight) sendGateRequest(false, false)
        return t.copy(allowDisp = false)
    }

    /** 原生五页固件自行关门。只对实际手势安排恢复，绝不把普通关门当成翻页。 */
    private fun observeNativePaging(t: Xg10Protocol.Telemetry, prev: ClusterLinkSnapshot) {
        val full = prev.sessionReady && window?.mode == ClusterOutputMode.FULL_THEME
        if (!t.animDone || (!full && elapsedMs() > disallowedUntil) ||
            gateSplashInFlight || !seenFirstTelemThisConn || !prev.allowDisp || !prev.vehicleFresh ||
            !prev.port10011Connected || !supportsNativePaging(prev.deviceInfo.modelId)
        ) return
        controlPages.observe(t.curPage, t.uptimeMs)
        if (t.allowDisp) return
        // 关门的 HELLO 可能先于第五个车况报文。仅在此处用它补最后一页。
        vehiclePages.observe(t.curPage, t.uptimeMs)
        if (controlPages.matches(t.curPage, t.uptimeMs) || vehiclePages.matches(t.curPage, t.uptimeMs)) {
            currentSample()?.let { beginOemPause(it) }
        }
    }

    private fun beginOemPause(sample: VehicleSample) {
        oemPause.begin(sample, elapsedMs(), stay = !autoResumeAfterPaging)
        val message = if (autoResumeAfterPaging) "停止翻页 5 秒后恢复主题" else "保持原车界面"
        listener.onProtocolLog("info", "${sample.state.modelId} 五连翻返回原车，$message")
    }

    private fun resumeAfterPaging(now: Long) {
        val link = linkRef.get()
        if (!oemPause.due(now) || !link.animDone || !link.vehicleFresh ||
            !link.port10010Connected || !link.port10011Connected || link.allowDisp || link.sessionReady ||
            gateSplashInFlight || stopRequest != null || startRequest != null
        ) return
        val state = telemetry.current(now)?.state ?: return
        if (state.modelId != link.deviceInfo.modelId || state.allowDisp || state.dispMode != 0) return
        // 重新打开许可即可，合成器用当前主题和最新车况建立新会话。
        requestGate(true, playSplash = false)
        listener.onProtocolLog("info", "五连翻停留结束，申请恢复主题投屏")
    }

    // 原车车况可能先于关闭回执。以已知页码为起点，避免第一下只被当作基线。
    private fun seedOemPage() {
        if (!gestureResume || linkRef.get().allowDisp || gateSplashInFlight || stopRequest != null) return
        val sample = currentSample() ?: return
        if (sample.state.allowDisp || sample.state.dispMode != 0) return
        returnGesture.resetSequence()
        observeShortPageGesture(sample)
    }

    private fun observeShortPageGesture(sample: VehicleSample) {
        val link = linkRef.get()
        val session = activeSession?.takeIf {
            window?.mode == ClusterOutputMode.FULL_THEME && !gateSplashInFlight &&
                link.port10010Connected && link.port10011Connected && link.sessionReady &&
                link.vehicleFresh && link.animDone && link.allowDisp && link.dispMode == 2
        }
        val fromOem = gestureResume && !link.allowDisp && !link.sessionReady && link.animDone &&
            link.port10010Connected && link.port10011Connected && link.vehicleFresh &&
            !gateSplashInFlight && startRequest == null && stopRequest == null
        if (!returnGesture.observe(sample, link.deviceInfo, session, pageTracker.hasSavedExtendedCycle, fromOem)) return
        if (fromOem) {
            requestGate(true, playSplash = false)
            listener.onProtocolLog("info", "原车界面五连翻，申请恢复主题投屏")
        } else {
            requestGate(false, playSplash = false)
            if (gateRequest != null) beginOemPause(sample)
        }
    }

    private fun handleClient10011(sock: Socket, epoch: Int) {
        val remote = sock.remoteSocketAddress.toString()
        sock.soTimeout = 5500
        synchronized(this) {
            if (epoch != connEpoch10011.get()) {
                sock.close()
                return
            }
            invalidateVehicle("车况通道更换", disconnect = true)
            updateLink {
                it.copy(port10011Connected = true, remote10011 = remote, local10011 = sock.localAddress)
            }
        }
        listener.onProtocolLog("ok", "10011 车身通道已连入: $remote")

        try {
            val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 16 * 1024))
            while (running.get() && !sock.isClosed && connEpoch10011.get() == epoch) {
                val frame = Xg10Protocol.readFrame(input)
                if (frame.msgType != Xg10Protocol.MSG_VEHICLE_STATE || frame.payload.size < 184)
                    continue
                val received = elapsedMs()
                val state =
                    synchronized(this) {
                        if (epoch != connEpoch10011.get()) return
                        val decoded = decodeVehicleState184(frame.payload)
                        if (decoded != null) telemetry.current(elapsedMs())?.let { sample ->
                            // OEM windows do not necessarily display vehicle signals.
                            if (activeSession != null && window?.mode == ClusterOutputMode.FULL_THEME) {
                                latency.observe(sample, received)
                                vehiclePages.observe(decoded.curPage, decoded.uptimeMs)
                            }
                            oemPause.observe(sample, received)
                            observeShortPageGesture(sample)
                        }
                        decoded
                    }
                if (state != null) listener.onVehicleState(state)
            }
        } catch (_: Exception) {
            listener.onProtocolLog("warn", "10011 车身通道已断开: $remote")
        } finally {
            runCatching { sock.close() }
            synchronized(this) {
                if (connEpoch10011.get() == epoch) invalidateVehicle("车况通道断开", disconnect = true)
            }
        }
    }

    internal fun decodeVehicleState184(payload: ByteArray): StandardVehicleState? {
        if (payload.size != 184) return null
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val uptimeMs = bb.int.toLong() and 0xFFFFFFFFL
        val frameSequence = bb.int.toLong() and 0xFFFF_FFFFL
        val allowDisp = (bb.get().toInt() and 0xFF) != 0
        val curPage = bb.get().toInt() and 0xFF
        val dispMode = bb.get().toInt() and 0xFF
        val frameFlags = bb.get().toInt() and 0xFF
        val pkt10Len = bb.short.toInt() and 0xFFFF
        val pkt11Len = bb.short.toInt() and 0xFFFF
        if (pkt10Len != 112 || pkt11Len != 56 || payload.size != 16 + pkt10Len + pkt11Len)
            return null
        if (!telemetry.advances(uptimeMs)) return null

        // A heartbeat still renews freshness and reaches every subscriber. Reuse the
        // decoded values only for the same live generation and identical body/page/gate.
        val previous = previousPayload
        val old = telemetry.current(elapsedMs())?.state
        val selection = targetSelection()
        val curLink = linkRef.get()
        previousPayload = payload
        // 手动换型和迟到的 0x03 都可能不改变车况字节。
        if (
            old != null &&
                previous != null &&
                previousSelection == selection &&
                old.modelId == curLink.deviceInfo.modelId &&
                (old.modelId != "EQ100" || eq100Power.settled) &&
                (old.modelId != "F410S" || (f410sPower.settled && f410sPercent.settled)) &&
                (old.modelId == "EQ100" || old.curPage == curPage) &&
                old.allowDisp == allowDisp &&
                old.dispMode == dispMode &&
                (16 until payload.size).all { payload[it] == previous[it] }
        ) {
            val current = old.copy(
                uptimeMs = uptimeMs, animDone = curLink.animDone,
                frameSequence = frameSequence, frameFlags = frameFlags,
            )
            telemetry.publish(current, elapsedMs())
            return current
        }

        previousSelection = selection
        val p10 = ByteBuffer.wrap(payload, 16, pkt10Len).slice().order(ByteOrder.LITTLE_ENDIAN)
        val p11 =
            ByteBuffer.wrap(payload, 16 + pkt10Len, pkt11Len).slice().order(ByteOrder.LITTLE_ENDIAN)

        val swOffset = 16 + pkt10Len + 0x18
        var swLength = 0
        while (swLength < 19 && payload[swOffset + swLength] != 0.toByte()) swLength++
        val swVersion = if (swLength == 0 && Eq100Decoder.hasPartNumber(p11)) Eq100Decoder.PART_NUMBER
            else String(payload, swOffset, swLength, Charsets.US_ASCII)

        // 多固件车型识别（一个 App 适配多个 XG10 仪表固件）：
        // 若未收到 0x03 扩展包，按 pkt11 软件号特征 + 手动档案（TargetRegistry）解析。
        if (curLink.deviceInfo.detectedBy != DEVICE_INFO_SOURCE) {
            val resolved = TargetRegistry.resolve(swVersion, selection, headUnitModelHint)
            val resolvedModel = resolved.target?.id ?: "XG10"
            if (
                curLink.deviceInfo.swVersion != swVersion ||
                    curLink.deviceInfo.modelId != resolvedModel ||
                    curLink.deviceInfo.displayName != resolved.displayName ||
                    curLink.deviceInfo.detectedBy != resolved.detectedBy
            ) {
                val dev =
                    curLink.deviceInfo.copy(
                        modelId = resolvedModel,
                        displayName = resolved.displayName,
                        detectedBy = resolved.detectedBy,
                        swVersion = swVersion,
                    )
                updateLink { it.copy(dispMode = dispMode, deviceInfo = dev) }
                if (resolved.conflict) {
                    listener.onProtocolLog(
                        "warn",
                        "车型档案冲突：仪表标识 $swVersion 指向 ${resolved.target?.id}，与手动所选不符，按仪表标识处理",
                    )
                }
            } else if (curLink.dispMode != dispMode) {
                updateLink { it.copy(dispMode = dispMode) }
            }
        } else if (curLink.dispMode != dispMode) {
            updateLink { it.copy(dispMode = dispMode) }
        }

        val device = linkRef.get().deviceInfo
        if (device.modelId == "EQ100") {
            val previousEq = old?.takeIf { it.modelId == device.modelId && it.swVersion == swVersion }
            val state = Eq100Decoder.decode(
                p10, device, previousEq, uptimeMs, frameSequence, frameFlags,
                allowDisp, dispMode, linkRef.get().animDone, swVersion, eq100Power,
            )
            val before = previousEq?.takeIf { it.eq100TwoPages == state.eq100TwoPages }?.curPage
            if (before != null) {
                Eq100Decoder.direction(before, state.curPage, state.eq100TwoPages)?.let {
                    listener.onPageKeyEvent(before, state.curPage, it)
                }
            }
            return publishVehicle(state)
        }

        val powertrainCode = p10.get(0x01).toInt() and 0xFF
        val powertrain = if (powertrainCode == 0) "EV" else "PHEV"
        val word1 = p10.getInt(0x08).toLong() and 0xFFFFFFFFL
        val word2 = p10.getInt(0x0C).toLong() and 0xFFFFFFFFL
        val odoKm = p10.getInt(0x14).toLong() and 0xFFFFFFFFL
        val tripKm = (p10.getInt(0x18).toLong() and 0xFFFFFFFFL) / 10.0
        val speedKmh = p10.getShort(0x1C).toInt() and 0xFFFF
        val powerRaw = p10.getShort(0x20).toInt() and 0xFFFF
        val evRangeKm = p10.getShort(0x26).toInt() and 0xFFFF
        val soc = (p10.get(0x2A).toInt() and 0xFF).coerceIn(0, 100)
        val fuelRangeKm = p10.getShort(0x38).toInt() and 0xFFFF
        val fuelBars = p10.get(0x3A).toInt() and 0xFF
        val driveModeByte = p10.get(0x3B).toInt() and 0xFF
        val gearByte = p10.get(0x3C).toInt() and 0xFF
        val driveMode = if (driveModeByte in 32..126) driveModeByte.toChar().toString() else "N"
        val gearValid =
            gearByte == 'P'.code ||
                gearByte == 'R'.code ||
                gearByte == 'N'.code ||
                gearByte == 'D'.code
        val gear = if (gearValid) gearByte.toChar().toString() else "?"
        val percentRaw = p10.get(0x3E).toInt() and 0xFF
        val faultPopupId = p10.get(0x44).toInt() and 0xFF
        val adasPopupId = p10.get(0x46).toInt() and 0xFF

        val tpmsAlertWord = p10.getShort(0x48).toInt() and 0xFFFF
        val tireAlert =
            intArrayOf(
                tpmsAlertWord and 0x7,
                (tpmsAlertWord ushr 3) and 0x7,
                (tpmsAlertWord ushr 8) and 0x7,
                (tpmsAlertWord ushr 11) and 0x7,
            )
        val modeAndHighBeamByte = p10.get(0x68).toInt() and 0xFF
        val themeDark = (modeAndHighBeamByte and 0x3F) == 1
        val autoHighBeamMode = (modeAndHighBeamByte ushr 6) and 0x03
        val adasCollisionState = p10.get(0x60).toInt() and 0x07
        val brakeRedActive = (word1 and Xg10Protocol.BRAKE_RED_MASK) != 0L
        val brakeYellowActive =
            !brakeRedActive && ((word1 and Xg10Protocol.BRAKE_YELLOW_MASK) != 0L)
        val unknownLampState = adasCollisionState == 7

        val hour = p11.get(0x08).toInt() and 0xFF
        val minute = p11.get(0x09).toInt() and 0xFF
        val month = p11.get(0x06).toInt().takeIf { it in 1..12 }
        val lastDay = when (month) {
            null -> 0
            2 -> 29 // 只有月日，无年份
            4, 6, 9, 11 -> 30
            else -> 31
        }
        val day = p11.get(0x07).toInt().takeIf { it in 1..lastDay }
        val second = p11.get(0x0A).toInt().takeIf { hour in 0..23 && minute in 0..59 && it in 0..59 }
        val clockOffset = 16 + pkt10Len + 0x08
        val clockText =
            if (
                old != null && old.modelId == device.modelId &&
                    previous != null &&
                    previous[clockOffset] == hour.toByte() &&
                    previous[clockOffset + 1] == minute.toByte()
            )
                old.clockText
            else String.format("%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        val hevOdoKm = p11.getInt(0x2C).toLong() and 0xFFFFFFFFL

        // 断线、超时或换车型时重新建立起点，避免跨车况周期推断按键。
        val previousVehicle = old?.takeIf {
            it.modelId == device.modelId && it.powertrainCode == powertrainCode && it.swVersion == swVersion
        }
        val yunhai = device.modelId == "F410S"
        // 云海行驶页的两个通道分别滤波，数字 kW 向零取整。充电页单独使用未滤波的功率字。
        val powerKw = if (yunhai) f410sPower.sample(powerRaw and 0x7fff, previousVehicle == null) / 10
            else decodeF510sPowerKw(powerRaw)
        val powerPct = if (yunhai) f410sPercent.sample(percentRaw, previousVehicle == null).coerceIn(-100, 100)
            else percentRaw - 100
        val previousPage = previousVehicle?.curPage
        val threePages = device.modelId == "F510C" && powertrainCode == 0
        val cacheKey = if (previousPage == null) {
            InstrumentPageTracker.cacheKey(device.modelId, powertrainCode, swVersion)
        } else null
        val direction = pageTracker.observe(previousPage, curPage, threePages, cacheKey)
        if (previousPage != null && direction != null) {
            listener.onPageKeyEvent(previousPage, curPage, direction)
        }

        val oemTpms = F510Tpms.supports(device.modelId)
        val mux = p10.get(0x4E).toInt() and 0xFF
        val tirePageUnavailable = oemTpms && (mux and 4) != 0
        val tireKpa = IntArray(4)
        val tireTempC = IntArray(4) { StandardVehicleState.NO_TIRE_TEMPERATURE }
        for (i in 0..3) {
            if (tirePageUnavailable || (oemTpms && !F510Tpms.hasReading(tireAlert[i]))) continue
            val raw = p10.get(0x4A + i).toInt() and 0xFF
            tireKpa[i] = if (oemTpms) ((raw * 138 + 50) / 100).coerceAtMost(350) else (raw * 137 + 50) / 100
            // 失联、无效轮位或整页无读数后，等当前轮位重新轮询，不能恢复上次温度。
            if (i == (mux and 3)) {
                val rawTemp = p10.get(0x4F).toInt() and 0xFF
                val celsius = (rawTemp * 65 + 50) / 100 - 40
                tireTempC[i] = if (device.modelId == "F410S") celsius.coerceAtMost(125) else celsius
            } else if (previousVehicle != null) {
                tireTempC[i] = previousVehicle.tireTempC[i]
            }
        }

        // F510C 2.05/2.26 未证实 HDC 位定义，保留 lampWord2 原值。
        val hdcState = if (device.modelId == "F510C") 0 else ((word2 ushr 22) and 3).toInt()
        val assist = if (DriverAssistState.supports(device.modelId)) {
            DriverAssistState(
                word60 = p10.getInt(0x60).toLong() and 0xFFFF_FFFFL,
                word64 = p10.getInt(0x64).toLong() and 0xFFFF_FFFFL,
                chargingPage = p10.get(0x45).toInt() and 0xFF,
            )
        } else null
        val st =
            StandardVehicleState(
                modelId = device.modelId,
                screenWidth = device.screenWidth,
                screenHeight = device.screenHeight,
                uptimeMs = uptimeMs,
                powertrain = powertrain,
                themeDark = themeDark,
                gear = gear,
                driveMode = driveMode,
                speedKmh = speedKmh,
                powerKw = powerKw,
                powerPct = powerPct,
                soc = soc,
                evRangeKm = evRangeKm,
                fuelRangeKm = fuelRangeKm,
                fuelBars = fuelBars,
                odoKm = odoKm,
                tripKm = tripKm,
                hevOdoKm = hevOdoKm,
                curPage = curPage,
                allowDisp = allowDisp,
                dispMode = dispMode,
                animDone = linkRef.get().animDone,
                faultPopupId = faultPopupId,
                adasPopupId = adasPopupId,
                driverAssist = assist,
                powertrainCode = powertrainCode,
                vehicleFresh = true,
                frameSequence = frameSequence,
                frameFlags = frameFlags,
                powerRaw = powerRaw,
                energyFlowRaw = if (powertrainCode == 1 &&
                    (device.modelId == "F510S" || device.modelId == "F510C" || device.modelId == "F410S"))
                    p10.get(0x3D).toInt() and 0xFF else null,
                cumulativeAvgFuelRaw = if (powertrainCode == 1 && device.modelId == "F510C")
                    p10.getShort(0x32).toInt() and 0xFFFF else null,
                avgFuelRaw = p10.getShort(0x2C).toInt() and 0xFFFF,
                avgElectricRaw = p10.getShort(0x2E).toInt() and 0xFFFF,
                combinedFuelRaw = if (powertrainCode == 1 && AverageConsumption.reportsCombinedFuel(device.modelId))
                    p10.getShort(0x30).toInt() and 0xFFFF else null,
                chargeMinutesRemaining = if (yunhai && assist?.chargingPage == 3)
                    (p10.getShort(0x28).toInt() and 0xffff).takeIf { it < 60000 } else null,
                pageStatusWord = p10.getInt(0x40).toLong() and 0xFFFF_FFFFL,
                parkingRadar = ParkingRadarDecoder.decode(device.modelId, p10, previousVehicle?.parkingRadar),
                soundWordHigh = p10.getInt(0x54).toLong() and 0xFFFF_FFFFL,
                soundProcessingSkipped = if (yunhai) p10.get(0x05).toInt() and 0x40 != 0 else null,
                instrumentMonth = month,
                instrumentDay = day,
                instrumentSecond = second,
                mcuVersionMinor = p11.get(0x0C).toInt() and 0xFF,
                mcuVersionMajor = p11.get(0x0D).toInt() and 0xFF,
                soundWord = if (assist != null) p10.getInt(0x50).toLong() and 0xFFFF_FFFFL else null,
                tireKpa = tireKpa,
                tireTempC = tireTempC,
                tirePageUnavailable = tirePageUnavailable,
                tireAlert = tireAlert,
                lampWord1 = word1,
                lampWord2 = word2,
                carBodyWord = p10.getShort(0x10).toInt() and 0xFFFF,
                activeLamps =
                    if (old != null && old.lampWord1 == word1 && old.lampWord2 == word2 &&
                        old.hdcState == hdcState && old.adasCollisionState == adasCollisionState)
                        old.activeLamps
                    else Xg10Protocol.decodeActiveLamps(word1, word2, adasCollisionState, hdcState),
                swVersion = swVersion,
                clockText = clockText,
                autoHighBeamMode = autoHighBeamMode,
                hdcState = hdcState,
                adasCollisionState = adasCollisionState,
                brakeRedActive = brakeRedActive,
                brakeYellowActive = brakeYellowActive,
                gearValid = gearValid,
                unknownLampState = unknownLampState,
            )
        return publishVehicle(st)
    }

    private fun publishVehicle(st: StandardVehicleState): StandardVehicleState {
        telemetry.publish(st, elapsedMs())
        if (!linkRef.get().vehicleFresh) {
            updateLink { it.copy(vehicleFresh = true, dispMode = st.dispMode) }
            restoreGateIfNeeded()
        }
        return st
    }
}
