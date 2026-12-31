package org.wulingcluster.hub.nav

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock

/**
 * 每次尝试使用独立客户端。连接对象由发现层提供，描述符匹配以后才能发送 PSMap 事务。
 * Binder 回调只复制参数并投递，注册、查询、事件和释放由调用 start 的独立 IO 线程串行处理。
 */
internal class PsmapAidlClient(
    private val context: Context,
    private val component: ComponentName,
    private val onEvent: (ParsedNavEvent) -> Unit,
    private val onUnavailable: () -> Unit,
    private val onLog: (String, String) -> Unit = { _, _ -> },
) {
    @Volatile var isConnected = false
        private set
    @Volatile private var stopped = false
    @Volatile private var io: Handler? = null
    private var bound = false
    private var remote: IBinder? = null
    private val registered = mutableSetOf<Int>()
    private val session = PsmapNavSession(SystemClock::elapsedRealtime) { if (!stopped && isConnected) onEvent(it) }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            dispatch {
                if (name != component || service == null) unavailable("服务组件不匹配")
                else connected(service)
            }
        }

        override fun onNullBinding(name: ComponentName?) = dispatch { unavailable("服务未返回接口") }
        override fun onBindingDied(name: ComponentName?) = dispatch { unavailable("服务绑定失效") }
        override fun onServiceDisconnected(name: ComponentName?) = dispatch { unavailable("服务连接断开") }
    }

    private fun dispatch(block: () -> Unit) {
        if (!stopped) io?.post { if (!stopped) block() }
    }

    fun start() {
        if (stopped || io != null) return
        val looper = Looper.myLooper()
        check(looper != null && looper != Looper.getMainLooper()) { "PSMap requires an IO looper" }
        io = Handler(looper)
        bound = runCatching {
            context.bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) unavailable("服务不存在或不允许绑定")
    }

    private fun connected(service: IBinder) {
        if (remote != null) return
        if (runCatching { service.interfaceDescriptor }.getOrNull() != SERVICE) {
            unavailable("服务协议不匹配")
            return
        }
        remote = service
        // 不支持的可选回调不能阻止基础导航。两个基础订阅都失败则交给发现层尝试下一项。
        register(service, INFO, INFO_CB)
        register(service, WIDGET, WIDGET_CB)
        if (INFO !in registered && WIDGET !in registered) {
            unavailable("引导回调未获支持")
            return
        }
        register(service, SAPA, SAPA_CB)
        register(service, EXIT, EXIT_CB)
        if (stopped) return
        isConnected = true
        onLog("info", "原车导航服务已订阅（${registered.size} 类回调）")
        if (refreshGuidingState() && WIDGET in registered) transact(service, RETRY_WIDGET)
    }

    private fun register(service: IBinder, code: Int, descriptor: String) {
        if (stopped) return
        val callback = Callback(code, descriptor)
        if (transact(service, code, callback) == true) registered.add(code)
        else onLog("warn", "原车导航订阅未成功，事务号 $code")
    }

    /** 查询仅确认状态变化，禁止定期重发缓存引导或路况。 */
    fun refreshGuidingState(): Boolean {
        if (!isConnected || stopped) return false
        if (Looper.myLooper() != io?.looper) {
            dispatch { refreshGuidingState() }
            return false
        }
        val binder = remote ?: return false
        if (!binder.isBinderAlive) {
            unavailable("服务连接已失效")
            return false
        }
        val active = transact(binder, IS_GUIDING)
        if (stopped) return false
        session.state(active)
        return session.guiding
    }

    private fun unavailable(reason: String) {
        if (stopped) return
        onLog("warn", "原车导航：$reason")
        stop()
        onUnavailable()
    }

    fun stop() {
        stopped = true
        isConnected = false
        val handler = io ?: return
        if (Looper.myLooper() == handler.looper) release() else handler.post { release() }
    }

    private fun release() {
        val binder = remote
        remote = null
        session.reset()
        if (binder != null && binder.isBinderAlive) {
            // 各注册事务的下一个号是对应注销，仅撤销本连接成功订阅的回调。
            for (code in registered) transact(binder, code + 1)
        }
        registered.clear()
        if (bound) {
            bound = false
            runCatching { context.unbindService(connection) }
        }
        io = null
    }

    /** null 表示事务不支持、查询失败或返回格式错误，与合法的 false 分开。 */
    private fun transact(service: IBinder, code: Int, callback: IBinder? = null): Boolean? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SERVICE)
            if (callback != null) data.writeStrongBinder(callback)
            if (!service.transact(code, data, reply, 0) || reply.dataAvail() < 4) return null
            reply.readException()
            if (code != IS_GUIDING) true
            else if (reply.dataAvail() == 4) reply.flag() else null
        } catch (_: Exception) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private inner class Callback(private val registration: Int, private val token: String) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(token)
                return true
            }
            if (code !in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            if (stopped) return false
            data.enforceInterface(token)
            // 先解包，再检查已知事务是否读完，避免截断或不同版本的参数触发撤销事件。
            try {
                val action = when (registration) {
                    INFO -> readInfo(code, data, reply)
                    WIDGET -> readWidget(code, data)
                    SAPA -> if (code == 1) readArea(data) else return false
                    EXIT -> if (code == 1) readExit(data) else return false
                    else -> return false
                }
                if (action != null) {
                    require(data.dataAvail() == 0)
                    dispatch { if (isConnected && registration in registered) session.action() }
                }
                if (reply != null && reply.dataSize() == 0) reply.writeNoException()
                return true
            } catch (_: RuntimeException) {
                return false
            }
        }
    }

    private fun readInfo(code: Int, data: Parcel, reply: Parcel?): (PsmapNavSession.() -> Unit)? {
        return when (code) {
            1 -> {
                val active = data.flag()
                return { state(active) }
            }
            4 -> {
                val road = data.text()
                val segment = data.int()
                val distance = data.int()
                val seconds = data.int()
                return { tbt(road, segment, distance, seconds) }
            }
            5 -> {
                val size = data.int()
                require(size in 0..PsmapNavSession.MAX_LANES)
                val array = IntArray(size) { data.int() }
                reply?.writeNoException()
                reply?.writeIntArray(array)
                return { laneCodes(array) }
            }
            6 -> { { hideLanes() } }
            9 -> {
                // 原厂 inout List<String> 回调，未确认字符串编码，不转换为方向。
                val count = data.int()
                require(count in -1..PsmapNavSession.MAX_LANES)
                val strings = if (count < 0) null else List(count) { data.text() }
                reply?.writeNoException()
                reply?.writeStringList(strings)
                null
            }
            12 -> {
                val length = data.long()
                return { routeLength(length) }
            }
            13 -> {
                val raw = data.text() ?: return null
                val remaining = data.long()
                return { traffic(raw, remaining) }
            }
            2, 3, 7, 8, 10, 11, 14, 15 -> null // 位图、路口进度等非目标回调
            else -> throw IllegalArgumentException()
        }
    }

    private fun readArea(data: Parcel): PsmapNavSession.() -> Unit {
        if (!data.flag()) return { serviceArea(null, 0L, false) }
        val name = data.text()
        val distance = data.long()
        val highway = data.flag()
        val active = data.flag()
        return { serviceArea(if (active) name else null, distance, highway) }
    }

    private fun readExit(data: Parcel): PsmapNavSession.() -> Unit {
        if (!data.flag()) return { exit("", "") }
        val name = data.text()
        data.long() // 出口距离与下一次转向距离不是同一字段。
        val active = data.flag()
        return { exit(if (active) name.orEmpty() else "", null) }
    }

    private fun readWidget(code: Int, data: Parcel): (PsmapNavSession.() -> Unit)? {
        return when (code) {
            1 -> {
                data.flag() // 在线状态
                if (data.flag()) Bitmap.CREATOR.createFromParcel(data)?.recycle()
                val id = data.text()
                return { image(id) }
            }
            2 -> {
                val raw = data.text() ?: return null
                return { widgetTbt(raw) }
            }
            3 -> {
                val raw = data.text() ?: return null
                return { widgetLanes(raw) }
            }
            4 -> { { hideLanes() } }
            5, 6 -> { { state(code == 5) } }
            7 -> {
                if (!data.flag()) return { exit("", "") }
                val bundle = Bundle.CREATOR.createFromParcel(data) ?: return null
                val name = bundle.getString("exitName") ?: bundle.getString("exitNameInfo")
                val dir = bundle.getString("directionName") ?: bundle.getString("exitDirectionInfo")
                return { exit(name, dir) }
            }
            8, 9, 10 -> null
            else -> throw IllegalArgumentException()
        }
    }

    private fun Parcel.int(): Int {
        require(dataAvail() >= 4)
        return readInt()
    }

    private fun Parcel.long(): Long {
        require(dataAvail() >= 8)
        return readLong()
    }

    private fun Parcel.flag(): Boolean = when (int()) {
        0 -> false
        1 -> true
        else -> throw IllegalArgumentException()
    }

    private fun Parcel.text(): String? {
        val start = dataPosition()
        val size = int()
        require(size in -1..AmapNavProtocolParser.MAX_JSON_LENGTH)
        if (size < 0) return null
        require(dataAvail() >= (size + 1) * 2)
        setDataPosition(start)
        return requireNotNull(readString())
    }

    private companion object {
        const val SERVICE = "com.sgmw.navigation.NavigationService"
        const val INFO_CB = "com.sgmw.navigation.NavigationInfoCallback"
        const val SAPA_CB = "com.sgmw.navigation.NavigationServiceAreaCallback"
        const val EXIT_CB = "com.sgmw.navigation.NavigationExportCallback"
        const val WIDGET_CB = "com.sgmw.navigation.NaviWidgetInfoCallback"
        const val SAPA = 2
        const val EXIT = 4
        const val INFO = 10
        const val IS_GUIDING = 20
        const val WIDGET = 28
        const val RETRY_WIDGET = 30
    }
}
