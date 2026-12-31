package org.wulingcluster.hub.nav

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import java.util.Calendar
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavGuideData
import org.wulingcluster.sdk.NavLaneData
import org.wulingcluster.sdk.NavLaneItem
import org.wulingcluster.sdk.NavTmcData
import org.wulingcluster.sdk.NavTmcItem

/**
 * 零 Hook 直连原厂 `com.sgmw.psmap/com.sgmw.navigation.NavigationAidlService`（仅导航态有数据）。
 * 协议描述符与事务号严格依据 `decompiled/psmap/sources/com/sgmw/navigation/` 源码：
 * - 完整 TMC 光柱图分段 (`createTmcBar`) → [ParsedNavEvent.TmcUpdate] (`NAV_TRAFFIC`)
 * - 高速服务区 (`NavigationServiceAreaCallback`) → [NavGuideData.sapaName] / `sapaDist` (`NAV_SERVICE`)
 * - 高速出口名/方向 (`NavigationExportCallback` / `NaviWidgetInfoCallback`) → `exitNameInfo` / `exitDirectionInfo` (`NAV_TURN`)
 * - TBT / 车道线 (`onNotifyTbtInfo` / `showLaneInfo`) → [ParsedNavEvent.GuideUpdate] / [ParsedNavEvent.LanesUpdate]
 */
internal class PsmapAidlClient(
    private val context: Context,
    private val onEvent: (ParsedNavEvent) -> Unit,
    private val onGuidingChanged: (Boolean) -> Unit = {},
    private val onLog: (level: String, message: String) -> Unit = { _, _ -> },
) {
    @Volatile private var started = false
    @Volatile private var bound = false
    @Volatile private var remoteBinder: IBinder? = null
    @Volatile private var guiding = false
    val isGuiding: Boolean get() = guiding
    @Volatile private var routeTotalLen = 0

    // 合并缓存，避免单独的服务区/出口回调冲掉 TBT 字段
    private val guideLock = Any()
    private var cachedGuide = NavGuideData(source = NavChannelSource.AIDL)
    @Volatile private var lastGuideEmitMs: Long = 0L
    @Volatile private var cachedTmc: NavTmcData? = null
    @Volatile private var lastTmcEmitMs: Long = 0L
    @Volatile private var loggedFirstTmc: Boolean = false

    private val infoCb = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(DESC_INFO_CB)
                return true
            }
            when (code) {
                1 -> { // onNotifyServiceNavigationInfo(int)
                    data.enforceInterface(DESC_INFO_CB)
                    val nav = data.readInt() == 1
                    reply?.writeNoException()
                    handleGuidingState(nav)
                    return true
                }
                2 -> { // oneway onNaviInfoCardBitmapUpdate(Bitmap)
                    data.enforceInterface(DESC_INFO_CB)
                    return true
                }
                3 -> { // onNotifyTbtNextRoadImage(Bitmap)
                    data.enforceInterface(DESC_INFO_CB)
                    reply?.writeNoException()
                    return true
                }
                4 -> { // onNotifyTbtInfo(String nextRoadName, int nextRoadDistance, int remainDistance, int remainTime)
                    data.enforceInterface(DESC_INFO_CB)
                    val nextRoad = data.readString().orEmpty()
                    val segDis = data.readInt().coerceAtLeast(0)
                    val remainDis = data.readInt().coerceAtLeast(0)
                    val remainTime = data.readInt().coerceAtLeast(0)
                    reply?.writeNoException()
                    emitGuide {
                        it.copy(
                            nextRoadName = nextRoad.ifBlank { it.nextRoadName },
                            segRemainDis = segDis,
                            routeRemainDis = if (remainDis > 0) remainDis else it.routeRemainDis,
                            routeRemainTime = if (remainTime > 0) remainTime else it.routeRemainTime,
                            etaText = if (remainTime > 0) formatEtaText(remainTime) else it.etaText,
                            routeAllDis = if (routeTotalLen > 0) routeTotalLen else it.routeAllDis,
                            source = NavChannelSource.AIDL,
                        )
                    }
                    return true
                }
                5 -> { // showLaneInfo(int[])
                    data.enforceInterface(DESC_INFO_CB)
                    val arr = data.createIntArray()
                    reply?.writeNoException()
                    reply?.writeIntArray(arr)
                    if (arr != null && arr.isNotEmpty()) {
                        val items = arr.mapIndexed { idx, icon ->
                            NavLaneItem(laneNo = idx, icon = icon, advised = icon != 255 && icon != 0)
                        }
                        onEvent(
                            ParsedNavEvent.LanesUpdate(
                                source = NavChannelSource.AIDL,
                                protocolId = PROTO_AIDL_LANE,
                                lanes = NavLaneData(enabled = true, items = items, source = NavChannelSource.AIDL),
                            ),
                        )
                    }
                    return true
                }
                6 -> { // hideLaneInfo()
                    data.enforceInterface(DESC_INFO_CB)
                    reply?.writeNoException()
                    onEvent(
                        ParsedNavEvent.LanesUpdate(
                            source = NavChannelSource.AIDL,
                            protocolId = PROTO_AIDL_LANE,
                            lanes = NavLaneData(enabled = false, items = emptyList(), source = NavChannelSource.AIDL),
                        ),
                    )
                    return true
                }
                7, 8 -> { // showCross / hideCross
                    data.enforceInterface(DESC_INFO_CB)
                    reply?.writeNoException()
                    return true
                }
                9 -> { // showLaneInfo2(List<String>)
                    data.enforceInterface(DESC_INFO_CB)
                    val list = data.createStringArrayList()
                    reply?.writeNoException()
                    reply?.writeStringList(list)
                    return true
                }
                10 -> { // onNotifyCrossProgress(int)
                    data.enforceInterface(DESC_INFO_CB)
                    data.readInt()
                    reply?.writeNoException()
                    return true
                }
                11 -> { // onResponseLocationInfo(String)
                    data.enforceInterface(DESC_INFO_CB)
                    data.readString()
                    reply?.writeNoException()
                    return true
                }
                12 -> { // updateRouteTotalLength(long)
                    data.enforceInterface(DESC_INFO_CB)
                    val len = data.readLong().coerceAtLeast(0L).toInt()
                    reply?.writeNoException()
                    routeTotalLen = len
                    return true
                }
                13 -> { // createTmcBar(String json, long restDistance)
                    data.enforceInterface(DESC_INFO_CB)
                    val json = data.readString().orEmpty()
                    val rest = data.readLong().coerceAtLeast(0L).toInt()
                    reply?.writeNoException()
                    val tmc = parseTmcBar(json, rest, routeTotalLen)
                    if (tmc != null) {
                        cachedTmc = tmc
                        lastTmcEmitMs = System.currentTimeMillis()
                        if (!loggedFirstTmc) {
                            loggedFirstTmc = true
                            onLog("info", "AIDL TMC 光柱已接收：${tmc.items.size} 段, total=${tmc.totalDistance}m, rest=${tmc.remainDistance}m")
                        }
                        onEvent(
                            ParsedNavEvent.TmcUpdate(
                                source = NavChannelSource.AIDL,
                                protocolId = PROTO_AIDL_TMC,
                                tmc = tmc,
                            ),
                        )
                    }
                    return true
                }
                14 -> { // onNotifyYawEvent(int)
                    data.enforceInterface(DESC_INFO_CB)
                    data.readInt()
                    reply?.writeNoException()
                    return true
                }
                15 -> { // onNotifyTbtNextRoadImageExt(boolean, Bitmap, String)
                    data.enforceInterface(DESC_INFO_CB)
                    reply?.writeNoException()
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val sapaCb = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(DESC_SAPA_CB)
                return true
            }
            if (code == 1) {
                data.enforceInterface(DESC_SAPA_CB)
                val present = data.readInt() != 0
                if (present) {
                    val name = data.readString().orEmpty().trim()
                    val dist = data.readLong().coerceAtLeast(0L).toInt()
                    val isHighway = data.readInt()
                    val duringGuide = data.readInt()
                    if (duringGuide == 1 || guiding) {
                        emitGuide {
                            it.copy(
                                sapaName = name,
                                sapaDist = dist,
                                sapaType = if (isHighway == 1) 1 else 0,
                                source = NavChannelSource.AIDL,
                            )
                        }
                    }
                }
                reply?.writeNoException()
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val exportCb = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(DESC_EXPORT_CB)
                return true
            }
            if (code == 1) {
                data.enforceInterface(DESC_EXPORT_CB)
                val present = data.readInt() != 0
                if (present) {
                    val name = data.readString().orEmpty().trim()
                    data.readLong() // exportDistance
                    val duringGuide = data.readInt()
                    if (duringGuide == 1 || guiding) {
                        emitGuide {
                            it.copy(
                                exitNameInfo = name,
                                source = NavChannelSource.AIDL,
                            )
                        }
                    }
                }
                reply?.writeNoException()
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val widgetCb = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(DESC_WIDGET_CB)
                return true
            }
            when (code) {
                1 -> { // onWidgetUpdateTbtNextRoadImage(boolean isOnline, Bitmap bmp, String imgId)
                    data.enforceInterface(DESC_WIDGET_CB)
                    data.readInt() // isOnline
                    if (data.readInt() != 0) {
                        runCatching { Bitmap.CREATOR.createFromParcel(data)?.recycle() }
                    }
                    val imgId = data.readString().orEmpty()
                    reply?.writeNoException()
                    val iconId = parseWidgetTurnIcon(imgId)
                    if (iconId > 0) {
                        emitGuide {
                            it.copy(turnIcon = iconId, source = NavChannelSource.AIDL)
                        }
                    }
                    return true
                }
                2 -> { // onWidgetUpdateTbtInfo(String json)
                    data.enforceInterface(DESC_WIDGET_CB)
                    val json = data.readString().orEmpty()
                    reply?.writeNoException()
                    parseWidgetTbtJson(json)?.let { parsed ->
                        emitGuide {
                            it.copy(
                                nextRoadName = parsed.nextRoad.ifBlank { it.nextRoadName },
                                segRemainDis = parsed.segDist,
                                routeRemainDis = if (parsed.remDist > 0) parsed.remDist else it.routeRemainDis,
                                routeRemainTime = if (parsed.remTime > 0) parsed.remTime else it.routeRemainTime,
                                etaText = if (parsed.remTime > 0) formatEtaText(parsed.remTime) else it.etaText,
                                routeAllDis = if (routeTotalLen > 0) routeTotalLen else it.routeAllDis,
                                source = NavChannelSource.AIDL,
                            )
                        }
                    }
                    return true
                }
                3 -> { // onWidgetUpdateLaneInfo(String json)
                    data.enforceInterface(DESC_WIDGET_CB)
                    val json = data.readString().orEmpty()
                    reply?.writeNoException()
                    val laneData = parseWidgetLaneJson(json)
                    if (laneData != null) {
                        onEvent(
                            ParsedNavEvent.LanesUpdate(
                                source = NavChannelSource.AIDL,
                                protocolId = PROTO_AIDL_LANE,
                                lanes = laneData,
                            ),
                        )
                    }
                    return true
                }
                4 -> { // onWidgetHideLaneInfo()
                    data.enforceInterface(DESC_WIDGET_CB)
                    reply?.writeNoException()
                    onEvent(
                        ParsedNavEvent.LanesUpdate(
                            source = NavChannelSource.AIDL,
                            protocolId = PROTO_AIDL_LANE,
                            lanes = NavLaneData(enabled = false, items = emptyList(), source = NavChannelSource.AIDL),
                        ),
                    )
                    return true
                }
                5 -> { // onWidgetStartNavi
                    data.enforceInterface(DESC_WIDGET_CB)
                    reply?.writeNoException()
                    handleGuidingState(true)
                    return true
                }
                6 -> { // onWidgetStopNavi
                    data.enforceInterface(DESC_WIDGET_CB)
                    reply?.writeNoException()
                    handleGuidingState(false)
                    return true
                }
                7 -> { // onWidgetUpdateExitDirectionInfo(Bundle)
                    data.enforceInterface(DESC_WIDGET_CB)
                    val bundle = if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data) else null
                    reply?.writeNoException()
                    if (bundle != null) {
                        val exitName = bundle.getString("exitName")
                            ?: bundle.getString("exitNameInfo")
                            ?: ""
                        val exitDir = bundle.getString("directionName")
                            ?: bundle.getString("exitDirectionInfo")
                            ?: ""
                        if (exitName.isNotBlank() || exitDir.isNotBlank()) {
                            emitGuide {
                                it.copy(
                                    exitNameInfo = exitName.ifBlank { it.exitNameInfo },
                                    exitDirectionInfo = exitDir.ifBlank { it.exitDirectionInfo },
                                    source = NavChannelSource.AIDL,
                                )
                            }
                        }
                    }
                    return true
                }
                8 -> { // onWidgetIsBaojun(boolean)
                    data.enforceInterface(DESC_WIDGET_CB)
                    data.readInt()
                    reply?.writeNoException()
                    return true
                }
                9 -> { // onWidgetUpdateTbtNearRoadImage(boolean, Bitmap, String)
                    data.enforceInterface(DESC_WIDGET_CB)
                    data.readInt()
                    if (data.readInt() != 0) {
                        runCatching { Bitmap.CREATOR.createFromParcel(data)?.recycle() }
                    }
                    data.readString()
                    reply?.writeNoException()
                    return true
                }
                10 -> { // onWidgetUpdateTbtNearInfo(String)
                    data.enforceInterface(DESC_WIDGET_CB)
                    data.readString()
                    reply?.writeNoException()
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (!started || service == null) return
            remoteBinder = service
            registerAll(service)
            val initGuiding = queryBool(service, TX_IS_NAVI_GUIDING)
            if (initGuiding) {
                handleGuidingState(true)
                unregisterNoArg(service, TX_RETRY_WIDGET_DATA)
            }
            onLog("info", "已零 Hook 绑定原厂 NavigationAidlService（服务区/出口/TMC/TBT，引导中=$initGuiding）")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteBinder = null
            onLog("warn", "NavigationAidlService 连接断开")
        }
    }

    fun start() {
        if (started) return
        started = true
        val intent = Intent().apply {
            component = ComponentName(PSMAP_PKG, PSMAP_AIDL_SERVICE)
        }
        val ok = runCatching {
            context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        }.getOrElse { t ->
            onLog("warn", "绑定 NavigationAidlService 异常: ${t.message}")
            false
        }
        bound = ok
        if (ok) {
            onLog("info", "正在绑定原厂 NavigationAidlService...")
        } else {
            onLog("warn", "绑定 NavigationAidlService 返回 false（未安装或拒绝绑定）")
        }
    }

    fun stop() {
        if (!started) return
        started = false
        val b = remoteBinder
        remoteBinder = null
        if (b != null) {
            unregisterNoArg(b, TX_UNREGISTER_SAPA)
            unregisterNoArg(b, TX_UNREGISTER_EXPORT)
            unregisterNoArg(b, TX_UNREGISTER_INFO)
            unregisterNoArg(b, TX_UNREGISTER_WIDGET)
        }
        if (bound) {
            bound = false
            runCatching { context.unbindService(conn) }
        }
    }

    private fun registerAll(service: IBinder) {
        registerBinder(service, TX_REGISTER_SAPA, sapaCb)
        registerBinder(service, TX_REGISTER_EXPORT, exportCb)
        registerBinder(service, TX_REGISTER_INFO, infoCb)
        registerBinder(service, TX_REGISTER_WIDGET, widgetCb)
    }

    private fun registerBinder(service: IBinder, tx: Int, cb: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESC_SERVICE)
            data.writeStrongBinder(cb)
            service.transact(tx, data, reply, 0)
            reply.readException()
        } catch (t: Throwable) {
            onLog("warn", "NavigationAidlService 注册回调 tx=$tx 失败: ${t.message}")
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun unregisterNoArg(service: IBinder, tx: Int) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESC_SERVICE)
            service.transact(tx, data, reply, 0)
            reply.readException()
        } catch (_: Throwable) {
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun queryBool(service: IBinder, tx: Int): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESC_SERVICE)
            service.transact(tx, data, reply, 0)
            reply.readException()
            reply.readInt() != 0
        } catch (_: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 主动复核 psmap 的 isNaviGuiding()，避免静止时丢失结束回调或导航态被过期。 */
    fun refreshGuidingState(): Boolean {
        val b = remoteBinder ?: return guiding
        val nowGuiding = queryBool(b, TX_IS_NAVI_GUIDING)
        if (nowGuiding != guiding) {
            handleGuidingState(nowGuiding)
        }
        return guiding
    }

    /** 无 c1_navi_info（纯零 Hook 或采集端未运行时），按 5s 续期 AIDL 自身 TBT 缓存，防止 12s 后掉回待机。 */
    fun emitCachedGuideKeepaliveIfNeeded(nowMs: Long = System.currentTimeMillis()) {
        if (!guiding) return
        val cached = synchronized(guideLock) { cachedGuide }
        val hasTbt = cached.nextRoadName.isNotBlank() || cached.segRemainDis > 0 || cached.routeRemainDis > 0
        if (!hasTbt) return
        if (nowMs - lastGuideEmitMs >= 5_000L) {
            lastGuideEmitMs = nowMs
            onEvent(
                ParsedNavEvent.GuideUpdate(
                    source = NavChannelSource.AIDL,
                    protocolId = PROTO_AIDL_GUIDE,
                    guide = cached,
                    isNavigationPacket = true,
                    hasTurnFields = cached.turnIcon > 0,
                    hasRoundabout = false,
                    hasNextRoad = cached.nextRoadName.isNotBlank(),
                    hasSegmentDistance = cached.segRemainDis > 0,
                ),
            )
        }
    }

    /** 续期 TMC 水平路况光柱缓存（TTL_TMC_MS = 20s，静止时 psmap 不会高频重推 createTmcBar）。 */
    fun emitCachedTmcKeepaliveIfNeeded(nowMs: Long = System.currentTimeMillis()) {
        if (!guiding) return
        val tmc = cachedTmc ?: return
        if (nowMs - lastTmcEmitMs >= 8_000L) {
            lastTmcEmitMs = nowMs
            onEvent(
                ParsedNavEvent.TmcUpdate(
                    source = NavChannelSource.AIDL,
                    protocolId = PROTO_AIDL_TMC,
                    tmc = tmc,
                ),
            )
        }
    }

    private fun handleGuidingState(active: Boolean) {
        guiding = active
        onGuidingChanged(active)
        if (!active) {
            synchronized(guideLock) {
                cachedGuide = NavGuideData(source = NavChannelSource.AIDL)
            }
            lastGuideEmitMs = 0L
            cachedTmc = null
            lastTmcEmitMs = 0L
            loggedFirstTmc = false
            onEvent(
                ParsedNavEvent.TmcUpdate(
                    source = NavChannelSource.AIDL,
                    protocolId = PROTO_AIDL_TMC,
                    tmc = NavTmcData(enabled = false, source = NavChannelSource.AIDL),
                ),
            )
            onEvent(
                ParsedNavEvent.StateUpdate(
                    source = NavChannelSource.AIDL,
                    protocolId = PROTO_AIDL_STATE,
                    rawState = 9,
                    kind = NavStateKind.NAV_STOP,
                ),
            )
        } else {
            onEvent(
                ParsedNavEvent.StateUpdate(
                    source = NavChannelSource.AIDL,
                    protocolId = PROTO_AIDL_STATE,
                    rawState = 8,
                    kind = NavStateKind.NAV_START,
                ),
            )
        }
    }

    private fun emitGuide(update: (NavGuideData) -> NavGuideData) {
        val next = synchronized(guideLock) {
            update(cachedGuide).also { cachedGuide = it }
        }
        lastGuideEmitMs = System.currentTimeMillis()
        onEvent(
            ParsedNavEvent.GuideUpdate(
                source = NavChannelSource.AIDL,
                protocolId = PROTO_AIDL_GUIDE,
                guide = next,
                isNavigationPacket = true,
                hasTurnFields = next.turnIcon > 0,
                hasRoundabout = false,
                hasNextRoad = next.nextRoadName.isNotBlank(),
                hasSegmentDistance = next.segRemainDis > 0,
            ),
        )
    }

    private data class WidgetTbt(
        val nextRoad: String,
        val segDist: Int,
        val remDist: Int,
        val remTime: Int,
    )

    companion object {
        private const val PSMAP_PKG = "com.sgmw.psmap"
        private const val PSMAP_AIDL_SERVICE = "com.sgmw.navigation.NavigationAidlService"

        private const val DESC_SERVICE = "com.sgmw.navigation.NavigationService"
        private const val DESC_INFO_CB = "com.sgmw.navigation.NavigationInfoCallback"
        private const val DESC_SAPA_CB = "com.sgmw.navigation.NavigationServiceAreaCallback"
        private const val DESC_EXPORT_CB = "com.sgmw.navigation.NavigationExportCallback"
        private const val DESC_WIDGET_CB = "com.sgmw.navigation.NaviWidgetInfoCallback"

        private const val TX_REGISTER_SAPA = 2
        private const val TX_UNREGISTER_SAPA = 3
        private const val TX_REGISTER_EXPORT = 4
        private const val TX_UNREGISTER_EXPORT = 5
        private const val TX_REGISTER_INFO = 10
        private const val TX_UNREGISTER_INFO = 11
        private const val TX_IS_NAVI_GUIDING = 20
        private const val TX_REGISTER_WIDGET = 28
        private const val TX_UNREGISTER_WIDGET = 29
        private const val TX_RETRY_WIDGET_DATA = 30

        private const val PROTO_AIDL_STATE = 1941201
        private const val PROTO_AIDL_GUIDE = 1941202
        private const val PROTO_AIDL_LANE = 1941203
        private const val PROTO_AIDL_TMC = 1941204

        private val SOU_ICON_REGEX = Regex("""sou(\d+)""", RegexOption.IGNORE_CASE)

        internal fun formatEtaText(remainSec: Int, nowMs: Long = System.currentTimeMillis()): String {
            if (remainSec <= 0) return ""
            val calNow = Calendar.getInstance().apply { timeInMillis = nowMs }
            val calEta = Calendar.getInstance().apply { timeInMillis = nowMs + remainSec * 1000L }
            val hhmm = String.format(
                Locale.ROOT,
                "%02d:%02d",
                calEta.get(Calendar.HOUR_OF_DAY),
                calEta.get(Calendar.MINUTE),
            )
            val yearDiff = calEta.get(Calendar.YEAR) - calNow.get(Calendar.YEAR)
            val dayDiff = if (yearDiff > 0) 1 else calEta.get(Calendar.DAY_OF_YEAR) - calNow.get(Calendar.DAY_OF_YEAR)
            return if (dayDiff > 0) "次日$hhmm" else hhmm
        }

        internal fun parseWidgetTurnIcon(imgId: String): Int {
            if (imgId.isBlank()) return 0
            return SOU_ICON_REGEX.find(imgId)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }

        private fun parseWidgetTbtJson(json: String): WidgetTbt? {
            if (json.isBlank()) return null
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val nextRoad = o.optString("nextRouteName", "").trim()
            val segDist = o.optInt("distanceNextRoad", 0).coerceAtLeast(0)
            val remDist = o.optInt("remainDist", 0).coerceAtLeast(0)
            val remTime = o.optInt("remainTime", 0).coerceAtLeast(0)
            if (nextRoad.isEmpty() && segDist == 0 && remDist == 0) return null
            return WidgetTbt(nextRoad, segDist, remDist, remTime)
        }

        private fun parseWidgetLaneJson(json: String): NavLaneData? {
            if (json.isBlank()) return null
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            if (!o.optBoolean("trafficLaneEnabled", false)) return null
            val back = o.optJSONArray("amapBackLane") ?: o.optJSONArray("backLane")
            val front = o.optJSONArray("amapFrontLane") ?: o.optJSONArray("frontLane")
            val types = o.optJSONArray("frontLaneType")
            val primary = if (back != null && back.length() > 0) back else front
            if (primary == null || primary.length() == 0) return null
            val items = ArrayList<NavLaneItem>(primary.length())
            for (i in 0 until primary.length()) {
                val icon = primary.optInt(i, 255)
                val f = front?.optInt(i, 255) ?: 255
                val advised = f != 255 && f != 22 && f != 15
                val rawType = types?.optInt(i, 0) ?: 0
                val laneType = if (rawType > 0) rawType else when (icon) {
                    21 -> 1
                    25 -> 2
                    23 -> 3
                    else -> 0
                }
                items.add(NavLaneItem(laneNo = i, icon = icon, advised = advised, laneType = laneType))
            }
            return NavLaneData(enabled = true, items = items, source = NavChannelSource.AIDL)
        }

        internal fun parseTmcBar(json: String, restDistance: Int, totalLen: Int): NavTmcData? {
            if (json.isBlank()) return null
            val arr = runCatching {
                val trimmed = json.trim()
                if (trimmed.startsWith("[")) {
                    JSONArray(trimmed)
                } else {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("tmcInfo")
                        ?: obj.optJSONArray("items")
                        ?: obj.optJSONArray("lightBarItems")
                        ?: obj.optJSONArray("segments")
                }
            }.getOrNull() ?: return null
            if (arr.length() == 0) return null

            val items = ArrayList<NavTmcItem>(arr.length())
            var sumDist = 0
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val status = o.optInt("status", o.optInt("tmcStatus", 0))
                val dist = o.optInt("length", o.optInt("distance", o.optInt("tmcDistance", 0))).coerceAtLeast(0)
                val pct = o.optDouble("percent", 0.0).toFloat()
                if (dist > 0 || pct > 0f) {
                    sumDist += dist
                    items.add(NavTmcItem(status = status, distance = dist, percent = pct))
                }
            }
            if (items.isEmpty()) return null
            val total = maxOf(totalLen, restDistance, sumDist, 1)
            val normalized = items.map { item ->
                if (item.percent > 0f) item
                else item.copy(percent = (item.distance.toFloat() / maxOf(sumDist, 1)).coerceIn(0f, 1f))
            }
            return NavTmcData(
                enabled = true,
                totalDistance = total,
                remainDistance = if (restDistance > 0) restDistance else sumDist,
                items = normalized,
                source = NavChannelSource.AIDL,
            )
        }
    }
}
