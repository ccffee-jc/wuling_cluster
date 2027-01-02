package org.wulingcluster.hub

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.PowerManager
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import org.wulingcluster.protocol.ClientWriter
import org.wulingcluster.protocol.TopicFilter
import org.wulingcluster.protocol.TargetRegistry
import org.wulingcluster.protocol.VehicleSnapshot
import android.view.Surface
import android.os.Binder
import org.wulingcluster.sdk.VideoChannel
import org.wulingcluster.theme.ClusterComponent
import org.wulingcluster.theme.NavDirectionDiagnostics
import org.wulingcluster.theme.NavTrafficLightDiagnostics
import org.wulingcluster.theme.StagedThemeImport
import org.wulingcluster.navmap.dji.DjiNavMapController
import org.wulingcluster.hub.music.online.OnlineMusicDataSource
import org.wulingcluster.hub.music.online.OnlineMusicStatus
import org.wulingcluster.hub.nav.AmapNavBridgeClient
import org.wulingcluster.hub.nav.AmapProtocolVersion
import org.wulingcluster.protocol.ClusterLinkSnapshot
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.protocol.ExternalVideoTcpServer
import org.wulingcluster.protocol.VehicleAdapter
import org.wulingcluster.theme.forDisplay
import org.wulingcluster.protocol.TelemetryWsServer
import org.wulingcluster.protocol.VehicleAdapterListener
import org.wulingcluster.protocol.Xg10Protocol
import org.wulingcluster.renderer.ClusterCompositorEngine
import org.wulingcluster.renderer.ExternalVideoManager
import org.wulingcluster.renderer.RenderStats
import org.wulingcluster.renderer.VideoLayerInfo
import org.wulingcluster.sdk.ClusterHubConstants
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.ClusterTopics
import org.wulingcluster.sdk.IClusterDataCallback
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavPanelSettings
import org.wulingcluster.sdk.LayerSpec
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.sdk.resolveThemeCapabilities
import org.wulingcluster.theme.ClusterIconProvider
import org.wulingcluster.theme.ThemePackage
import org.wulingcluster.theme.ThemeRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 基于 APK assets 目录的原厂 PNG 图标加载器（带内存缓存与失败记忆，避免每帧重复 IO）。 */
class AssetClusterIconProvider(
    private val assets: AssetManager,
    private val dir: String = "f510s_icons",
) : ClusterIconProvider {
    override val factoryPalette: Boolean get() = dir == "f510s_icons"
    private val cache = ConcurrentHashMap<String, Bitmap>()
    private val missing = ConcurrentHashMap.newKeySet<String>()

    override fun loadIcon(fileName: String): Bitmap? {
        if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) {
            return null
        }
        cache[fileName]?.let { cached ->
            if (!cached.isRecycled) return cached
            cache.remove(fileName, cached)
        }
        if (fileName in missing) return null
        val decoded = runCatching {
            assets.open("$dir/$fileName").use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()
        if (decoded == null) {
            missing.add(fileName)
            return null
        }
        val prev = cache.putIfAbsent(fileName, decoded)
        if (prev != null && !prev.isRecycled) {
            decoded.recycle()
            return prev
        }
        return decoded
    }
}

data class LogEntry(val time: String, val level: String, val message: String)

private class DataSubscriberInfo(
    val clientPackage: String,
    val topicMask: Int,
    val maxHz: Int,
    val callback: IClusterDataCallback,
    executor: java.util.concurrent.Executor,
    remove: (DataSubscriberInfo) -> Unit,
) {
    val filter = TopicFilter(topicMask, maxHz)
    val writer = ClientWriter(executor) { remove(this) }
    val death = IBinder.DeathRecipient { remove(this) }
}

/**
 * 车机聚合基座全局运行时单实例：
 * 统一管理 F510sAdapter(10010/10011)、主题仓库、最高 60 fps 合成引擎、AIDL 开放数据/视频总线及本地 WS/TCP 服务。
 */
object ClusterHubRuntime {

    private lateinit var appContext: Context
    private lateinit var projectionPrefs: ProjectionPreferences
    lateinit var themeRepo: ThemeRepository
        private set
    lateinit var platform: PlatformAdapter
        private set
    lateinit var adapter: VehicleAdapter
        private set
    lateinit var videoManager: ExternalVideoManager
        private set
    lateinit var compositor: ClusterCompositorEngine
        private set
    private val navDirections = NavDirectionDiagnostics()
    private val navLights = NavTrafficLightDiagnostics()
    private lateinit var diagnostics: ClusterDiagnostics
    lateinit var onlineMusicClient: OnlineMusicDataSource
        private set
    lateinit var navBridgeClient: AmapNavBridgeClient
        private set
    private lateinit var djiNavMap: DjiNavMapController
    private lateinit var telemetryWs: TelemetryWsServer
    private lateinit var videoTcp: ExternalVideoTcpServer

    private const val L31_PREFS_FILE = "cluster_l31_prefs"
    private const val KEY_L31_COLOR_TONE = "color_tone"
    private const val KEY_L31_FOLLOW_DAY_NIGHT = "follow_vehicle_day_night"
    private const val KEY_L31_MANUAL_DAY = "manual_day_mode"
    private const val KEY_L31_SUB_PANEL = "sub_panel_mode"
    private const val KEY_NAV_PANEL_ORDER = "nav_panel_order"
    private const val KEY_NAV_PANEL_DISABLED = "nav_panel_disabled"
    private const val KEY_DJI_NAVMAP_ONLINE_TILES = "dji_navmap_online_tiles"
    private const val KEY_SAVED_THEME_AUTHOR = "saved_theme_author"

    @Volatile private var initialized = false
    private val running = MutableStateFlow(false)
    internal val serviceState = running.asStateFlow()
    private val started get() = running.value
    internal val serviceRunning get() = started
    internal val runtimeReady get() = initialized
    @Volatile private var standbyRequested = false
    @Volatile private var standby = false
    private val powerHandler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile internal var navPreviewActive = false
        private set
    @Volatile private var navBridgeStarted = false
    @Volatile private var lastThemeDark: Boolean? = null
    @Volatile private var lastLampWords: Pair<Long, Long> = 0L to 0L

    private val clientPool = Executors.newCachedThreadPool()
    private val subscribers = CopyOnWriteArrayList<DataSubscriberInfo>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _link = MutableStateFlow(ClusterLinkSnapshot())
    val link: StateFlow<ClusterLinkSnapshot> = _link.asStateFlow()
    private val instrumentConnection = MutableStateFlow<InstrumentConnection?>(null)
    private val _usbLink = MutableStateFlow(InstrumentUsbStatus.disconnected)
    internal val usbLink = _usbLink.asStateFlow()
    private val usbMonitor = InstrumentUsbMonitor(clockMs = SystemClock::elapsedRealtime)

    internal suspend fun monitorInstrumentUsb(remind: (String) -> Unit) {
        usbMonitor.watch(instrumentConnection, { status ->
            if (_usbLink.value != status) {
                _usbLink.value = status
                if (status != InstrumentUsbStatus.checking && status != InstrumentUsbStatus.disconnected) {
                    reportDiagnostic(if (status.slow) "warn" else "info",
                        "仪表 USB 协商速率 ${status.summary} · ${status.detail}")
                }
            }
        }, remind)
    }

    private val vehicleLock = Any()
    private var appliedAutoModel: String? = null // guarded by vehicleLock
    private val _vehicle = MutableStateFlow(StandardVehicleState(vehicleFresh = false))
    val vehicle: StateFlow<StandardVehicleState> = _vehicle.asStateFlow()

    private val _themes = MutableStateFlow<List<ThemePackage>>(emptyList())
    val themes: StateFlow<List<ThemePackage>> = _themes.asStateFlow()

    private val _previousThemeId = MutableStateFlow<String?>(null)
    val previousThemeId = _previousThemeId.asStateFlow()

    private val _activeTheme = MutableStateFlow<ThemePackage?>(null)
    val activeTheme: StateFlow<ThemePackage?> = _activeTheme.asStateFlow()

    private val _navMapNeedsPermission = MutableStateFlow(false)
    val navMapNeedsPermission: StateFlow<Boolean> = _navMapNeedsPermission.asStateFlow()

    private val _navMapPermissionRequestSeq = MutableStateFlow(0)
    val navMapPermissionRequestSeq: StateFlow<Int> = _navMapPermissionRequestSeq.asStateFlow()

    private val _djiNavMapOnlineTiles = MutableStateFlow(true)
    val djiNavMapOnlineTiles: StateFlow<Boolean> = _djiNavMapOnlineTiles.asStateFlow()

    private val _outputMode = MutableStateFlow(ClusterOutputMode.FULL_THEME)
    val outputMode: StateFlow<ClusterOutputMode> = _outputMode.asStateFlow()

    private val _fixedDrawFps = MutableStateFlow(ProjectionPreferences.DEFAULT_DRAW_FPS)
    internal val fixedDrawFps = _fixedDrawFps.asStateFlow()

    private val _h264OverlayEnabled = MutableStateFlow(false)
    val h264OverlayEnabled: StateFlow<Boolean> = _h264OverlayEnabled.asStateFlow()
    @Volatile private var h264WmodBytes: ByteArray? = null

    // Short, in-memory history. No vehicle payloads, locations or bitmaps.
    private val _renderStats = MutableStateFlow<List<RenderStats>>(emptyList())
    val renderStats = _renderStats.asStateFlow()

    private val _videoLayers = MutableStateFlow<List<VideoLayerInfo>>(emptyList())
    val videoLayers: StateFlow<List<VideoLayerInfo>> = _videoLayers.asStateFlow()

    private val _subscriberNames = MutableStateFlow<List<String>>(emptyList())
    val subscriberNames: StateFlow<List<String>> = _subscriberNames.asStateFlow()

    private val _wsClientCount = MutableStateFlow(0)
    val wsClientCount: StateFlow<Int> = _wsClientCount.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _startOnBoot = MutableStateFlow(true)
    val startOnBoot: StateFlow<Boolean> = _startOnBoot.asStateFlow()

    private val _persistEnabled = MutableStateFlow(true)
    val persistEnabled: StateFlow<Boolean> = _persistEnabled.asStateFlow()

    private val _restoreSplash = MutableStateFlow(false)
    val restoreSplash: StateFlow<Boolean> = _restoreSplash.asStateFlow()

    private val _pagingAutoResume = MutableStateFlow(false)
    val pagingAutoResume = _pagingAutoResume.asStateFlow()

    private val _pagingGestureResume = MutableStateFlow(true)
    val pagingGestureResume = _pagingGestureResume.asStateFlow()

    private val _widgetsAboveVideo = MutableStateFlow(true)
    val widgetsAboveVideo = _widgetsAboveVideo.asStateFlow()

    private val _safetyOverlay = MutableStateFlow(false)
    val safetyOverlay: StateFlow<Boolean> = _safetyOverlay.asStateFlow()

    private val _showAllIconsPreview = MutableStateFlow(false)
    val showAllIconsPreview: StateFlow<Boolean> = _showAllIconsPreview.asStateFlow()

    private val _whitelistEnabled = MutableStateFlow(false)
    val whitelistEnabled: StateFlow<Boolean> = _whitelistEnabled.asStateFlow()

    private lateinit var themePager: ThemePager
    private val _l31VisualPrefs = MutableStateFlow(L31VisualPrefs())
    val l31VisualPrefs: StateFlow<L31VisualPrefs> = _l31VisualPrefs.asStateFlow()

    private val _navSnapshot = MutableStateFlow(ClusterNavSnapshot.EMPTY)
    val navSnapshot: StateFlow<ClusterNavSnapshot> = _navSnapshot.asStateFlow()

    private val _fullWidthNavPreview = MutableStateFlow(false)
    val fullWidthNavPreview: StateFlow<Boolean> = _fullWidthNavPreview.asStateFlow()

    val musicSnapshot: StateFlow<L31MusicSnapshot>
        get() = onlineMusicClient.snapshotFlow

    val onlineMusicStatus: StateFlow<OnlineMusicStatus>
        get() = onlineMusicClient.status

    private val _allowedPackages = MutableStateFlow(
        setOf(
            "org.wulingcluster.demo",
            "org.wulingcluster.demo.staticcard",
            "org.wulingcluster.hub",
        ),
    )
    val allowedPackages: StateFlow<Set<String>> = _allowedPackages.asStateFlow()

    // 自动识别或 TargetRegistry 中的手动车型档案。
    private val _targetSelection = MutableStateFlow(TargetRegistry.AUTO)
    val targetSelection: StateFlow<String> = _targetSelection.asStateFlow()

    // 高德车机版协议模式（auto / 9.1 / 9.5）
    private val _amapProtocolMode = MutableStateFlow(AmapProtocolVersion.AUTO.id)
    val amapProtocolMode: StateFlow<String> = _amapProtocolMode.asStateFlow()

    @Synchronized
    fun init(context: Context, device: PlatformAdapter = AndroidHeadUnit(context.applicationContext)) {
        if (initialized) return
        appContext = context.applicationContext
        _startOnBoot.value = ClusterBootReceiver.isEnabled(appContext)
        projectionPrefs = ProjectionPreferences(appContext)
        _persistEnabled.value = projectionPrefs.restoreProjection
        _restoreSplash.value = false
        _pagingAutoResume.value = projectionPrefs.pagingAutoResume
        _pagingGestureResume.value = projectionPrefs.pagingGestureResume
        _outputMode.value = projectionPrefs.outputMode
        diagnostics = ClusterDiagnostics(appContext.filesDir)
        diagnostics.restore { entries ->
            synchronized(timeFmt) {
                _logs.value = (entries.map { LogEntry("历史", "info", it) } + _logs.value).takeLast(150)
            }
        }
        themeRepo = ThemeRepository(appContext, device.profile)
        platform = device
        _targetSelection.value = platform.targetSelection
        _amapProtocolMode.value = AmapProtocolVersion.fromId(platform.amapProtocolMode).id
        val profile = platform.profile

        // 初始化若在加载主题时失败，重试前先释放上次的图层读取线程。
        if (::videoManager.isInitialized) videoManager.release()
        videoManager = ExternalVideoManager(profile.width, profile.height,
            onLayersChanged = { list -> _videoLayers.value = list },
            onLog = { lvl, msg -> addLog(lvl, msg) },
        )

        themePager = ThemePager(loadL31Prefs(appContext))
        _l31VisualPrefs.value = themePager.effective
        adapter = platform.connect(
            object : VehicleAdapterListener {
                override fun onLinkChanged(snapshot: ClusterLinkSnapshot) {
                    synchronized(vehicleLock) {
                        val old = _link.value
                        _link.value = snapshot
                        // Do not wake a USB observer on per-frame updates or throughput samples.
                        if (old.port10010Connected != snapshot.port10010Connected ||
                            old.port10011Connected != snapshot.port10011Connected ||
                            old.local10010 != snapshot.local10010 || old.local10011 != snapshot.local10011 ||
                            old.remote10010 != snapshot.remote10010 || old.remote10011 != snapshot.remote10011
                        ) {
                            instrumentConnection.value = if (started) snapshot.instrumentConnection() else null
                        }
                        val changedModel = old.deviceInfo.modelId != snapshot.deviceInfo.modelId
                        if (old.port10010Connected != snapshot.port10010Connected ||
                            old.port10011Connected != snapshot.port10011Connected ||
                            old.sessionReady != snapshot.sessionReady || old.vehicleFresh != snapshot.vehicleFresh
                        ) {
                            // 受控诊断日志（E2E/实车联调判定通道：XG10 链路状态）
                            android.util.Log.i("ClusterLinkState",
                                "10010=${snapshot.port10010Connected} 10011=${snapshot.port10011Connected} " +
                                    "session=${snapshot.sessionReady} fresh=${snapshot.vehicleFresh}")
                            reportDiagnostic("info", "投屏通道 视频=${snapshot.port10010Connected} " +
                                "车况=${snapshot.port10011Connected} 有效=${snapshot.vehicleFresh} 会话=${snapshot.sessionReady}")
                        }
                        val powerLinkChanged =
                            old.vehicleFresh != snapshot.vehicleFresh || old.animDone != snapshot.animDone
                        if (standbyRequested && powerLinkChanged) {
                            // 仅当车况有效且仪表就绪时清空旧的下电请求，避免主线程尚未处理断线/IG OFF 就提前取消待机。
                            if (snapshot.vehicleFresh && snapshot.animDone) standbyRequested = false
                            powerHandler.post { reconcilePower() }
                        }
                        // Auto-detection often finishes after the persisted theme has loaded.
                        // Schedule disk work outside the receive thread and the vehicle lock.
                        if (snapshot.vehicleFresh && (!old.vehicleFresh || changedModel)) {
                            val detected = autoModel(snapshot)
                            if (detected != null && detected != appliedAutoModel)
                                clientPool.execute { reconcileThemeModel(detected) }
                        }
                        themePager.onLink(snapshot, changedModel)
                        publishL31PrefsLocked()
                        if (old.port10010Connected != snapshot.port10010Connected ||
                            old.vehicleFresh != snapshot.vehicleFresh || changedModel)
                            notifySubscribersConn(snapshot)
                        // 断连及换型不应把旧车的灯、弹窗或巡航数据继续交给新订阅者。
                        if (old.vehicleFresh && (!snapshot.vehicleFresh || changedModel)) {
                            val cleared = _vehicle.value.withoutInstrumentSignals()
                            _vehicle.value = cleared
                            if (initialized) navBridgeClient.setVehicleStopped(false)
                            publishSnapshot(cleared)
                        }
                    }
                    compositor.wake()
                }

                override fun onVehicleState(state: StandardVehicleState) {
                    synchronized(vehicleLock) {
                        val link = _link.value
                        if (!link.vehicleFresh || state.modelId != link.deviceInfo.modelId) return
                        if (started) {
                            themePager.onFrame(state, _outputMode.value, onlineMusicClient)
                            publishL31PrefsLocked()
                        }
                        _vehicle.value = state
                        if (initialized) navBridgeClient.setVehicleStopped(state.vehicleFresh != false && state.speedKmh == 0)
                        compositor.onVehicleSample()
                        publishSnapshot(state)
                    }
                    broadcastVehicleChanges(state)
                }

                override fun onPageKeyEvent(prevPage: Int, newPage: Int, direction: Int) {
                    synchronized(vehicleLock) {
                        if (started) themePager.onPageKey(prevPage, newPage, direction)
                    }
                    addLog("info", "方向盘分页键: $prevPage -> $newPage (${if (direction > 0) "下翻" else "上翻"})")
                    dispatchPageKeyToOpenBus(prevPage, newPage, direction)
                }

                override fun onProtocolLog(level: String, message: String) {
                    if (message.startsWith("仪表重新上电，")) BootDiagnostics.record(appContext, message)
                    if (message.startsWith("视频回执 ") || message.startsWith("视频写入 ") ||
                        message.startsWith("视频会话 ") || message.startsWith("10010 读超时")
                    ) reportDiagnostic(level, message) else addLog(level, message)
                }
            },
        )

        onlineMusicClient = OnlineMusicDataSource(appContext) { lvl, msg ->
            addLog(lvl, msg)
            if (msg.startsWith("第三方音乐")) {
                android.util.Log.i("ClusterHubLyrics", msg)
            }
        }

        navBridgeClient = AmapNavBridgeClient(
            context = appContext,
            onSnapshotChanged = { snapshot ->
                val previous = _navSnapshot.value
                _navSnapshot.value = snapshot
                // 受控诊断日志（E2E 与实车联调判定通道；灯/相机/模式变化时输出，含清灯空态，避免刷屏）
                runCatching {
                    val tl = snapshot.trafficLight
                    val cam = snapshot.camera
                    val stateChanged = tl != previous.trafficLight ||
                        cam != previous.camera ||
                        snapshot.mode != previous.mode
                    if (stateChanged) {
                        android.util.Log.i("ClusterNavState",
                            "mode=${snapshot.mode} trafficLight=$tl camera=$cam guide=${snapshot.guide != null}")
                    }
                }
                val nowElapsedMs = SystemClock.elapsedRealtime()
                navDirections.onSnapshot(snapshot, nowElapsedMs)?.let {
                    reportDiagnostic("info", it)
                }
                navLights.onSnapshot(snapshot, nowElapsedMs)?.let { line ->
                    runCatching { android.util.Log.i("ClusterNavLightRender", line) }
                }
                if (::djiNavMap.isInitialized) {
                    djiNavMap.onNavSnapshot(snapshot)
                }
                if (initialized) {
                    compositor.notifyNavStateChanged(previous, snapshot)
                }
            },
            onLog = { level, msg ->
                addLog(level, msg)
            },
            initialProtocolVersion = AmapProtocolVersion.fromId(_amapProtocolMode.value),
            onDeadlineRenewed = { _navSnapshot.value = it },
        )

        if (::djiNavMap.isInitialized) djiNavMap.release()
        val navMapTilesEnabled = appContext
            .getSharedPreferences(L31_PREFS_FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_DJI_NAVMAP_ONLINE_TILES, true)
        _djiNavMapOnlineTiles.value = navMapTilesEnabled
        djiNavMap = DjiNavMapController(
            context = appContext,
            onOverlayChanged = {
                if (initialized) compositor.notifyNavStateChanged()
            },
            onPermissionNeededChanged = { needed ->
                _navMapNeedsPermission.value = needed
            },
            onLog = { lvl, msg -> addLog(lvl, msg) },
            initialOnlineTilesEnabled = navMapTilesEnabled,
        )

        compositor = ClusterCompositorEngine(profile.width, profile.height,
            adapter = adapter,
            videoManager = videoManager,
            onStats = { stats ->
                val nav = navBridgeClient.timings.sample(SystemClock.elapsedRealtime())
                val measured = stats.copy(
                    navWaitMs = nav.waitMs, navOverdueMs = nav.overdueMs, coalesced = nav.merged,
                    navPeakQueued = nav.peakQueued, navOldestMs = nav.oldestMs,
                )
                val previous = _renderStats.value
                _renderStats.value = previous.takeLast(59) + measured
                recordSlowFrame(measured, previous.lastOrNull())
                _wsClientCount.value = telemetryWs.clientCount()
            },
        ).apply {
            targetFps = projectionPrefs.targetFps
            fixedDrawFps = projectionPrefs.fixedDrawFps
            _fixedDrawFps.value = fixedDrawFps
            jpegQuality = projectionPrefs.jpegQuality
            fullRangeJpeg = projectionPrefs.fullRangeJpeg
            setOutputMode(_outputMode.value)
            setIconProvider(AssetClusterIconProvider(appContext.assets, "f510s_icons"))
            widgetsAboveNormalVideo = _widgetsAboveVideo.value
            showSafetyOverlay = _safetyOverlay.value
            showAllIconsPreview = _showAllIconsPreview.value
            setL31MusicDataSource(onlineMusicClient)
            setNavDataSource(navBridgeClient)
            setL31VisualPrefs(_l31VisualPrefs.value)
            setPreviewVisible(false)
        }

        telemetryWs = TelemetryWsServer(
            port = appContext.clusterPort(10021),
            bindHost = "0.0.0.0",
            snapshotProvider = { _vehicle.value },
            onLog = { lvl, msg -> addLog(lvl, msg) },
        )

        videoTcp = ExternalVideoTcpServer(
            port = appContext.clusterPort(10020),
            bindHost = "0.0.0.0",
            onFrame = { source, spec, jpeg -> videoManager.ingestTcpJpegFrame(source, spec, jpeg, _activeTheme.value) },
            onLayerClosed = videoManager::closeTcpLayer,
            onLog = { lvl, msg -> addLog(lvl, msg) },
        )

        // 自动扫描外部侧载目录（便于通过 adb push 直接加载原车 1:1 复刻 .wctheme.zip）
        h264WmodBytes = runCatching {
            appContext.assets.open("overlays/f510s_h264.wmod").use { it.readBytes() }
        }.onFailure {
            addLog("warn", "未找到 H.264 热加载模块资源: ${it.message}")
        }.getOrNull()
        _h264OverlayEnabled.value = projectionPrefs.h264OverlayEnabled
        adapter.setH264Overlay(_h264OverlayEnabled.value, h264WmodBytes)
        autoImportSideLoadedThemes()
        val active = loadActiveTheme()
        refreshThemes()
        applyTheme(active)
        bindThemeRuntime(appContext)
        initialized = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ThermalMonitor.install(appContext.getSystemService(PowerManager::class.java), compositor)
            } catch (e: RuntimeException) {
                // 部分车机没有实现温控服务，仍应正常启动投屏。
                addLog("warn", "系统温控状态不可用 · ${e.javaClass.simpleName}")
            }
        }
        reconcileNavBridge("init")
        addLog("ok", "Wuling Cluster Hub 初始化完成，当前主题: ${active.manifest.name}")
    }

    // 与进程级 compositor 一同初始化一次。隔离 API 29 类型，兼容 Android 9 车机。
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private object ThermalMonitor {
        fun install(power: PowerManager, engine: ClusterCompositorEngine) {
            power.addThermalStatusListener { status ->
                engine.thermalLimited = status >= PowerManager.THERMAL_STATUS_SEVERE
            }
            engine.thermalLimited = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        }
    }

    @Synchronized
    fun startServices() {
        if (!initialized || started || appContext.packageName.endsWith(".storetest")) return
        running.value = true
        try {
            adapter.setPersistEnabled(_persistEnabled.value, _restoreSplash.value)
            adapter.setPagingRecovery(_pagingAutoResume.value, _pagingGestureResume.value)
            adapter.start()
            onlineMusicClient.start()
            reconcileNavBridge("start_services")
            telemetryWs.start()
            videoTcp.start()
            compositor.start()
            if (standbyRequested) reconcilePower()
        } catch (e: Exception) {
            stopServices()
            throw e
        }
    }

    internal fun setPowerStandby(requested: Boolean) {
        synchronized(vehicleLock) { standbyRequested = requested }
        if (started) reconcilePower()
    }

    /** 保留车况和视频端口监听。单独熄屏、有效车况且仪表仍在运行时的提前下电通知都不能打断仪表。 */
    @Synchronized
    private fun reconcilePower() {
        if (!started) return
        val link = _link.value
        val pause = standbyRequested && (!link.vehicleFresh || !link.animDone)
        if (pause == standby) return
        standby = pause
        // 无车况或仪表 IG OFF 时停止投屏并暂停耗电模块。保留同一个合成器线程，避免快速唤醒时旧线程清除新帧。
        if (pause) runPowerAction("停止投屏") { adapter.stopSession() }
        compositor.setPreviewVisible(!pause && navPreviewActive)
        if (pause) compositor.trimMemory() else compositor.wake()
        BootDiagnostics.record(appContext, if (pause) "仪表已下电或车况断开，进入待机，保留仪表监听"
            else "退出待机，按上电偏好等待投屏")
        runPowerAction("音乐") {
            if (pause) onlineMusicClient.stop() else onlineMusicClient.start()
        }
        runPowerAction("导航") {
            reconcileNavBridge(if (pause) "power_off" else "power_on")
        }
    }

    private inline fun runPowerAction(name: String, action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            BootDiagnostics.record(appContext, "${name}切换异常 · ${e.javaClass.simpleName}")
            android.util.Log.w("ClusterBoot", name, e)
        }
    }

    @Synchronized
    fun stopServices() {
        if (!started) return
        running.value = false
        standby = false
        standbyRequested = false
        synchronized(vehicleLock) {
            instrumentConnection.value = null
            _usbLink.value = InstrumentUsbStatus.disconnected
            resetThemePagerLocked()
        }
        setFullWidthNavPreview(false)
        compositor.setPreviewVisible(false)
        runPowerAction("合成器") { compositor.stop() }
        runPowerAction("音乐") { onlineMusicClient.stop() }
        runPowerAction("导航") { reconcileNavBridge("stop_services") }
        runPowerAction("外部视频") { videoTcp.stop() }
        runPowerAction("车况总线") { telemetryWs.stop() }
        runPowerAction("仪表通道") { adapter.stop() }
    }

    fun autoImportSideLoadedThemes() {
        val dirs = listOfNotNull(
            appContext.getExternalFilesDir("import_themes"),
            File(android.os.Environment.getExternalStorageDirectory(), "WulingCluster/themes"),
        )
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) }?.forEach { zip ->
                val marker = File(appContext.filesDir, "imported_${zip.name}_${zip.lastModified()}.flag")
                if (!marker.exists()) {
                    runCatching {
                        FileInputStream(zip).use { fis ->
                            val imported = themeRepo.importThemeZip(fis)
                            marker.writeText(imported.manifest.id)
                            addLog("ok", "已自动导入本地主题包: ${imported.manifest.name} (${zip.name})")
                        }
                    }.onFailure { e ->
                        addLog("warn", "导入主题包失败 ${zip.name}: ${e.message}")
                    }
                }
            }
        }
    }

    fun refreshThemes() {
        val list = themeRepo.listThemes()
        _themes.value = list
        _previousThemeId.value = null
    }

    private fun loadActiveTheme() = themeRepo.loadActiveTheme {
        addLog("warn", "主题加载失败，使用默认主题：${it.message}")
    }

    private fun autoModel(link: ClusterLinkSnapshot) = link.deviceInfo.modelId.takeIf {
        link.vehicleFresh && _targetSelection.value == TargetRegistry.AUTO && TargetRegistry.byId(it) != null
    }

    @Synchronized
    private fun reconcileThemeModel(detected: String) {
        if (autoModel(_link.value) != detected) return
        val active = _activeTheme.value ?: return
        val id = active.manifest.id
        val manifest = _themes.value.firstOrNull { it.manifest.id == id }?.manifest ?: active.manifest
        val mismatch = manifest.supportedModels.isNotEmpty() && detected !in manifest.supportedModels
        if (!mismatch && manifest.variants.isEmpty()) return
        if (synchronized(vehicleLock) { appliedAutoModel == detected }) return
        try {
            if (!mismatch) {
                selectTheme(id)
                return
            }
            addLog("warn", "当前主题未适配 $detected，已保留本地副本")
        } catch (e: Exception) {
            addLog("warn", "加载 $detected 布局失败：${e.message}")
        }
        if (autoModel(_link.value) == detected && themeRepo.getActiveThemeId() == id) {
            runCatching { selectTheme(L31Constants.AMAP_NAV_VECTOR_THEME_ID) }
                .onFailure { addLog("warn", "恢复内置主题失败：${it.message}") }
        }
    }

    private fun applyTheme(theme: ThemePackage, autoModel: String? = null) = synchronized(vehicleLock) {
        appliedAutoModel = autoModel
        val pages = themePager.bind(theme, platform.profile.pages)
        publishL31PrefsLocked()
        _activeTheme.value = theme
        compositor.setTheme(pages)
        syncDjiNavMapTheme(theme)
    }

    private fun syncDjiNavMapTheme(theme: ThemePackage?) {
        if (!::djiNavMap.isInitialized) return
        val usesNavMap = theme?.widgets?.any { it.component == ClusterComponent.NAV_MAP } == true
        djiNavMap.setThemeUsesNavMap(usesNavMap)
    }

    fun isDjiNavMapSupported(): Boolean =
        ::djiNavMap.isInitialized && djiNavMap.isSupported()

    fun setDjiNavMapOnlineTiles(enabled: Boolean) {
        if (_djiNavMapOnlineTiles.value == enabled) return
        _djiNavMapOnlineTiles.value = enabled
        if (initialized) {
            appContext.getSharedPreferences(L31_PREFS_FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DJI_NAVMAP_ONLINE_TILES, enabled)
                .apply()
        }
        if (::djiNavMap.isInitialized) {
            djiNavMap.setOnlineTilesEnabled(enabled)
        }
    }

    fun requestNavMapLocationPermission() {
        _navMapPermissionRequestSeq.value += 1
    }

    fun onLocationPermissionResult() {
        if (::djiNavMap.isInitialized) {
            djiNavMap.onLocationPermissionResult()
        }
    }

    @Synchronized fun selectThemeById(themeId: String) {
        selectTheme(themeId)
    }

    @Synchronized fun selectTheme(themeId: String) {
        val profile = platform.profile
        val link = adapter.currentLink()
        if (link.port10010Connected && link.animDone) {
            require(link.deviceInfo.screenWidth == profile.width && link.deviceInfo.screenHeight == profile.height) {
                "仪表尺寸与当前驱动不匹配"
            }
        }
        val original = themeRepo.getTheme(themeId)
        themeRepo.checkCompatibility(original)
        val detected = autoModel(link)
        val models = original.manifest.supportedModels
        require(detected == null || models.isEmpty() || detected in models) {
            "该主题不支持当前车型 $detected"
        }
        val pkg = original.forDisplay(if (detected != null) profile.copy(id = detected) else profile)
        themeRepo.check(pkg)
        if (models.isNotEmpty() || original.manifest.variants.isNotEmpty()) {
            check(autoModel(adapter.currentLink()) == detected) { "车型状态已变化，请重新确认" }
        }
        themeRepo.activate(themeId)
        videoManager.updateSlots(pkg)
        applyTheme(pkg, detected)
        val caps = resolveThemeCapabilities(pkg.manifest.id)
        if (!caps.usesNavProtocol) NavPreview.stop()
        reconcileNavBridge("select_theme")
        refreshThemes()
        addLog("ok", "已应用主题：${pkg.manifest.name}")
    }

    fun currentVehicleModelId(): String {
        val link = _link.value
        val id = if (link.vehicleFresh) link.deviceInfo.modelId else _targetSelection.value
        return id.takeIf { it in themeVehicleModels }.orEmpty()
    }

    fun savedAuthorName(): String {
        if (!initialized) return ""
        return appContext.getSharedPreferences(L31_PREFS_FILE, Context.MODE_PRIVATE)
            .getString(KEY_SAVED_THEME_AUTHOR, "")
            .orEmpty()
            .trim()
    }

    fun defaultThemeAuthor(modelId: String = currentVehicleModelId()): String =
        ThemeAuthorPolicy.resolveDefaultAuthor(savedAuthorName(), modelId)

    fun preferredPublishAuthor(localAuthor: String, originAuthor: String?): String =
        ThemeAuthorPolicy.resolvePublishAuthor(
            savedAuthor = savedAuthorName(),
            localAuthor = localAuthor,
            originAuthor = originAuthor,
            modelId = currentVehicleModelId(),
        )

    fun rememberThemeAuthor(author: String, force: Boolean = false) {
        if (!initialized) return
        val next = ThemeAuthorPolicy.shouldPersistAuthor(savedAuthorName(), author, force) ?: return
        appContext.getSharedPreferences(L31_PREFS_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SAVED_THEME_AUTHOR, next)
            .apply()
    }

    fun importThemeFromStream(input: InputStream): ThemePackage {
        val pkg = themeRepo.importThemeZip(input)
        refreshThemes()
        addLog("ok", "已导入主题：${pkg.manifest.name}")
        return pkg
    }

    fun stageThemeFromStream(input: InputStream): StagedThemeImport =
        themeRepo.stageThemeZip(input)

    @Synchronized
    fun commitStagedThemeImport(
        staged: StagedThemeImport,
        overwrite: Boolean,
        versionOverride: String? = null,
    ): ThemePackage {
        val overwritingActive = overwrite && staged.imported.manifest.id == themeRepo.getActiveThemeId()
        val pkg = themeRepo.commitStagedTheme(
            staged = staged,
            overwrite = overwrite,
            versionOverride = versionOverride,
        ) { candidate ->
            if (!overwritingActive) return@commitStagedTheme
            val profile = platform.profile
            val link = adapter.currentLink()
            if (link.port10010Connected && link.animDone) {
                require(link.deviceInfo.screenWidth == profile.width && link.deviceInfo.screenHeight == profile.height) {
                    "仪表尺寸与当前驱动不匹配"
                }
            }
            themeRepo.checkCompatibility(candidate)
            val detected = autoModel(link)
            val models = candidate.manifest.supportedModels
            require(detected == null || models.isEmpty() || detected in models) {
                "该主题不支持当前车型 $detected"
            }
            val resolved = candidate.forDisplay(if (detected != null) profile.copy(id = detected) else profile)
            themeRepo.check(resolved)
        }
        if (overwritingActive) {
            compositor.invalidateThemeAssets()
            selectTheme(pkg.manifest.id)
            addLog("ok", "已覆盖更新并重新应用主题：${pkg.manifest.name} (v${pkg.manifest.version})")
        } else {
            refreshThemes()
            val action = if (overwrite) "已覆盖更新主题" else "已导入主题"
            addLog("ok", "$action：${pkg.manifest.name} (v${pkg.manifest.version})")
        }
        return pkg
    }

    /** 切换车型档案，持久化并刷新主题档案。 */
    @Synchronized
    fun setTargetSelection(id: String) {
        val normalized = TargetRegistry.byId(id)?.id ?: TargetRegistry.AUTO
        platform.selectTarget(normalized)
        _targetSelection.value = normalized
        val profile = platform.profile
        themeRepo = ThemeRepository(appContext, profile)
        runCatching {
            val pkg = loadActiveTheme()
            videoManager.updateSlots(pkg)
            applyTheme(pkg)
            reconcileNavBridge("select_target")
            autoModel(_link.value)?.let { reconcileThemeModel(it) }
        }.onFailure { addLog("warn", "切换车型档案后主题刷新失败：${it.message}") }
        refreshThemes()
        val label = TargetRegistry.byId(normalized)?.displayName ?: "自动识别（多固件）"
        addLog("ok", "车型档案切换：$label")
    }

    /** 切换高德车机版协议版本（auto / 9.1 / 9.5），持久化并立即热更新导航客户端。 */
    @Synchronized
    fun setAmapProtocolMode(modeId: String) {
        val mode = AmapProtocolVersion.fromId(modeId)
        platform.selectAmapProtocolMode(mode.id)
        _amapProtocolMode.value = mode.id
        if (initialized) {
            navBridgeClient.setProtocolVersionMode(mode)
        }
    }

    fun amapVersionHint(): String =
        if (initialized) {
            val installed = navBridgeClient.detectedVersionName()
            if (installed == null) "未检测到官方版高德，原车服务及广播自动接入"
            else "官方版 ${installed.ifBlank { "版本未知" }} · 查询 ${navBridgeClient.activeQueryVersionName()}"
        } else {
            "默认自动识别（9.1 / 9.5 双通道兼容）"
        }

    fun exportThemeToExternal(themeId: String, staticCompatible: Boolean = false): File {
        val exportDir = appContext.getExternalFilesDir("exports") ?: File(appContext.filesDir, "exports")
        val suffix = if (staticCompatible) ".static" else ""
        val outFile = File(exportDir, "$themeId$suffix.wctheme.zip")
        themeRepo.exportThemeZip(themeId, outFile, staticCompatible)
        addLog("ok", "主题已导出: ${outFile.absolutePath}")
        return outFile
    }

    internal val lastManualJpegQuality get() = projectionPrefs.manualJpegQuality

    // 只保存用户选择的目标值，链路降档、画质回退和静态精修不会改写偏好。
    internal fun saveEncodingPreferences() {
        projectionPrefs.saveEncoding(compositor.targetFps, compositor.jpegQuality, compositor.fixedDrawFps)
    }

    internal fun setFullRangeJpeg(enabled: Boolean) {
        projectionPrefs.fullRangeJpeg = enabled
        compositor.fullRangeJpeg = enabled
    }

    fun setH264OverlayEnabled(enabled: Boolean) {
        projectionPrefs.h264OverlayEnabled = enabled
        _h264OverlayEnabled.value = enabled
        if (initialized) {
            adapter.setH264Overlay(enabled, h264WmodBytes)
            compositor.wake()
        }
        addLog("info", "H.264 硬解热加载开关: ${if (enabled) "开启" else "关闭"}")
    }

    internal fun setDrawMode(fps: Int) {
        require(ProjectionPreferences.validDrawRate(fps))
        compositor.fixedDrawFps = fps
        _fixedDrawFps.value = fps
        saveEncodingPreferences()
    }

    fun setOutputMode(mode: ClusterOutputMode) {
        synchronized(vehicleLock) {
            if (_outputMode.value != mode) resetThemePagerLocked()
            projectionPrefs.outputMode = mode
            _outputMode.value = mode
            compositor.setOutputMode(mode)
        }
        addLog("info", "切换输出模式: ${mode.label}")
    }

    @JvmOverloads
    fun toggleGate(enable: Boolean, playSplash: Boolean = false) {
        if (!initialized) return
        adapter.requestGate(enable = enable, playSplash = false)
    }

    fun setStartOnBoot(enabled: Boolean) {
        try {
            ClusterBootReceiver.setEnabled(appContext, enabled)
            _startOnBoot.value = ClusterBootReceiver.isEnabled(appContext)
        } catch (e: SecurityException) {
            addLog("warn", "系统拒绝修改开机自启动：${e.message}")
        }
    }

    fun setPersistence(enabled: Boolean, splash: Boolean = false) {
        projectionPrefs.setRestoration(enabled, false)
        _persistEnabled.value = enabled
        _restoreSplash.value = false
        adapter.setPersistEnabled(enabled, false)
    }

    fun setPagingRecovery(
        autoResume: Boolean = _pagingAutoResume.value,
        gestureResume: Boolean = _pagingGestureResume.value,
    ) {
        if (!initialized) return
        projectionPrefs.setPagingRecovery(autoResume, gestureResume)
        _pagingAutoResume.value = autoResume
        _pagingGestureResume.value = gestureResume
        adapter.setPagingRecovery(autoResume, gestureResume)
    }

    fun setWidgetsAboveVideo(enabled: Boolean) {
        _widgetsAboveVideo.value = enabled
        if (initialized) compositor.widgetsAboveNormalVideo = enabled
    }

    fun setSafetyOverlay(enabled: Boolean) {
        _safetyOverlay.value = enabled
        if (initialized) {
            compositor.showSafetyOverlay = enabled
        }
        addLog("info", "传统/V2 主题叠加官方状态灯栏 ${if (enabled) "开启" else "关闭"}")
    }

    fun setShowAllIconsPreview(enabled: Boolean) {
        _showAllIconsPreview.value = enabled
        if (initialized) {
            compositor.showAllIconsPreview = enabled
        }
        addLog("info", "全图标暗底预览: ${if (enabled) "开启" else "关闭"}")
    }

    @Synchronized
    fun setPreviewListenerActive(active: Boolean) {
        navPreviewActive = active
        if (!active) {
            setFullWidthNavPreview(false)
        } else if (initialized) {
            NavPreview.resume()
        }
        if (initialized) {
            compositor.setPreviewVisible(active && !standby)
            reconcileNavBridge(if (active) "preview_enter" else "preview_exit")
        }
    }

    fun setL31ColorTone(tone: L31ColorTone) {
        updateL31VisualPrefs { it.copy(colorTone = tone) }
        addLog("info", "L3.1 色调切换为: ${if (tone == L31ColorTone.GOLD) "流光金" else "极光蓝"}")
    }

    fun setL31DayNightMode(
        followVehicle: Boolean,
        manualDay: Boolean = _l31VisualPrefs.value.manualDayMode,
    ) {
        updateL31VisualPrefs {
            it.copy(followVehicleDayNight = followVehicle, manualDayMode = manualDay)
        }
        val modeLabel = when {
            followVehicle -> "跟随原车"
            manualDay -> "强制日间"
            else -> "强制夜间"
        }
        addLog("info", "L3.1 昼夜模式切换为: $modeLabel")
    }

    fun setL31SubPanelMode(mode: L31SubPanelMode) {
        updateL31VisualPrefs(selectPanel = true) { it.copy(subPanelMode = mode) }
        addLog("info", "L3.1 副舱模式切换为 ${mode.label}")
    }

    fun setNavPanelSettings(settings: NavPanelSettings) {
        val panels = settings.normalized()
        updateL31VisualPrefs { prefs ->
            val selected = prefs.subPanelMode.takeUnless { it in panels.disabled } ?: L31SubPanelMode.AUTO
            prefs.copy(navPanels = panels, subPanelMode = selected)
        }
        addLog("info", "导航副舱翻页顺序 ${panels.order.filterNot { it in panels.disabled }.joinToString(" → ") { it.label }}")
    }

    fun isNavVectorTheme(theme: ThemePackage): Boolean =
        resolveThemeCapabilities(theme.manifest.id).usesNavProtocol

    fun supportsL31VisualPrefs(theme: ThemePackage): Boolean =
        theme.usesOfficialWidgets || resolveThemeCapabilities(theme.manifest.id).supportsL31VisualPrefs

    /** 仅当服务运行或预览页激活且当前主题依赖导航协议时保持真实导航桥接运行。 */
    private fun computeNavBridgeDesired(): Boolean {
        val activeTheme = _activeTheme.value ?: return false
        return !standby && (started || navPreviewActive) &&
            (activeTheme.usesNavigationWidgets || isNavVectorTheme(activeTheme))
    }

    private fun reconcileNavBridge(reason: String) {
        if (!initialized) return
        val desired = computeNavBridgeDesired()
        if (desired && !navBridgeStarted) {
            navBridgeClient.start()
            navBridgeStarted = true
            if (::djiNavMap.isInitialized) {
                djiNavMap.setBridgeRunning(true)
                syncDjiNavMapTheme(_activeTheme.value)
            }
            addLog("info", "高德导航协议桥已启动 ($reason)")
        } else if (!desired && navBridgeStarted) {
            navBridgeStarted = false
            if (::djiNavMap.isInitialized) {
                djiNavMap.setBridgeRunning(false)
            }
            navBridgeClient.stop()
            _navSnapshot.value = navBridgeClient.snapshot()
            compositor.notifyNavStateChanged()
            addLog("info", "高德导航协议桥已停止 ($reason)")
        }
    }

    @Synchronized
    fun setFullWidthNavPreview(enabled: Boolean) {
        _fullWidthNavPreview.value = enabled
        if (initialized) {
            compositor.wake()
        }
        if (!enabled) {
            NavPreview.stop()
        }
    }

    @Synchronized
    fun requestNavInitialSync() {
        if (!initialized) return
        val usesNav = _activeTheme.value?.let {
            it.usesNavigationWidgets || isNavVectorTheme(it)
        } == true
        if (!usesNav) {
            addLog("info", "当前主题不使用高德导航协议，跳过主动拉取")
            return
        }
        if (!navBridgeStarted) {
            reconcileNavBridge("manual_sync")
        }
        if (navBridgeStarted) {
            navBridgeClient.requestInitialSync()
            addLog("info", "已请求刷新高德导航连接")
        } else {
            addLog("warn", "高德导航协议桥未激活，无法主动拉取")
        }
    }

    fun reconnectMusicBridgeNow() {
        if (!initialized) return
        onlineMusicClient.refreshNow()
        addLog("info", "已请求刷新音乐来源")
    }

    /** Listener service callback; polling also re-checks access so no permission is assumed. */
    fun onStandardMediaAccessChanged() {
        if (initialized && started) onlineMusicClient.refreshNow()
    }

    private fun resetThemePagerLocked() {
        themePager.reset()
        publishL31PrefsLocked()
    }

    private fun publishL31PrefsLocked() {
        val prefs = themePager.effective
        if (_l31VisualPrefs.value == prefs) return
        _l31VisualPrefs.value = prefs
        if (initialized) compositor.setL31VisualPrefs(prefs)
    }

    private fun updateL31VisualPrefs(
        selectPanel: Boolean = false,
        transform: (L31VisualPrefs) -> L31VisualPrefs,
    ) {
        val saved = synchronized(vehicleLock) {
            val previous = themePager.saved
            val next = transform(previous)
            // 即便点回已保存的同一项，也要撤销方向盘的临时选页。
            themePager.updatePreferences(next, selectPanel)
            publishL31PrefsLocked()
            if (next == previous) return
            next
        }
        saveL31Prefs(appContext, saved)
    }

    private fun loadL31Prefs(context: Context): L31VisualPrefs {
        val sp = context.getSharedPreferences(L31_PREFS_FILE, Context.MODE_PRIVATE)
        val tone = runCatching {
            L31ColorTone.valueOf(sp.getString(KEY_L31_COLOR_TONE, L31ColorTone.GOLD.name)!!)
        }.getOrDefault(L31ColorTone.GOLD)
        val subPanel = runCatching {
            L31SubPanelMode.valueOf(sp.getString(KEY_L31_SUB_PANEL, L31SubPanelMode.AUTO.name)!!)
        }.getOrDefault(L31SubPanelMode.AUTO)
        fun readPanels(key: String) = sp.getString(key, "").orEmpty().split(',').mapNotNull { name ->
            L31SubPanelMode.entries.find { it.name == name }
        }
        val panels = NavPanelSettings(
            order = readPanels(KEY_NAV_PANEL_ORDER),
            disabled = readPanels(KEY_NAV_PANEL_DISABLED).toSet(),
        ).normalized()
        val prefs = L31VisualPrefs(
            colorTone = tone,
            followVehicleDayNight = sp.getBoolean(KEY_L31_FOLLOW_DAY_NIGHT, true),
            manualDayMode = sp.getBoolean(KEY_L31_MANUAL_DAY, false),
            subPanelMode = subPanel,
            inspectAll45Lamps = false,
            navPanels = panels,
        )
        return prefs
    }

    private fun saveL31Prefs(context: Context, prefs: L31VisualPrefs) {
        context.getSharedPreferences(L31_PREFS_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_L31_COLOR_TONE, prefs.colorTone.name)
            .putBoolean(KEY_L31_FOLLOW_DAY_NIGHT, prefs.followVehicleDayNight)
            .putBoolean(KEY_L31_MANUAL_DAY, prefs.manualDayMode)
            .putString(KEY_L31_SUB_PANEL, prefs.subPanelMode.name)
            .putString(KEY_NAV_PANEL_ORDER, prefs.navPanels.order.joinToString(",") { it.name })
            .putString(KEY_NAV_PANEL_DISABLED, prefs.navPanels.disabled.joinToString(",") { it.name })
            .apply()
    }

    fun isShowAllIconsPreview(): Boolean = _showAllIconsPreview.value

    const val DEFAULT_CAPTURE_FILE_NAME = "last_frame.png"
    private const val CAPTURE_SUBDIR = "cluster_captures"
    private val CAPTURE_FILE_NAME_REGEX = Regex("^[A-Za-z0-9._-]{1,64}\\.png$")

    fun isValidCaptureFileName(fileName: String): Boolean =
        CAPTURE_FILE_NAME_REGEX.matches(fileName) &&
            !fileName.contains("..") &&
            !fileName.startsWith('.')

    /** 仅允许写入应用专属 cluster_captures 目录内的 .png 文件，返回最终写入的安全 File，失败返回 null。 */
    fun dumpLatestFramePng(fileName: String = DEFAULT_CAPTURE_FILE_NAME): File? {
        if (!isValidCaptureFileName(fileName)) {
            if (initialized) addLog("warn", "拒绝非法截图文件名: $fileName")
            return null
        }
        if (!initialized) return null
        val bmp = compositor.captureLatestRenderedBitmap() ?: return null
        return saveBitmapToCaptureDir(bmp, fileName, recycleAfter = true)
    }

    internal fun saveBitmapToCaptureDir(
        bmp: Bitmap,
        fileName: String,
        recycleAfter: Boolean,
    ): File? {
        if (!isValidCaptureFileName(fileName)) {
            if (initialized) addLog("warn", "拒绝非法截图文件名: $fileName")
            if (recycleAfter && !bmp.isRecycled) bmp.recycle()
            return null
        }
        var tmpRef: File? = null
        return try {
            val captureDir = File(appContext.getExternalFilesDir(null) ?: appContext.cacheDir, CAPTURE_SUBDIR)
            if (!captureDir.exists() && !captureDir.mkdirs()) return null
            val dirCanonical = captureDir.canonicalFile
            val dirPrefix =
                if (dirCanonical.path.endsWith(File.separator)) dirCanonical.path
                else dirCanonical.path + File.separator
            val targetRaw = File(dirCanonical, fileName)
            if (Files.isSymbolicLink(targetRaw.toPath())) {
                addLog("warn", "拒绝写入符号链接: ${targetRaw.path}")
                return null
            }
            val target = targetRaw.canonicalFile
            if (!target.path.startsWith(dirPrefix) ||
                target.parentFile != dirCanonical ||
                !target.name.endsWith(".png")
            ) {
                addLog("warn", "拒绝越界导出路径: ${target.path}")
                return null
            }
            val tmpRaw = File(dirCanonical, ".${fileName}.tmp")
            if (Files.isSymbolicLink(tmpRaw.toPath())) {
                addLog("warn", "拒绝写入临时符号链接: ${tmpRaw.path}")
                return null
            }
            val tmp = tmpRaw.canonicalFile
            if (!tmp.path.startsWith(dirPrefix) || tmp.parentFile != dirCanonical) {
                return null
            }
            tmpRef = tmp
            FileOutputStream(tmp).use { out ->
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
                out.flush()
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            addLog("ok", "已导出仪表帧: ${target.path}")
            target
        } catch (e: Exception) {
            addLog("warn", "导出仪表帧失败: ${e.message}")
            null
        } finally {
            tmpRef?.delete()
            if (recycleAfter && !bmp.isRecycled) bmp.recycle()
        }
    }

    private fun reportDiagnostic(level: String, text: String) {
        addLog(level, text)
        diagnostics.record(text)
        android.util.Log.i("ClusterDiagnostics", text)
    }

    private var lastSlowReportMs = -60_000L
    private var lastReceiptSummaryMs = -60_000L
    private fun recordSlowFrame(s: RenderStats, prev: RenderStats?) {
        val now = android.os.SystemClock.elapsedRealtime()
        val a = s.confirmation
        val old = prev?.confirmation
        if ((a.paced || a.sampled || (s.fixedDrawFps > 0 && s.sendFps > 0f)) && now - lastReceiptSummaryMs >= 15_000L) {
            lastReceiptSummaryMs = now
            fun Float.oneDecimal() = "%.1f".format(Locale.ROOT, this)
            val policy = when {
                a.sampled -> "抽样"
                a.paced -> "逐帧"
                else -> "无"
            }
            val summary = "投屏采样 回执=$policy 确认总数=${a.total} 确认P95=${s.delivery.ackP95Ms}ms " +
                "转向次数=${a.turnSamples} 转向P95=${a.turnP95Ms}ms 覆盖=${s.delivery.turnMissed} " +
                "关键次数=${a.criticalSamples} 关键P95=${a.criticalP95Ms}ms " +
                "在途=${a.outstanding} 等待=${a.waitingMs}ms 帧=${a.lastBytes}B " +
                "帧率上限=${s.frameLimit} 质量上限=${s.qualityLimit} 已发质量=${s.sentQuality} " +
                "Q100块=${s.protectedBlocks} CPU=${s.cpuPercent.toInt()}% " +
                "超时=${a.timeouts} 拒绝=${a.rejects} 失败=${s.delivery.sendFailures} " +
                "路径=${s.backend} 精修=${s.stillRefined} 确认P75=${s.ackP75Ms}ms 档位=${s.pacingTier} " +
                "预编=${s.preEncodedFrames} 覆写=${s.preEncodeOverwrites} " +
                "绘制=${s.drawMs.oneDecimal()}ms 转换=${s.convertMs.oneDecimal()}ms 编码=${s.encodeMs.oneDecimal()}ms " +
                "目标=${s.fixedDrawFps.takeIf { it > 0 } ?: compositor.targetFps} 固定绘制=${s.fixedDrawFps} 温控=${s.thermalLimited} " +
                "壁纸上限=${s.wallpaperLimit} 视频解码=${s.videoDecodeFps.oneDecimal()} 视频丢帧=${s.videoDrops} " +
                s.wallpaperVideo?.diagnosticSuffix().orEmpty() +
                "绘制帧率=${s.drawFps.oneDecimal()} 编码前覆盖=${s.drawDrops} 编码帧率=${s.encodeFps.oneDecimal()} " +
                "发送帧率=${s.sendFps.oneDecimal()} 写入=${s.writeMs.oneDecimal()}ms 写入P95=${s.writeP95Ms}ms " +
                "借用画面=${s.borrowedFrames} 缓冲复制=${s.canvasCopies} 复用JPEG=${s.reusedJpegs} 本地预览=${s.previewFps.oneDecimal()} " +
                "叠层重建/局部/复用=${s.overlayRebuilds}/${s.overlayPatches}/${s.overlayReuses} " +
                "叠层更新=${s.overlayUpdateMs.oneDecimal()}ms 视频轮询延后=${s.videoPollDeferrals} " +
                "最近确认=${a.latestMs}ms " +
                "解码帧率=${adapter.currentLink().decodedFps?.oneDecimal() ?: "—"} " +
                "编码模式=${adapter.currentLink().activeCodec.label} " +
                "回执频率=${s.confirmedHz.oneDecimal()}Hz GC=${s.gcCount}"
            diagnostics.record(summary)
            android.util.Log.i("ClusterDiagnostics", summary)
        }
        val alert = old != null && (a.timeouts != old.timeouts || a.rejects != old.rejects ||
            s.delivery.sendFailures != prev.delivery.sendFailures)
        if (!alert && now - lastSlowReportMs < 30_000L) return
        if (!alert && a.waitingMs < 200 && (s.confirmedHz == 0f || s.delivery.ackP95Ms < 150) &&
            s.framePeakMs < 150 && maxOf(s.navWaitMs, s.navOldestMs, s.navOverdueMs) < 200 && s.longestWriteMs < 150 &&
            s.previewPeakMs < 150 && s.windowMs < 1500 &&
            s.delivery.sendFailures <= (prev?.delivery?.sendFailures ?: 0L) &&
            s.delivery.turnMissed <= (prev?.delivery?.turnMissed ?: 0L)) return
        lastSlowReportMs = now
        reportDiagnostic("warn", "性能采样 · 帧峰值 ${prev?.framePeakMs ?: 0}→${s.framePeakMs} ms " +
            "导航队列峰值 ${s.navPeakQueued} 等待 ${maxOf(s.navWaitMs, s.navOldestMs)} ms 发送 ${s.longestWriteMs.toInt()} ms 预览 ${s.previewPeakMs} ms " +
            "GC ${s.gcCount} 堆 ${s.heapMiB} MiB 转向覆盖 ${s.delivery.turnMissed} " +
            "确认P95 ${s.delivery.ackP95Ms} ms 转向至确认 ${a.turnP95Ms} ms 等待 ${a.waitingMs} ms " +
            "帧 ${a.lastBytes} B 质量上限 ${s.qualityLimit} 超时 ${a.timeouts} 拒绝 ${a.rejects}")
    }

    fun getStatusSummary(): String {
        if (!initialized) return "initialized=false"
        val l = adapter.currentLink()
        val s = _vehicle.value
        val activeLabels = Xg10Protocol.F510S_LAMP_TABLE
            .filter { s.hasLamp(it.key) }
            .map { it.label }
        val extraKeys = s.activeLamps.filter { key -> Xg10Protocol.F510S_LAMP_TABLE.none { it.key == key } }
        val assist = s.driverAssist
        val allLampText = (activeLabels + extraKeys).joinToString(",")
        val p = _l31VisualPrefs.value
        val m = onlineMusicClient.snapshotFlow.value
        val ns = _navSnapshot.value
        val usb = usbLink.value
        val usesNav = _activeTheme.value?.let { it.usesNavigationWidgets || isNavVectorTheme(it) } == true
        return "link(10010=${l.port10010Connected},10011=${l.port10011Connected},fresh=${l.vehicleFresh}," +
            "anim=${l.animDone},allow=${l.allowDisp},disp=${l.dispMode},session=${l.sessionReady}," +
            "codec=${l.activeCodec.label},h264Cap=${l.h264Capable},h264Loaded=${l.h264Loaded}) " +
            "vehicle(gear=${s.gear},gearValid=${s.gearValid},speed=${s.speedKmh}km/h,soc=${s.soc}%," +
            "page=${s.curPage},fault=${s.faultPopupId},adas=${s.adasPopupId}) " +
            "assist(lamp=${assist?.workingIndicator},set=${assist?.setSpeedKmh},style=${assist?.setSpeedStyle}) " +
            "fps=${"%.1f".format(Locale.US, l.outputFps)} mode=${_outputMode.value.name} " +
            "safetyOverlay=${_safetyOverlay.value} previewAll=${_showAllIconsPreview.value} theme=${_activeTheme.value?.manifest?.id ?: "-"} " +
            "l31(tone=${p.colorTone.name},followDayNight=${p.followVehicleDayNight},manualDay=${p.manualDayMode},subPanel=${p.subPanelMode.name}) " +
            "music(avail=${m.bridgeAvailable},reason=${m.unavailableReason.ifBlank { "-" }},hasTrack=${m.hasTrack},state=${m.playbackState},epoch=${m.sourceEpoch},track=${m.trackRevision},seq=${m.seq}) " +
            "onlineMusic(${onlineMusicClient.status.value}) " +
            "nav(uses=$usesNav,started=$navBridgeStarted,conn=${ns.diagnostics.connectionState.name}," +
            "mode=${ns.mode.name},aidl=${ns.diagnostics.aidlPackets},bcast=${ns.diagnostics.broadcastPackets}," +
            "fullPreview=${_fullWidthNavPreview.value}) " +
            (if (::djiNavMap.isInitialized) "${djiNavMap.statusSummary()} " else "") +
            "usb(iface=${usb.interfaceName ?: "-"},mbps=${usb.mbps ?: "-"},slow=${usb.slow}) " +
            "whitelist=${_whitelistEnabled.value} " +
            "lamps(${activeLabels.size + extraKeys.size})=[$allLampText]"
    }

    fun setWhitelistEnabled(enabled: Boolean) {
        _whitelistEnabled.value = enabled
    }

    // ==================== AIDL 开放总线 ====================

    fun registerDataSubscriber(pkg: String, topicMask: Int, maxHz: Int, cb: IClusterDataCallback): Boolean {
        if (_whitelistEnabled.value && pkg !in _allowedPackages.value) {
            addLog("warn", "拒绝未授权包订阅数据通道: $pkg")
            return false
        }
        unregisterDataSubscriber(cb)
        val info = DataSubscriberInfo(pkg, topicMask, maxHz.coerceIn(1, 20), cb, clientPool, ::removeSubscriber)
        subscribers.add(info)
        try {
            cb.asBinder().linkToDeath(info.death, 0)
        } catch (_: android.os.RemoteException) {
            removeSubscriber(info)
            return false
        }
        syncSubscriberNames()
        addLog("ok", "开放数据订阅成功: $pkg (mask=0x${topicMask.toString(16)}, ${info.maxHz}Hz)")
        info.writer.post {
            val snapshot = _vehicle.value
            info.filter.accepts(snapshot,SystemClock.elapsedRealtime())
            cb.onVehicleStateJson(snapshot.toJson().toString())
            val l = _link.value
            cb.onConnectionChanged(l.port10010Connected, l.vehicleFresh, l.deviceInfo.modelId)
        }
        return true
    }

    private fun removeSubscriber(info: DataSubscriberInfo) {
        if (!subscribers.remove(info)) return
        info.writer.close()
        runCatching { info.callback.asBinder().unlinkToDeath(info.death, 0) }
        syncSubscriberNames()
    }

    fun unregisterDataSubscriber(cb: IClusterDataCallback) {
        val binder = cb.asBinder()
        for (sub in subscribers) if (sub.callback.asBinder() == binder) removeSubscriber(sub)
    }

    fun openExternalSurface(
        spec: LayerSpec,
        owner: IBinder? = null,
        channel: VideoChannel = VideoChannel.NORMAL,
    ): Surface? {
        val uid = Binder.getCallingUid()
        val whitelist = _whitelistEnabled.value
        if (whitelist && spec.clientPackage !in _allowedPackages.value) {
            addLog("warn", "拒绝未授权包注入视频层: ${spec.clientPackage}")
            return null
        }
        if (channel == VideoChannel.TOP && owner == null) return null
        if (whitelist || channel == VideoChannel.TOP) {
            if (spec.clientPackage.isBlank()) return null
            try {
                @Suppress("DEPRECATION")
                appContext.getSystemService(AppOpsManager::class.java).checkPackage(uid, spec.clientPackage)
            } catch (_: SecurityException) {
                addLog("warn", "拒绝视频层，调用方与包名不匹配: ${spec.clientPackage}")
                return null
            }
        }
        return videoManager.openSurfaceLayer(spec, _activeTheme.value, owner, channel, uid)
    }

    fun updateExternalLayer(spec: LayerSpec, callerUid: Int? = null): Boolean =
        videoManager.updateLayer(spec, _activeTheme.value, callerUid)

    fun closeExternalLayer(layerId: String, callerUid: Int? = null) {
        videoManager.closeLayer(layerId, callerUid)
    }

    private fun syncSubscriberNames() {
        _subscriberNames.value = subscribers.map { "${it.clientPackage} (${it.maxHz}Hz)" }
    }

    private fun publishSnapshot(state: StandardVehicleState) {
        if (telemetryWs.clientCount() != 0 || subscribers.isNotEmpty()) {
            val snapshot = VehicleSnapshot(state)
            telemetryWs.broadcastState(snapshot)
            for (sub in subscribers) sub.writer.post(snapshot = true) {
                if (sub.filter.accepts(state, SystemClock.elapsedRealtime()))
                    sub.callback.onVehicleStateJson(snapshot.json)
            }
        }
    }

    private fun broadcastVehicleChanges(state: StandardVehicleState) {
        // 低频标准广播：主题变化 / 故障灯位变化
        if (lastThemeDark != null && lastThemeDark != state.themeDark) {
            appContext.sendBroadcast(Intent(ClusterHubConstants.BROADCAST_THEME_CHANGED).apply {
                putExtra(ClusterHubConstants.EXTRA_THEME_DARK, state.themeDark)
            })
        }
        lastThemeDark = state.themeDark

        val lw = state.lampWord1 to state.lampWord2
        if (lw != lastLampWords) {
            lastLampWords = lw
            appContext.sendBroadcast(Intent(ClusterHubConstants.BROADCAST_FAULT_ALERT).apply {
                putExtra(ClusterHubConstants.EXTRA_LAMP_W1, state.lampWord1)
                putExtra(ClusterHubConstants.EXTRA_LAMP_W2, state.lampWord2)
            })
        }
    }

    private fun dispatchPageKeyToOpenBus(prevPage: Int, newPage: Int, direction: Int) {
        telemetryWs.broadcastPageKey(prevPage, newPage, direction)
        for (sub in subscribers) {
            if ((sub.topicMask and ClusterTopics.CLUSTER_EVENTS) == 0) continue
            sub.writer.post { sub.callback.onPageKeyEvent(prevPage, newPage, direction) }
        }
        appContext.sendBroadcast(Intent(ClusterHubConstants.BROADCAST_PAGE_KEY).apply {
            putExtra(ClusterHubConstants.EXTRA_PREV_PAGE, prevPage)
            putExtra(ClusterHubConstants.EXTRA_NEW_PAGE, newPage)
            putExtra(ClusterHubConstants.EXTRA_DIRECTION, direction)
        })
    }

    private fun notifySubscribersConn(snap: ClusterLinkSnapshot) {
        for (sub in subscribers) {
            sub.writer.post {
                sub.filter.reset()
                sub.callback.onConnectionChanged(snap.port10010Connected, snap.vehicleFresh, snap.deviceInfo.modelId)
            }
        }
    }

    fun addLog(level: String, msg: String) = synchronized(timeFmt) {
        val entry = LogEntry(timeFmt.format(Date()), level, msg)
        val cur = _logs.value
        val next = if (cur.size >= 150) cur.drop(cur.size - 149) + entry else cur + entry
        _logs.value = next
    }
}
