package org.wulingcluster.hub.nav

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/** 只保存提供导航服务的可用组件。包名和车型不参与匹配，最终以 Binder 协议校验为准。 */
internal data class NavigationEndpoint(
    val pkg: String, val service: String, val enabled: Boolean, val exported: Boolean,
    val permitted: Boolean, val system: Boolean, val advertised: Boolean,
) {
    val eligible: Boolean get() = enabled && exported && permitted && pkg.isNotBlank() &&
        service.isNotBlank() && (service == SERVICE || service == DESAY_SERVICE || advertised ||
            (system && service.endsWith(".NavigationAidlService")))

    companion object {
        const val SERVICE = "com.sgmw.navigation.NavigationAidlService"
        const val CONTRACT = "com.sgmw.navigation.NavigationService"
        // 德赛西威原车地图允许显式绑定，部分版本既非系统应用也没有 intent-filter。
        const val DESAY_SERVICE = "com.desaysv.navigation.NavigationAidlService"
        const val DESAY_CONTRACT = "com.desaysv.navigation.NavigationService"
        val actions = listOf(CONTRACT, SERVICE, DESAY_CONTRACT, DESAY_SERVICE)

        fun candidates(endpoints: List<NavigationEndpoint>): List<NavigationEndpoint> =
            endpoints.filter { it.eligible }.distinctBy { it.pkg to it.service }
                .sortedWith(compareByDescending<NavigationEndpoint> { it.system }
                    .thenByDescending { it.service == SERVICE }
                    .thenByDescending { it.service == DESAY_SERVICE }
                    .thenBy { it.pkg }.thenBy { it.service })
    }
}

/** 单独的 IO 线程，避免原车服务阻塞官方 AIDL 和广播。仅有一个活动绑定。 */
internal class OemNavigationConnector(
    private val context: Context,
    private val session: NavReducerPump,
    private val log: (String, String) -> Unit,
) {
    private val thread = HandlerThread("lf_oem_nav_io").apply { start() }
    private val io = Handler(thread.looper)
    @Volatile private var closed = false
    @Volatile private var client: PsmapAidlClient? = null
    private var connected = false
    private var candidates = emptyList<NavigationEndpoint>()
    private var next = 0
    private var startedAt = 0L
    private val tick = Runnable { poll() }

    fun start() { io.post(tick) }

    fun refresh() {
        io.post {
            if (closed) return@post
            io.removeCallbacks(tick)
            poll()
        }
    }

    fun stop() {
        closed = true
        io.removeCallbacks(tick)
        io.post {
            client?.stop()
            client = null
            thread.quitSafely()
        }
    }

    @Suppress("DEPRECATION")
    private fun discover(): List<NavigationEndpoint> {
        val pm = context.packageManager
        val found = mutableListOf<NavigationEndpoint>()
        fun add(s: android.content.pm.ServiceInfo, advertised: Boolean) {
            if (s.packageName == context.packageName) return
            if (!advertised && !s.name.endsWith(".NavigationAidlService")) return
            val app = s.applicationInfo ?: return
            val system = app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val permission = s.permission
            found += NavigationEndpoint(s.packageName, s.name, s.enabled && app.enabled, s.exported,
                permission.isNullOrBlank() || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED,
                system, advertised)
        }
        for (action in NavigationEndpoint.actions) {
            runCatching {
                pm.queryIntentServices(Intent(action), 0).forEach { it.serviceInfo?.let { s -> add(s, true) } }
            }
        }
        // 某些原厂服务仅接受显式绑定，没有 intent-filter。只查系统允许本应用看到的组件。
        runCatching {
            pm.getInstalledPackages(PackageManager.GET_SERVICES).forEach { pkg ->
                pkg.services?.forEach { add(it, false) }
            }
        }.onFailure { log("warn", "原车导航服务列表不可用，继续监听广播") }
        return NavigationEndpoint.candidates(found)
    }

    private fun schedule(delay: Long) {
        io.removeCallbacks(tick)
        if (!closed) io.postDelayed(tick, delay)
    }

    private fun setConnected(value: Boolean) {
        if (connected == value) return
        connected = value
        val at = SystemClock.elapsedRealtime()
        session.connection { it.setOemConnected(value, at) }
    }

    private fun release(old: PsmapAidlClient) {
        if (old !== client) return
        client = null
        old.stop()
        setConnected(false)
        if (next >= candidates.size) {
            next = 0
            candidates = emptyList()
            schedule(RETRY_MS)
        } else schedule(500L)
    }

    private fun poll() {
        if (closed) return
        val current = client
        if (current != null) {
            if (current.isConnected) {
                setConnected(true)
                current.refreshGuidingState()
            } else if (SystemClock.elapsedRealtime() - startedAt >= BIND_TIMEOUT_MS) {
                release(current)
                return
            }
            schedule(POLL_MS)
            return
        }
        if (next >= candidates.size) {
            candidates = discover()
            next = 0
        }
        if (closed) return
        val endpoint = candidates.getOrNull(next) ?: return schedule(RETRY_MS)
        next++
        lateinit var target: PsmapAidlClient
        target = PsmapAidlClient(
            context = context,
            component = ComponentName(endpoint.pkg, endpoint.service),
            onEvent = { event ->
                if (!closed && client === target) {
                    setConnected(true)
                    session.event { if (!closed && client === target) event else null }
                }
            },
            onUnavailable = { io.post { if (!closed) release(target) } },
            onLog = log,
        )
        startedAt = SystemClock.elapsedRealtime()
        client = target
        target.start()
        schedule(POLL_MS)
    }

    private companion object {
        const val RETRY_MS = 60_000L
        const val POLL_MS = 5_000L
        const val BIND_TIMEOUT_MS = 10_000L
    }
}
