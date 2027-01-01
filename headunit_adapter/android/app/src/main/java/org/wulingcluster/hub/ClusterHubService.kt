package org.wulingcluster.hub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Surface
import android.widget.Toast
import kotlinx.coroutines.*
import org.wulingcluster.sdk.ClusterHubConstants
import org.wulingcluster.sdk.IClusterDataCallback
import org.wulingcluster.sdk.IClusterDataService
import org.wulingcluster.sdk.IClusterVideoService
import org.wulingcluster.sdk.LayerSpec
import org.wulingcluster.sdk.VideoChannel

/**
 * 常驻前台基座服务：
 * - 维持 10010/10011 双端口监听、最高 60 fps 合成推流与 10020/10021 本地开放端口
 * - 对外暴露 IClusterDataService（开放车况数据）与 IClusterVideoService（零拷贝 Surface 视频合成）
 */
class ClusterHubService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var startup: Job? = null
    private var foreground = false
    private var explicitStart = false

    private val dataBinder = object : IClusterDataService.Stub() {
        override fun subscribe(
            clientPackage: String,
            topicMask: Int,
            maxHz: Int,
            callback: IClusterDataCallback,
        ): Boolean = ClusterHubRuntime.registerDataSubscriber(clientPackage, topicMask, maxHz, callback)

        override fun unsubscribe(callback: IClusterDataCallback) {
            ClusterHubRuntime.unregisterDataSubscriber(callback)
        }

        override fun getLatestStateJson(): String =
            ClusterHubRuntime.vehicle.value.toJson().toString()

        override fun getDeviceInfoJson(): String =
            ClusterHubRuntime.link.value.deviceInfo.toJson().toString()
    }

    private val videoBinder = object : IClusterVideoService.Stub() {
        override fun openVideoLayer(spec: LayerSpec): Surface? =
            ClusterHubRuntime.openExternalSurface(spec)

        override fun openOwnedVideoLayer(spec: LayerSpec, owner: IBinder): Surface? =
            ClusterHubRuntime.openExternalSurface(spec, owner)

        override fun openVideoLayerInChannel(spec: LayerSpec, owner: IBinder?, channel: Int): Surface? {
            if (owner == null) return null
            val requested = VideoChannel.fromId(channel) ?: return null
            return ClusterHubRuntime.openExternalSurface(spec, owner, requested)
        }

        override fun supportsVideoChannel(channel: Int): Boolean = VideoChannel.fromId(channel) != null

        override fun updateVideoLayer(spec: LayerSpec): Boolean =
            ClusterHubRuntime.updateExternalLayer(spec, Binder.getCallingUid())

        override fun closeVideoLayer(layerId: String) {
            ClusterHubRuntime.closeExternalLayer(layerId, Binder.getCallingUid())
        }

        override fun listVideoLayersJson(): String =
            ClusterHubRuntime.videoManager.listLayersJson()
    }

    override fun onCreate() {
        super.onCreate()
        // 不在提升前台服务之前扫描主题、导入素材或启动网络模块。
        try {
            startForegroundNotification()
            foreground = true
            ClusterPower.foregroundResult(null)
            scope.launch {
                ClusterHubRuntime.monitorInstrumentUsb { message ->
                    try {
                        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
                    } catch (e: RuntimeException) {
                        Log.w("ClusterDiagnostics", "无法显示 USB 低速提示", e)
                    }
                }
            }
        } catch (e: RuntimeException) {
            recordFailure("系统未允许前台服务", e)
            stopSelf()
            ClusterPower.foregroundResult(e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground) return START_NOT_STICKY
        val automatic = intent == null || intent.action == ClusterPower.AUTO_START
        if (!automatic) {
            explicitStart = true
            ClusterHubRuntime.setPowerStandby(false)
        }
        // 过期的自动请求不能停掉用户刚手动启动或已经绑定的服务。
        if (ClusterHubRuntime.serviceRunning || startup?.isActive == true) return START_STICKY
        if (automatic && !ClusterPower.canStart(this)) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        explicitStart = !automatic
        val reason = when {
            intent == null -> "系统重建"
            automatic -> "自动启动"
            else -> "主动启动"
        }
        startup = scope.launch {
            for ((attempt, wait) in PowerCycle.retryDelaysMs.withIndex()) {
                delay(wait)
                if (!explicitStart && !ClusterPower.canStart(applicationContext)) break
                try {
                    withContext(Dispatchers.IO) { ClusterHubRuntime.init(applicationContext) }
                    if (!explicitStart && !ClusterPower.canStart(applicationContext)) break
                    ClusterHubRuntime.startServices()
                    if (ClusterHubRuntime.serviceRunning) {
                        BootDiagnostics.record(applicationContext, "$reason · 前台服务已就绪，等待仪表连接")
                    }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    recordFailure("初始化第 ${attempt + 1} 次失败", e)
                }
            }
            if (!ClusterHubRuntime.serviceRunning) stopSelf()
        }
        return START_STICKY
    }

    private fun recordFailure(stage: String, error: Exception) {
        Log.w("ClusterBoot", stage, error)
        BootDiagnostics.record(applicationContext, "$stage · ${error.javaClass.simpleName}")
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (!foreground) return null
        // 直接绑定的外部应用可能先于启动请求到达，交付 Binder 前须保证视频层可用。
        try {
            ClusterHubRuntime.init(applicationContext)
            ClusterHubRuntime.startServices()
        } catch (e: Exception) {
            recordFailure("外部绑定初始化失败", e)
            return null
        }
        return when (intent?.action) {
            ClusterHubConstants.ACTION_DATA_SERVICE -> dataBinder
            ClusterHubConstants.ACTION_VIDEO_SERVICE -> videoBinder
            else -> dataBinder
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (ClusterHubRuntime.runtimeReady && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            ClusterHubRuntime.compositor.trimMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (ClusterHubRuntime.runtimeReady) ClusterHubRuntime.compositor.trimMemory()
    }

    override fun onDestroy() {
        scope.cancel()
        if (ClusterHubRuntime.serviceRunning) ClusterHubRuntime.stopServices()
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val chId = "wuling_cluster_hub_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(chId, "五菱仪表聚合基座", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, chId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("五菱仪表基座运行中")
            .setContentText("监听 ${clusterPort(10010)}/${clusterPort(10011)} · 开放视频合成(${clusterPort(10020)}/AIDL)与数据总线(${clusterPort(10021)}/AIDL)")
            .setSmallIcon(R.drawable.ic_stat_cluster)
            .setOngoing(true)
            .build()
        startForeground(1001, notif)
    }
}
