package org.wulingcluster.navmap.dji

import android.content.Context
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavMode

/**
 * 基于车机软件能力的准入判断（不硬编码车型 ID）：
 * - 静态准入：检测大疆/卓驭 NOHD 应用（`com.dji.autoivi`）是否已安装且启用；
 * - 来源隔离：当仅绑定第三方高德车机版 AIDL（未绑定原车 OEM 导航）时，不加载大疆路线文件；
 * - 新鲜度守卫：忽略超过最大行程窗口的残留旧路线文件，避免画出历史幽灵路线。
 */
internal object DjiNavMapEligibility {
    const val DJI_AUTOIVI_PACKAGE = "com.dji.autoivi"
    const val MAX_ROUTE_FILE_AGE_MS = 6L * 60L * 60L * 1000L

    fun interface PackageAvailability {
        fun isPackageEnabled(packageName: String): Boolean
    }

    @Suppress("DEPRECATION")
    fun androidPackageAvailability(context: Context): PackageAvailability {
        val pm = context.applicationContext.packageManager
        return PackageAvailability { pkg ->
            runCatching {
                val info = pm.getPackageInfo(pkg, 0)
                info.applicationInfo?.enabled == true
            }.getOrDefault(false)
        }
    }

    fun isDjiAppAvailable(checker: PackageAvailability): Boolean =
        checker.isPackageEnabled(DJI_AUTOIVI_PACKAGE)

    /**
     * 仅在导航态且非“纯独立高德 AIDL”场景下允许消费大疆路线。
     * - 原车 OEM 导航（`oemAidlBound == true`）或标准广播（`!aidlBound`）放行；
     * - 仅第三方高德 `com.autonavi.amapauto` AIDL 活跃（`aidlBound && !oemAidlBound`）时跳过。
     */
    fun shouldConsumeRouteForSnapshot(snapshot: ClusterNavSnapshot): Boolean {
        if (snapshot.mode != NavMode.NAVIGATING) return false
        if (snapshot.isDemo || snapshot.isSimulation) return false
        val diag = snapshot.diagnostics
        if (diag.aidlBound && !diag.oemAidlBound) return false
        return true
    }

    /** 校验磁盘路线文件的修改时间是否在有效窗口内，防止残留多日的历史文件被误画。 */
    fun isRouteFileFresh(fileModifiedMs: Long, nowWallMs: Long, maxAgeMs: Long = MAX_ROUTE_FILE_AGE_MS): Boolean {
        if (fileModifiedMs <= 0L) return false
        // 允许车机时钟轻微领先（最多 10 分钟），拒绝超过 maxAgeMs 的过期文件
        val ageMs = nowWallMs - fileModifiedMs
        return ageMs >= -600_000L && ageMs <= maxAgeMs
    }
}
