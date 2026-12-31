package org.wulingcluster.hub.nav

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import androidx.core.content.ContextCompat
import org.wulingcluster.sdk.ClusterNavDataSource
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.sdk.NavMode
import kotlin.random.Random

/**
 * 高德车机版协议版本选项（同时兼容 9.1 与 9.5 双通道）：
 * - AUTO：按车机已安装的 `com.autonavi.amapauto` 版本自动选择（如 `9.1.0.600087` → `9.1.0`）；
 * - V9_1 / V9_5：手动锁定查询报文中的 `versionName`。
 */
enum class AmapProtocolVersion(val id: String, val label: String) {
    AUTO("auto", "自动识别"),
    V9_1("9.1", "高德 9.1"),
    V9_5("9.5", "高德 9.5");

    companion object {
        fun fromId(id: String?): AmapProtocolVersion =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: AUTO

        internal fun resolveQueryVersionName(
            mode: AmapProtocolVersion,
            installedVersion: String?,
        ): String = when (mode) {
            V9_1 -> "9.1.0"
            V9_5 -> "9.5.0"
            AUTO -> {
                val v = installedVersion?.trim().orEmpty()
                when {
                    v.startsWith("9.1") -> "9.1.0"
                    v.startsWith("9.5") -> "9.5.0"
                    else -> {
                        val m = Regex("""^(\d+)\.(\d+)""").find(v)
                        if (m != null) "${m.groupValues[1]}.${m.groupValues[2]}.0" else "9.5.0"
                    }
                }
            }
        }
    }
}

/**
 * 高德车机版 9.1 / 9.5 双通道接入客户端（AIDL JsonProtocolService + 标准广播）：
 * - 独立 `lf_amap_nav_io` 线程执行 bindService/transact/unlinkToDeath；
 * - 独立 `lf_amap_nav_reducer` 线程单写运行 AmapNavStateReducer 与定时过期调度；
 * - connectionEpoch 隔离旧回调并对死亡/断连去重，重连指数退避 1/2/4/8/16/30s ±15% 抖动；
 * - 每个连接代次注册成功后最多自动发 1 轮轻查询（30436 + 30407 + 30005）。
 */
class AmapNavBridgeClient(
    context: Context,
    private val onSnapshotChanged: (ClusterNavSnapshot) -> Unit,
    private val onLog: (level: String, message: String) -> Unit = { _, _ -> },
    initialProtocolVersion: AmapProtocolVersion = AmapProtocolVersion.AUTO,
    private val onDeadlineRenewed: (ClusterNavSnapshot) -> Unit = {},
) : ClusterNavDataSource {

    private val appContext = context.applicationContext
    private val author = appContext.packageName
    private val connLock = Any()

    @Volatile private var protocolVersionMode: AmapProtocolVersion = initialProtocolVersion
    @Volatile private var installedAmapVersion: String? = detectInstalledVersion()
    @Volatile private var vehicleStopped = false

    @Volatile private var pump: NavReducerPump? = null
    internal val timings = NavTiming()

    @Volatile private var started = false
    @Volatile private var cachedSnapshot: ClusterNavSnapshot = ClusterNavSnapshot.EMPTY
    @Volatile private var lastManualSyncElapsedMs = 0L

    private var ioThread: HandlerThread? = null
    @Volatile private var ioHandler: Handler? = null
    private var reducerThread: HandlerThread? = null
    @Volatile private var reducerHandler: Handler? = null

    private var connectionEpoch = 0L
    private var lastAutoQueriedEpoch = -1L
    private var backoffIndex = 0
    private var activeBinder: IBinder? = null
    private var activeCallbackBinder: IBinder? = null
    private var activeDeathRecipient: IBinder.DeathRecipient? = null
    private var activeServiceConn: ServiceConnection? = null
    private var broadcastReceiver: BroadcastReceiver? = null
    private var receiverRegistered = false
    private var oem: OemNavigationConnector? = null
    private var navMapTracker: NoHookNavMapTracker? = null
    @Volatile private var navMapEnabled = false
    @Volatile private var lastLiveGuideElapsedMs = 0L
    @Volatile private var lastLiveCameraElapsedMs = 0L

    private val reconnectRunnable = Runnable {
        if (!started) return@Runnable
        attemptBindOnIo()
    }

    override fun snapshot(): ClusterNavSnapshot = cachedSnapshot

    fun detectedVersionName(): String? = installedAmapVersion

    internal fun setVehicleStopped(stopped: Boolean) {
        if (vehicleStopped == stopped) return
        vehicleStopped = stopped
        val at = SystemClock.elapsedRealtime()
        pump?.connection { it.setVehicleStopped(stopped, at) }
    }

    fun activeQueryVersionName(): String =
        AmapProtocolVersion.resolveQueryVersionName(protocolVersionMode, installedAmapVersion)

    fun setProtocolVersionMode(mode: AmapProtocolVersion) {
        protocolVersionMode = mode
        installedAmapVersion = detectInstalledVersion()
        val active = activeQueryVersionName()
        onLog(
            "info",
            "高德协议版本已切换为：${mode.label}（本机版本=${installedAmapVersion ?: "未检测到"}，查询 versionName=$active）",
        )
        lastManualSyncElapsedMs = 0L
        requestInitialSync()
    }

    // 仅官方版需要探测安装状态和版本。标准广播与发送方的包名、车型无关。
    @Suppress("DEPRECATION")
    private fun detectInstalledVersion(): String? = runCatching {
        val info = appContext.packageManager.getPackageInfo(AMAP_PACKAGE, 0)
        if (info.applicationInfo?.enabled == false) null else info.versionName.orEmpty()
    }.getOrNull()

    /** 按当前激活主题是否包含 `NAV_MAP` 动态启停定位采集与路线轮询，其他主题零定位开销。 */
    fun setNavMapEnabled(enabled: Boolean) {
        val io: Handler?
        val session: NavReducerPump?
        val oldTracker: NoHookNavMapTracker?
        synchronized(connLock) {
            if (navMapEnabled == enabled) return
            navMapEnabled = enabled
            io = ioHandler
            session = pump
            oldTracker = if (!enabled) navMapTracker.also { navMapTracker = null } else null
        }
        oldTracker?.stop()
        if (enabled && io != null && session != null) {
            io.post {
                if (synchronized(connLock) { started && navMapEnabled && pump === session && navMapTracker == null }) {
                    startNavMapTrackerOnIo(session, io)
                }
            }
        }
    }

    /** 定位权限运行时授权成功后补开 `NAV_MAP` 监听。 */
    fun onLocationPermissionGranted() {
        synchronized(connLock) { navMapTracker }?.onPermissionGranted()
    }

    fun start() {
        val io: Handler
        val red: Handler
        synchronized(connLock) {
            if (started) return
            started = true
            backoffIndex = 0
            lastAutoQueriedEpoch = -1L

            val newIoThread = HandlerThread("lf_amap_nav_io").apply { start() }
            val newReducerThread = HandlerThread("lf_amap_nav_reducer").apply { start() }
            ioThread = newIoThread
            reducerThread = newReducerThread
            io = Handler(newIoThread.looper)
            red = Handler(newReducerThread.looper)
            ioHandler = io
            reducerHandler = red
            pump = NavReducerPump(
                timings, SystemClock::elapsedRealtime,
                post = { red.post(it) },
                schedule = { task, delay -> red.postDelayed(task, delay) },
                cancel = { red.removeCallbacks(it) },
            ) { snapshot, changed ->
                synchronized(connLock) {
                    if (started && reducerHandler === red) {
                        val previous = cachedSnapshot
                        cachedSnapshot = snapshot
                        if (previous.mode != snapshot.mode) {
                            val navigating = snapshot.mode == NavMode.NAVIGATING
                            if (!navigating) {
                                lastLiveGuideElapsedMs = 0L
                                lastLiveCameraElapsedMs = 0L
                            }
                            navMapTracker?.setNavigating(navigating)
                        }
                        if (changed) {
                            onSnapshotChanged(snapshot)
                        } else if ((snapshot.diagnostics.connectionState == NavConnectionState.READY &&
                                !snapshot.diagnostics.aidlBound &&
                                previous.diagnostics.broadcastPackets != snapshot.diagnostics.broadcastPackets) ||
                            (snapshot.guide != null &&
                                previous.guide?.expiresAtElapsedMs != snapshot.guide?.expiresAtElapsedMs) ||
                            previous.trafficLight?.anchorElapsedMs != snapshot.trafficLight?.anchorElapsedMs ||
                            previous.lanes?.expiresAtElapsedMs != snapshot.lanes?.expiresAtElapsedMs
                        ) {
                            // 相同内容只续期，车况页同步时间戳，不额外唤醒仪表合成线程。
                            onDeadlineRenewed(snapshot)
                        }
                    }
                }
            }
            pump?.connection { reducer ->
                reducer.setVehicleStopped(vehicleStopped, SystemClock.elapsedRealtime())
                reducer.updateConnectionState(NavConnectionState.STOPPED, aidlBound = false, lastError = "")
                true
            }
        }

        io.post {
            val session = synchronized(connLock) { if (io === ioHandler && navMapEnabled) pump else null }
            if (session != null) startNavMapTrackerOnIo(session, io)
            attemptBindOnIo()
            synchronized(connLock) {
                if (started && ioHandler === io && oem == null) {
                    pump?.let { oem = OemNavigationConnector(appContext, it, onLog).also { client -> client.start() } }
                }
            }
        }
        onLog("info", "高德导航客户端已启动（官方版查询模式=${protocolVersionMode.label}）")
    }

    fun stop() {
        val oldIoHandler: Handler?
        val oldIoThread: HandlerThread?
        val oldReducerHandler: Handler?
        val oldReducerThread: HandlerThread?
        val oldBinder: IBinder?
        val oldCb: IBinder?
        val oldDeath: IBinder.DeathRecipient?
        val oldConn: ServiceConnection?
        val oldReceiver: BroadcastReceiver?
        val wasRegistered: Boolean
        val oldNavMapTracker: NoHookNavMapTracker?

        synchronized(connLock) {
            if (!started) return
            started = false
            connectionEpoch++
            oldIoHandler = ioHandler
            oldIoThread = ioThread
            oldReducerHandler = reducerHandler
            oldReducerThread = reducerThread
            oldBinder = activeBinder
            oldCb = activeCallbackBinder
            oldDeath = activeDeathRecipient
            oldConn = activeServiceConn
            oldReceiver = broadcastReceiver
            wasRegistered = receiverRegistered
            oldNavMapTracker = navMapTracker

            ioHandler = null
            ioThread = null
            reducerHandler = null
            reducerThread = null
            oem?.stop()
            oem = null
            pump?.close()
            pump = null
            activeBinder = null
            activeCallbackBinder = null
            activeDeathRecipient = null
            activeServiceConn = null
            broadcastReceiver = null
            receiverRegistered = false
            navMapTracker = null
            lastLiveGuideElapsedMs = 0L
            lastLiveCameraElapsedMs = 0L
            cachedSnapshot = ClusterNavSnapshot.EMPTY
            onSnapshotChanged(cachedSnapshot)
        }
        oldNavMapTracker?.stop()

        oldIoHandler?.removeCallbacksAndMessages(null)
        oldReducerHandler?.removeCallbacksAndMessages(null)

        if (oldIoHandler != null) {
            oldIoHandler.post {
                if (wasRegistered && oldReceiver != null) {
                    runCatching { appContext.unregisterReceiver(oldReceiver) }
                }
                cleanupRemoteOnIo(oldBinder, oldCb, oldDeath, oldConn)
            }
        } else {
            if (wasRegistered && oldReceiver != null) {
                runCatching { appContext.unregisterReceiver(oldReceiver) }
            }
        }
        oldIoThread?.quitSafely()

        oldReducerThread?.quitSafely()
        onLog("info", "高德导航客户端已停止")
    }

    /** 主动触发一次轻查询；若未处于 READY 则立即复位退避并尝试重连。 */
    fun requestInitialSync() {
        val io: Handler
        val epoch: Long
        val binder: IBinder?
        synchronized(connLock) {
            if (!started) return
            io = ioHandler ?: return
            epoch = connectionEpoch
            binder = activeBinder
            oem?.refresh()
        }
        io.post {
            if (!isEpochActive(epoch)) return@post
            if (binder == null) {
                synchronized(connLock) { backoffIndex = 0 }
                io.removeCallbacks(reconnectRunnable)
                attemptBindOnIo()
                return@post
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastManualSyncElapsedMs < MANUAL_SYNC_COOLDOWN_MS) return@post
            lastManualSyncElapsedMs = now
            sendInitialQueriesOnIo(binder, epoch)
        }
    }

    private fun registerBroadcastReceiverOnIo(session: NavReducerPump) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (pump !== session || intent?.action != AmapNavProtocolParser.ACTION_AMAP_BROADCAST) return
                val reader = extractSafeExtras(intent) ?: return
                session.event {
                    AmapNavProtocolParser.parseBroadcast(reader, NavChannelSource.BROADCAST)
                        .also { recordLiveEvent(it) }
                }
            }
        }
        val filter = IntentFilter(AmapNavProtocolParser.ACTION_AMAP_BROADCAST)
        val ok = runCatching {
            // 高德车机版通过跨应用广播提供导航组件数据。仅接收限定类型和大小的数据。
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            true
        }.getOrElse { e ->
            onLog("warn", "注册高德标准广播失败: ${e.message}")
            false
        }
        if (ok) {
            synchronized(connLock) {
                if (pump === session) {
                    broadcastReceiver = receiver
                    receiverRegistered = true
                } else {
                    runCatching { appContext.unregisterReceiver(receiver) }
                }
            }
        }
    }

    /** 低可信广播安全拷贝：隔离恶意 Parcelable 异常并限制键值数量与大小。 */
    @Suppress("DEPRECATION")
    private fun extractSafeExtras(intent: Intent): MapNavExtraReader? {
        val extras = runCatching { intent.extras }.getOrNull() ?: return null
        val keys = runCatching { extras.keySet() }.getOrNull() ?: return null
        val map = HashMap<String, Any?>(keys.size.coerceAtMost(MAX_BROADCAST_KEYS))
        var count = 0
        for (key in keys) {
            if (count >= MAX_BROADCAST_KEYS) break
            if (key.isNullOrEmpty()) continue
            val value = try {
                extras.get(key)
            } catch (_: RuntimeException) {
                continue
            }
            when (value) {
                is String -> if (value.length <= MAX_BROADCAST_STR_LEN) map[key] = value
                is Int, is Long, is Short, is Byte, is Double, is Float, is Boolean -> map[key] = value
                is IntArray, is LongArray, is ArrayList<*> ->
                    AmapNavProtocolParser.copyCameraSubTypeExtra(key, value)?.let { map[key] = it }
                else -> Unit
            }
            count++
        }
        return if (map.isEmpty()) null else MapNavExtraReader(map)
    }

    private fun recordLiveEvent(ev: ParsedNavEvent?) {
        if (ev == null) return
        val now = SystemClock.elapsedRealtime()
        if (ev is ParsedNavEvent.GuideUpdate && ev.isNavigationPacket &&
            ev.protocolId != NoHookNavMapTracker.PROTO_NOHOOK_ROUTE_GUIDE &&
            (ev.hasTurnFields || ev.hasNextRoad || ev.hasSegmentDistance || ev.guide.routeRemainDis > 0)
        ) {
            lastLiveGuideElapsedMs = now
        } else if (ev is ParsedNavEvent.CameraUpdate &&
            ev.protocolId != NoHookNavMapTracker.PROTO_NOHOOK_ROUTE_CAMERA
        ) {
            lastLiveCameraElapsedMs = now
        }
    }

    private fun startNavMapTrackerOnIo(session: NavReducerPump, io: Handler) {
        val tracker = NoHookNavMapTracker(
            context = appContext,
            ioHandler = io,
            onChanged = {
                synchronized(connLock) {
                    if (started && pump === session) {
                        onSnapshotChanged(cachedSnapshot)
                    }
                }
            },
            onLog = onLog,
            hasLiveGuide = {
                NoHookNavMapFallbackLogic.isLiveSourceFresh(
                    lastLiveGuideElapsedMs,
                    SystemClock.elapsedRealtime(),
                    LIVE_SOURCE_HOLD_MS,
                )
            },
            hasLiveCamera = {
                NoHookNavMapFallbackLogic.isLiveSourceFresh(
                    lastLiveCameraElapsedMs,
                    SystemClock.elapsedRealtime(),
                    LIVE_SOURCE_HOLD_MS,
                )
            },
            onNavEvent = { ev ->
                if (pump === session) {
                    session.event { ev }
                }
            },
        )
        synchronized(connLock) {
            if (pump !== session) return
            navMapTracker = tracker
        }
        tracker.setNavigating(cachedSnapshot.mode == NavMode.NAVIGATING)
        tracker.start()
    }

    private fun attemptBindOnIo() {
        val register = synchronized(connLock) {
            if (!started || Thread.currentThread() !== ioThread) return
            if (!receiverRegistered) pump else null
        }
        // 先监听，再决定是否绑定官方服务。注册失败时随重试或手动刷新重新注册。
        if (register != null) registerBroadcastReceiverOnIo(register)
        val official = detectInstalledVersion()
        val epoch: Long
        synchronized(connLock) {
            if (!started || Thread.currentThread() !== ioThread) return
            installedAmapVersion = official
            epoch = ++connectionEpoch
            if (official == null) {
                // READY 仅表示监听已就绪。后装官方版由低频复查自动接入。
                postConnectionState(
                    epoch,
                    if (receiverRegistered) NavConnectionState.READY else NavConnectionState.BACKOFF,
                    aidlBound = false,
                    lastError = if (receiverRegistered) "" else "broadcast_registration_failed",
                )
                ioHandler?.removeCallbacks(reconnectRunnable)
                ioHandler?.postDelayed(reconnectRunnable, BACKOFF_MS.last())
                return
            }
        }
        postConnectionState(epoch, NavConnectionState.BINDING, aidlBound = false, lastError = "")

        val conn = createServiceConnection(epoch)
        val intent = Intent(AMAP_ACTION).apply {
            component = ComponentName(AMAP_PACKAGE, AMAP_SERVICE_CLASS)
            setPackage(AMAP_PACKAGE)
        }

        val bound = try {
            appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        } catch (se: SecurityException) {
            handleDisconnect(epoch, "security_exception:${se.message.orEmpty()}", scheduleReconnect = true)
            return
        } catch (e: Exception) {
            handleDisconnect(epoch, "bind_exception:${e.message.orEmpty()}", scheduleReconnect = true)
            return
        }

        if (!bound) {
            runCatching { appContext.unbindService(conn) }
            handleDisconnect(epoch, "bind_returned_false", scheduleReconnect = true)
            return
        }

        synchronized(connLock) {
            if (started && epoch == connectionEpoch) {
                activeServiceConn = conn
            } else {
                runCatching { appContext.unbindService(conn) }
            }
        }
    }

    private fun createServiceConnection(epoch: Long): ServiceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) {
                    runCatching { appContext.unbindService(this) }
                    handleDisconnect(epoch, "null_binder", scheduleReconnect = true)
                    return
                }
                val io = synchronized(connLock) {
                    if (!started || epoch != connectionEpoch) {
                        runCatching { appContext.unbindService(this) }
                        return
                    }
                    ioHandler
                } ?: return

                val deathRecipient = IBinder.DeathRecipient {
                    handleDisconnect(epoch, "binder_died", scheduleReconnect = true)
                }
                val linked = runCatching {
                    service.linkToDeath(deathRecipient, 0)
                    true
                }.getOrDefault(false)
                if (!linked) {
                    runCatching { appContext.unbindService(this) }
                    handleDisconnect(epoch, "link_to_death_failed", scheduleReconnect = true)
                    return
                }

                val callbackBinder = createReceiveBinder(epoch)
                synchronized(connLock) {
                    if (!started || epoch != connectionEpoch) {
                        runCatching { service.unlinkToDeath(deathRecipient, 0) }
                        runCatching { appContext.unbindService(this) }
                        return
                    }
                    activeBinder = service
                    activeCallbackBinder = callbackBinder
                    activeDeathRecipient = deathRecipient
                    activeServiceConn = this
                }

                io.post { registerAndSyncOnIo(epoch, service, callbackBinder) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                handleDisconnect(epoch, "service_disconnected", scheduleReconnect = true)
            }

            override fun onBindingDied(name: ComponentName?) {
                handleDisconnect(epoch, "binding_died", scheduleReconnect = true)
            }
        }

    private fun createReceiveBinder(epoch: Long): Binder = object : Binder() {
        override fun getInterfaceDescriptor(): String = RECEIVER_DESCRIPTOR

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
            when (code) {
                INTERFACE_TRANSACTION -> {
                    reply?.writeString(RECEIVER_DESCRIPTOR)
                    true
                }
                TX_ON_ASYNC -> {
                    data.enforceInterface(RECEIVER_DESCRIPTOR)
                    val json = data.readString()
                    dispatchAidlJson(epoch, json)
                    reply?.writeNoException()
                    true
                }
                TX_ON_SYNC -> {
                    data.enforceInterface(RECEIVER_DESCRIPTOR)
                    val json = data.readString()
                    dispatchAidlJson(epoch, json)
                    reply?.writeNoException()
                    reply?.writeString("")
                    true
                }
                else -> super.onTransact(code, data, reply, flags)
            }
    }

    private fun dispatchAidlJson(epoch: Long, json: String?) {
        if (json.isNullOrBlank() || json.length > AmapNavProtocolParser.MAX_JSON_LENGTH) return
        if (!isEpochActive(epoch)) return
        pump?.event {
            if (!isEpochActive(epoch)) return@event null
            val event = AmapNavProtocolParser.parseAidlJson(json, NavChannelSource.AIDL)
            event.takeIf { isEpochActive(epoch) }?.also { recordLiveEvent(it) }
        }
    }

    private fun registerAndSyncOnIo(epoch: Long, binder: IBinder, callbackBinder: IBinder) {
        if (!isEpochActive(epoch)) return
        postConnectionState(epoch, NavConnectionState.REGISTERING, aidlBound = true, lastError = "")

        val registered = try {
            transactRegister(binder, author, callbackBinder)
            true
        } catch (e: RemoteException) {
            handleDisconnect(epoch, "register_remote_error:${e.javaClass.simpleName}", scheduleReconnect = true)
            false
        } catch (e: SecurityException) {
            handleDisconnect(epoch, "register_security_error", scheduleReconnect = true)
            false
        } catch (e: Exception) {
            handleDisconnect(epoch, "register_error:${e.javaClass.simpleName}", scheduleReconnect = true)
            false
        }
        if (!registered || !isEpochActive(epoch)) return

        val shouldAutoQuery: Boolean
        synchronized(connLock) {
            if (!started || epoch != connectionEpoch) return
            backoffIndex = 0
            shouldAutoQuery = lastAutoQueriedEpoch != epoch
            if (shouldAutoQuery) {
                lastAutoQueriedEpoch = epoch
            }
        }

        postConnectionState(epoch, NavConnectionState.READY, aidlBound = true, lastError = "", bumpSourceEpoch = true)
        onLog("ok", "高德 JsonProtocolService 注册成功 (epoch=$epoch, query=${activeQueryVersionName()})")

        if (shouldAutoQuery) {
            sendInitialQueriesOnIo(binder, epoch)
        }
    }

    private fun sendInitialQueriesOnIo(binder: IBinder, epoch: Long) {
        if (!isEpochActive(epoch)) return
        val payloads = listOf(
            buildQueryJson(AmapNavProtocolParser.PROTO_OPEN_TMC, "nav_open_tmc", needResponse = false, dataJson = """{"enable":1,"tmcEnabled":1,"needTmcInfo":true}"""),
            buildQueryJson(AmapNavProtocolParser.PROTO_GUIDE, "nav_init_guide", needResponse = true, dataJson = "{}"),
            buildQueryJson(AmapNavProtocolParser.PROTO_ROUTE_OVERVIEW, "nav_init_route", needResponse = true, dataJson = "{}"),
        )
        for (payload in payloads) {
            if (!isEpochActive(epoch)) return
            try {
                transactSendRequest(binder, author, payload)
            } catch (e: RemoteException) {
                handleDisconnect(epoch, "query_remote_error:${e.javaClass.simpleName}", scheduleReconnect = true)
                return
            } catch (e: Exception) {
                onLog("warn", "高德轻查询异常: ${e.message}")
            }
        }
    }

    private fun buildQueryJson(
        protocolId: Int,
        requestCode: String,
        needResponse: Boolean,
        dataJson: String,
    ): String =
        """{"protocolId":$protocolId,"versionName":"${activeQueryVersionName()}","requestCode":"$requestCode","clientPackageName":"$author","needResponse":$needResponse,"data":$dataJson}"""

    private fun transactSendRequest(binder: IBinder, author: String, json: String) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(SERVER_DESCRIPTOR)
            data.writeString(author)
            data.writeString(json)
            binder.transact(TX_SEND_REQUEST, data, reply, 0)
            reply.readException()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun transactRegister(binder: IBinder, author: String, callback: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(SERVER_DESCRIPTOR)
            data.writeString(author)
            data.writeStrongBinder(callback)
            binder.transact(TX_REGISTER, data, reply, 0)
            reply.readException()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun transactUnregister(binder: IBinder, author: String, callback: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(SERVER_DESCRIPTOR)
            data.writeString(author)
            data.writeStrongBinder(callback)
            binder.transact(TX_UNREGISTER, data, reply, 0)
            reply.readException()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun handleDisconnect(epoch: Long, reason: String, scheduleReconnect: Boolean) {
        val oldBinder: IBinder?
        val oldCb: IBinder?
        val oldDeath: IBinder.DeathRecipient?
        val oldConn: ServiceConnection?
        val io: Handler?
        val delayMs: Long?

        synchronized(connLock) {
            // 同一代次死亡/断连去重，避免重复清理与双倍退避
            if (!started || epoch != connectionEpoch) return
            connectionEpoch++
            oldBinder = activeBinder
            oldCb = activeCallbackBinder
            oldDeath = activeDeathRecipient
            oldConn = activeServiceConn
            activeBinder = null
            activeCallbackBinder = null
            activeDeathRecipient = null
            activeServiceConn = null
            io = ioHandler

            delayMs = if (scheduleReconnect) {
                val idx = backoffIndex.coerceIn(0, BACKOFF_MS.lastIndex)
                val base = BACKOFF_MS[idx]
                if (backoffIndex < BACKOFF_MS.lastIndex) backoffIndex++
                val jitter = 0.85 + Random.nextDouble() * 0.30
                (base * jitter).toLong().coerceAtLeast(500L)
            } else {
                null
            }
        }

        if (io != null) {
            io.post { cleanupRemoteOnIo(oldBinder, oldCb, oldDeath, oldConn) }
        }
        postConnectionState(
            epoch + 1L,
            if (scheduleReconnect) NavConnectionState.BACKOFF else NavConnectionState.STOPPED,
            aidlBound = false,
            lastError = reason,
        )
        if (delayMs != null && io != null && started) {
            io.removeCallbacks(reconnectRunnable)
            io.postDelayed(reconnectRunnable, delayMs)
            onLog("info", "高德 AIDL 已断开 ($reason)，将在 ${delayMs}ms 后重连")
        }
    }

    private fun cleanupRemoteOnIo(
        binder: IBinder?,
        callback: IBinder?,
        deathRecipient: IBinder.DeathRecipient?,
        conn: ServiceConnection?,
    ) {
        if (binder != null && callback != null) {
            runCatching { transactUnregister(binder, author, callback) }
        }
        if (binder != null && deathRecipient != null) {
            runCatching { binder.unlinkToDeath(deathRecipient, 0) }
        }
        if (conn != null) {
            runCatching { appContext.unbindService(conn) }
        }
    }

    private fun postConnectionState(
        epoch: Long,
        state: NavConnectionState,
        aidlBound: Boolean,
        lastError: String,
        bumpSourceEpoch: Boolean = false,
    ) {
        val atMs = SystemClock.elapsedRealtime()
        pump?.connection { reducer ->
            if (!isEpochActive(epoch)) return@connection false
            val prevConn = reducer.currentSnapshot().diagnostics
            reducer.updateConnectionState(
                state = state,
                aidlBound = aidlBound,
                lastError = lastError,
                bumpSourceEpoch = bumpSourceEpoch,
                nowElapsedMs = atMs,
            )
            prevConn.connectionState != state || prevConn.aidlBound != aidlBound || bumpSourceEpoch
        }
    }

    private fun isEpochActive(epoch: Long): Boolean = synchronized(connLock) {
        started && epoch == connectionEpoch
    }

    companion object {
        private const val AMAP_PACKAGE = "com.autonavi.amapauto"
        private const val AMAP_SERVICE_CLASS = "com.autonavi.amapauto.protocol.service.JsonProtocolService"
        private const val AMAP_ACTION = "com.autonavi.amapauto.aidl.json_protocol_service"

        private const val SERVER_DESCRIPTOR = "com.autonavi.amapauto.aidl.IJsonProtocolInterface"
        private const val TX_SEND_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 0
        private const val TX_REGISTER = IBinder.FIRST_CALL_TRANSACTION + 1
        private const val TX_UNREGISTER = IBinder.FIRST_CALL_TRANSACTION + 2

        private const val RECEIVER_DESCRIPTOR = "com.autonavi.amapauto.aidl.IJsonProtocolReceiveInterface"
        private const val TX_ON_ASYNC = IBinder.FIRST_CALL_TRANSACTION + 0
        private const val TX_ON_SYNC = IBinder.FIRST_CALL_TRANSACTION + 1

        private val BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
        private const val MANUAL_SYNC_COOLDOWN_MS = 1_000L
        private const val MAX_BROADCAST_KEYS = 64
        private const val MAX_BROADCAST_STR_LEN = 64 * 1024
        private const val LIVE_SOURCE_HOLD_MS = 8_000L
    }
}
