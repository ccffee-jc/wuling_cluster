package org.wulingcluster.protocol

import org.json.JSONObject
import org.wulingcluster.sdk.StandardVehicleState

data class AdapterDeviceInfo(
    val modelId: String = "F510S",
    val displayName: String = "五菱星光 S (F510S)",
    val screenWidth: Int = 1280,
    val screenHeight: Int = 480,
    val caps: Int = 0x7F,
    val detectedBy: String = "auto",
    val swVersion: String = "",
) {
    fun toJson(): JSONObject =
        JSONObject().apply {
            put("modelId", modelId)
            put("displayName", displayName)
            put("screenWidth", screenWidth)
            put("screenHeight", screenHeight)
            put("caps", "0x${caps.toString(16).uppercase()}")
            put("detectedBy", detectedBy)
            put("swVersion", swVersion)
        }
}

enum class VideoCodec(val label: String) {
    MJPEG("MJPEG"),
    H264("H.264"),
}

enum class ClusterOutputMode(val keepLayer1: Int, val label: String) {
    FULL_THEME(0, "全屏主题合成"),
    OEM_PIP(1, "原车+局部开窗"),
    OEM_HUD(2, "原车+暗底抠图HUD"),
}

data class ClusterLinkSnapshot(
    val port10010Connected: Boolean = false,
    val port10011Connected: Boolean = false,
    val vehicleFresh: Boolean = false,
    val remote10010: String = "",
    val remote10011: String = "",
    val animDone: Boolean = false,
    val allowDisp: Boolean = false,
    val sessionReady: Boolean = false,
    val dispMode: Int = 0,
    val sentFrames: Long = 0L,
    val clusterDecodedFrames: Long = 0L,
    val clusterErrFrames: Int = 0,
    val rejectedSession: Int? = null,
    val restartSupport: RestartSupport = RestartSupport.DISABLED,
    val lastFrameKb: Float = 0f,
    val outputFps: Float = 0f,
    val deviceInfo: AdapterDeviceInfo = AdapterDeviceInfo(),
    /** Successful decodes per instrument second from HELLO. Null until a fresh interval is available. */
    val decodedFps: Float? = null,
    /** The local ends of the accepted sockets identify the instrument network on multi-NIC units. */
    val local10010: java.net.InetAddress? = null,
    val local10011: java.net.InetAddress? = null,
    val h264Capable: Boolean = false,
    val h264Loaded: Boolean = false,
    val activeCodec: VideoCodec = VideoCodec.MJPEG,
)

interface VehicleAdapterListener {
    fun onLinkChanged(snapshot: ClusterLinkSnapshot)

    fun onVehicleState(state: StandardVehicleState)

    fun onPageKeyEvent(prevPage: Int, newPage: Int, direction: Int)

    fun onProtocolLog(level: String, message: String)
}

/** Only frames from the exact acknowledged session and telemetry generation may be sent. */
data class VideoWindow(
    val mode: ClusterOutputMode,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val hudThreshold: Int = 0,
)

data class VehicleSample(
    val state: StandardVehicleState,
    val generation: Long,
    val receivedAtMs: Long,
) {
    val criticalKey = state.criticalKey()
}

interface VehicleAdapter : ClusterDriver {
    fun setPagingRecovery(autoResume: Boolean, gestureResume: Boolean) {}

    fun currentSample(): VehicleSample?

    fun latencySnapshot(): DeliveryLatency = DeliveryLatency()

    fun confirmationSnapshot(): ConfirmationStats = ConfirmationStats()

    /** Only for full-screen output on receivers that ACK after decoding each image. */
    fun supportsFrameConfirmation(sample: VehicleSample): Boolean = false

    fun sendConfirmedFrame(
        session: Int, sample: VehicleSample, jpegBytes: ByteArray, length: Int,
        restart: Boolean, receipt: VideoReceipt,
    ): Boolean = false

    fun mayEncodeRestart(sample: VehicleSample): Boolean = false
}

interface ClusterDriver {
    fun start()

    fun stop()

    fun setPersistEnabled(enabled: Boolean, playSplashOnRestore: Boolean)

    fun setH264Overlay(enabled: Boolean, wmodBytes: ByteArray? = null) {}

    fun requestGate(enable: Boolean, playSplash: Boolean)

    fun prepareSession(window: VideoWindow, sample: VehicleSample): Int?

    fun stopSession()

    /** Only the compositor may renew an active session after checking its live inputs. */
    fun keepAlive(session: Int, sample: VehicleSample): Boolean

    /** Consumes the given prefix synchronously. The caller owns and may reuse the buffer. */
    fun sendVideoFrame(
        session: Int,
        sample: VehicleSample,
        jpegBytes: ByteArray,
        wantAck: Boolean = false,
        length: Int = jpegBytes.size,
        restart: Boolean = false,
    ): Boolean

    fun currentLink(): ClusterLinkSnapshot
}
