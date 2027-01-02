package org.wulingcluster.hub

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.hub.PowerCycle.Decision
import org.wulingcluster.hub.music.online.StandardMediaSessionListenerService

/** 进程内合并开机、IPO 和亮屏事件。只启动后台服务，不代替用户开启显示许可。 */
internal object ClusterPower {
    const val AUTO_START = "org.wulingcluster.hub.AUTO_START"
    private const val LISTENER_RECOVERY_DELAY_MS = 2_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var cycle: PowerCycle
    private var launch: Job? = null
    private var listenerRecovery: Job? = null
    private var confirmation: Job? = null
    private var screenLaunch = false
    private var launchDispatched = false
    private var foregroundReply: CompletableDeferred<RuntimeException?>? = null

    fun hasNotificationListenerAccess(context: Context): Boolean {
        val app = context.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            nm.isNotificationListenerAccessGranted(
                ComponentName(app, StandardMediaSessionListenerService::class.java),
            )
        }.getOrDefault(false)
    }

    fun openNotificationListenerSettings(context: Context): Boolean =
        runCatching {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)

    fun install(app: Context) {
        cycle = PowerCycle(app.getSystemService(PowerManager::class.java).isInteractive, unlocked(app))
        ClusterBootReceiver.syncVendor(app)
        val system = IntentFilter().apply {
            addAction(Intent.ACTION_SHUTDOWN)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = receive(this, context, intent.action)
        }
        try {
            ContextCompat.registerReceiver(app, receiver, system, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: RuntimeException) {
            BootDiagnostics.record(app, "亮屏监听注册失败 · ${e.javaClass.simpleName}")
        }
        // 存活进程还可以接收 ROM 不投递给静态接收器的隐式广播。
        val vendor = IntentFilter().apply { PowerCycle.vendorActions.forEach(::addAction) }
        try {
            ContextCompat.registerReceiver(app, ClusterPowerReceiver(), vendor,
                "android.permission.DEVICE_POWER", null, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: RuntimeException) {
            BootDiagnostics.record(app, "车机电源监听注册失败 · ${e.javaClass.simpleName}")
        }
    }

    private fun unlocked(context: Context) = context.getSystemService(UserManager::class.java).isUserUnlocked

    fun preferenceChanged(enabled: Boolean) {
        if (!enabled) {
            launch?.cancel()
            listenerRecovery?.cancel()
            confirmation?.cancel()
            Hub.setPowerStandby(false)
        }
        cycle.reset()
    }

    fun foregroundResult(failure: RuntimeException?) {
        foregroundReply?.complete(failure)
        if (failure != null) cycle.retryAllowed()
    }

    /**
     * 系统重绑通知监听服务后的亮屏兜底：
     * - 熄火强杀后 200~500ms 内的重绑会被 2 秒延迟期间的 SCREEN_OFF/SLEEP 或 isInteractive==false 拦截，绝不误拉服务；
     * - 若冷启动或唤醒时通知监听重绑晚于全部开机广播，则在确认亮屏、未休眠且服务未运行时补拉前台服务。
     */
    fun onNotificationListenerConnected(context: Context) {
        val app = context.applicationContext
        if (!::cycle.isInitialized) return
        if (!ClusterBootReceiver.isEnabled(app) || Hub.serviceRunning) return
        if (launch?.isActive == true) return
        listenerRecovery?.cancel()
        listenerRecovery = scope.launch {
            delay(LISTENER_RECOVERY_DELAY_MS)
            if (launch?.isActive == true || Hub.serviceRunning) return@launch
            val interactive = runCatching {
                app.getSystemService(PowerManager::class.java).isInteractive
            }.getOrDefault(false)
            if (!cycle.canRecoverFromListener(ClusterBootReceiver.isEnabled(app), unlocked(app), interactive)) {
                return@launch
            }
            Hub.setPowerStandby(false)
            startServiceWithRetry(app, "通知服务重绑")
        }
    }

    fun receive(receiver: BroadcastReceiver, context: Context, action: String?) {
        if (action == null) return
        val app = context.applicationContext
        if (!ClusterBootReceiver.isEnabled(app)) return
        val source = action.substringAfterLast('.')
        val decision = cycle.handle(action, unlocked(app), SystemClock.elapsedRealtime())
        when (decision) {
            Decision.IGNORE -> return
            Decision.SCREEN_OFF -> {
                if (screenLaunch) launch?.cancel()
                listenerRecovery?.cancel()
                return
            }
            Decision.SLEEP -> {
                launch?.cancel()
                listenerRecovery?.cancel()
                confirmation?.cancel()
                BootDiagnostics.record(app, "收到 $source，等待车况断开后暂停耗电模块")
                if (unlocked(app)) Hub.setPowerStandby(true)
                return
            }
            Decision.WAIT_UNLOCK -> {
                listenerRecovery?.cancel()
                BootDiagnostics.record(app, "收到 $source，等待用户存储解锁")
                return
            }
            Decision.WAKE -> {
                listenerRecovery?.cancel()
                // 若前一次唤醒已发出服务启动请求且仍在等待系统确认，则直接复用避免重复拉起和重复日志。
                if (launch?.isActive == true && launchDispatched) return
                launch?.cancel()
            }
            Decision.SCREEN_WAKE -> {
                listenerRecovery?.cancel()
                if (launch?.isActive == true) return
            }
        }
        val pending = receiver.goAsync()
        screenLaunch = decision == Decision.SCREEN_WAKE
        launch = scope.launch {
            try {
                if (screenLaunch) delay(1_000)
                if (!canStart(app)) return@launch
                Hub.setPowerStandby(false)
                if (Hub.serviceRunning) {
                    BootDiagnostics.record(app, "$source · 仪表服务已运行")
                    confirm(app)
                    return@launch
                }
                startServiceWithRetry(app, source)
            } finally {
                launchDispatched = false
                pending?.finish()
            }
        }
    }

    private suspend fun startServiceWithRetry(app: Context, source: String) {
        for ((attempt, wait) in PowerCycle.retryDelaysMs.withIndex()) {
            delay(wait)
            if (!canStart(app) || Hub.serviceRunning) return
            val reply = CompletableDeferred<RuntimeException?>()
            try {
                launchDispatched = true
                foregroundReply = reply
                startClusterHubService(app, automatic = true)
                BootDiagnostics.record(app, "$source · 已请求启动服务（第 ${attempt + 1} 次）")
                // 系统接受请求后仍可能拒绝提升前台。仅明确失败时再试，超时不重复拉起。
                withTimeoutOrNull(600) { reply.await() }?.let { throw it }
                confirm(app)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                launchDispatched = false
                Log.w("ClusterBoot", "系统未接受 $source 的服务请求", e)
                BootDiagnostics.record(app, "$source · 请求失败 ${e.javaClass.simpleName}")
                cycle.retryAllowed()
                if (e is SecurityException) break
            } finally {
                if (foregroundReply === reply) foregroundReply = null
            }
        }
    }

    fun canStart(context: Context) = cycle.canStart(ClusterBootReceiver.isEnabled(context), unlocked(context))

    // 仅在一次唤醒后观察有限时间。仪表尚未上电、用户停在原车时均不重启服务或强制投屏。
    private fun confirm(app: Context) {
        confirmation?.cancel()
        confirmation = scope.launch {
            repeat(15) {
                delay(2_000)
                val link = Hub.link.value
                if (Hub.serviceRunning && link.vehicleFresh && link.sessionReady) {
                    BootDiagnostics.record(app, "已确认车况有效、投屏会话已建立")
                    return@launch
                }
            }
            val link = Hub.link.value
            val reason = when {
                !Hub.serviceRunning -> "服务尚未就绪"
                !link.port10010Connected -> "等待仪表连接 10010"
                !link.port10011Connected -> "等待车况连接 10011"
                !link.animDone -> "等待仪表启动完成"
                !link.vehicleFresh -> "等待有效车况"
                !link.allowDisp -> "仪表保持原车界面"
                else -> "投屏会话尚未建立"
            }
            BootDiagnostics.record(app, "唤醒后 30 秒 · $reason")
        }
    }
}
