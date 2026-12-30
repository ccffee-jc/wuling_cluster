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
import android.view.Surface
import org.wulingcluster.sdk.ClusterHubConstants
import org.wulingcluster.sdk.IClusterDataCallback
import org.wulingcluster.sdk.IClusterDataService
import org.wulingcluster.sdk.IClusterVideoService
import org.wulingcluster.sdk.LayerSpec
import org.wulingcluster.sdk.VideoChannel

/**
 * 常驻前台基座服务：
 * - 维持 10010/10011 双端口监听、30fps 合成推流与 10020/10021 本地开放端口
 * - 对外暴露 IClusterDataService（开放车况数据）与 IClusterVideoService（零拷贝 Surface 视频合成）
 */
class ClusterHubService : Service() {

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
        ClusterHubRuntime.init(applicationContext)
        startForegroundNotification()
        ClusterHubRuntime.startServices()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ClusterHubRuntime.startServices()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        ClusterHubRuntime.startServices()
        return when (intent?.action) {
            ClusterHubConstants.ACTION_DATA_SERVICE -> dataBinder
            ClusterHubConstants.ACTION_VIDEO_SERVICE -> videoBinder
            else -> dataBinder
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
            level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            ClusterHubRuntime.compositor.trimMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ClusterHubRuntime.compositor.trimMemory()
    }

    override fun onDestroy() {
        super.onDestroy()
        ClusterHubRuntime.stopServices()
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
