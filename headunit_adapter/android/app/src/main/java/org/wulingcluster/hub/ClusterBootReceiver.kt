package org.wulingcluster.hub

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

// 系统开机广播与受 DEVICE_POWER 保护的车机广播使用不同入口，共用一个开关。
class ClusterBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ClusterPower.receive(this, context, intent.action)
    }

    companion object {
        // 由系统持久保存组件状态。关闭时不再由开机广播唤醒整个 Application。
        fun isEnabled(context: Context): Boolean {
            val state = context.packageManager.getComponentEnabledSetting(
                ComponentName(context, ClusterBootReceiver::class.java),
            )
            return state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
                state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }

        private fun update(context: Context, type: Class<*>, enabled: Boolean) {
            val name = ComponentName(context, type)
            val pm = context.packageManager
            val desired = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (pm.getComponentEnabledSetting(name) != desired) {
                pm.setComponentEnabledSetting(name, desired, PackageManager.DONT_KILL_APP)
            }
        }

        // 旧版只有系统接收器，升级后同步一次厂商接收器，保留原开关选择。
        fun syncVendor(context: Context) {
            try {
                update(context, ClusterPowerReceiver::class.java, isEnabled(context))
            } catch (e: RuntimeException) {
                BootDiagnostics.record(context, "同步车机唤醒开关失败 · ${e.javaClass.simpleName}")
            }
        }

        fun setEnabled(context: Context, enabled: Boolean) {
            update(context, ClusterBootReceiver::class.java, enabled)
            syncVendor(context)
            ClusterPower.preferenceChanged(enabled)
        }
    }
}

class ClusterPowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in PowerCycle.vendorActions) ClusterPower.receive(this, context, intent.action)
    }
}

internal fun startClusterHubService(context: Context, automatic: Boolean = false) {
    val request = Intent(context, ClusterHubService::class.java)
    if (automatic) request.action = ClusterPower.AUTO_START
    checkNotNull(context.startForegroundService(request)) {
        "未找到仪表服务"
    }
}

internal fun requestManualStart(context: Context) {
    try {
        startClusterHubService(context)
    } catch (e: RuntimeException) {
        BootDiagnostics.record(context, "手动启动服务失败 · ${e.javaClass.simpleName}")
    }
}
