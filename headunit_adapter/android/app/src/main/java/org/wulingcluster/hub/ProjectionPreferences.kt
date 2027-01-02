package org.wulingcluster.hub

import android.content.Context
import android.content.SharedPreferences
import org.wulingcluster.protocol.ClusterOutputMode
import org.wulingcluster.renderer.ClusterCompositorEngine
import org.wulingcluster.renderer.JpegBudgetController

/** 投屏偏好与系统是否开机启动服务相互独立。不要把连接中断时的开关状态写成用户偏好。 */
internal class ProjectionPreferences(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("cluster_projection", Context.MODE_PRIVATE))

    companion object {
        const val DEFAULT_DRAW_FPS = ClusterCompositorEngine.DEFAULT_DRAW_FPS
        const val MIN_TARGET_FPS = ClusterCompositorEngine.MIN_DYNAMIC_FPS
        const val MIN_MANUAL_QUALITY = 55
        private const val TARGET_FPS = "target_fps"
        private const val FIXED_DRAW_FPS = "fixed_draw_fps"
        private const val MANUAL_QUALITY = "manual_jpeg_quality"
        private const val USE_MANUAL = "use_manual_jpeg_quality"

        fun validDrawRate(value: Int) = value == 0 || value == 30 || value == 60
    }

    val targetFps: Int
        get() = (prefs.all[TARGET_FPS] as? Int)
            ?.takeIf { it in MIN_TARGET_FPS..ClusterCompositorEngine.MAX_DYNAMIC_FPS }
            ?: ClusterCompositorEngine.DEFAULT_DYNAMIC_FPS

    // 自动模式和固定绘制分别保存，切换模式不改变用户设置的自动上限。
    val fixedDrawFps: Int
        get() = (prefs.all[FIXED_DRAW_FPS] as? Int)?.takeIf { validDrawRate(it) } ?: DEFAULT_DRAW_FPS

    var fullRangeJpeg: Boolean
        get() = prefs.all["full_range_jpeg"] as? Boolean ?: true
        set(value) {
            prefs.edit().putBoolean("full_range_jpeg", value).apply()
        }

    var h264OverlayEnabled: Boolean
        get() = prefs.all["h264_overlay_enabled"] as? Boolean ?: false
        set(value) {
            prefs.edit().putBoolean("h264_overlay_enabled", value).apply()
        }

    val manualJpegQuality: Int
        get() = (prefs.all[MANUAL_QUALITY] as? Int)
            ?.takeIf { it in MIN_MANUAL_QUALITY..JpegBudgetController.MAX_QUALITY }
            ?: JpegBudgetController.DEFAULT_QUALITY

    val jpegQuality: Int
        get() = if (prefs.all[USE_MANUAL] == true) manualJpegQuality else ClusterCompositorEngine.AUTO_JPEG_QUALITY

    // 切回自动时保留上次手动值，方便下次切换。
    fun saveEncoding(targetFps: Int, jpegQuality: Int, fixedDrawFps: Int = this.fixedDrawFps) {
        val manual = jpegQuality != ClusterCompositorEngine.AUTO_JPEG_QUALITY
        val edit = prefs.edit().putInt(TARGET_FPS, targetFps.coerceAtLeast(MIN_TARGET_FPS))
            .putInt(FIXED_DRAW_FPS, fixedDrawFps.takeIf { validDrawRate(it) } ?: DEFAULT_DRAW_FPS)
            .putBoolean(USE_MANUAL, manual)
        if (manual) edit.putInt(MANUAL_QUALITY, jpegQuality)
        edit.apply()
    }

    val restoreProjection get() = prefs.getBoolean("restore_projection", true)
    val restoreSplash get() = prefs.getBoolean("restore_splash", true)

    fun setRestoration(enabled: Boolean, splash: Boolean) {
        prefs.edit().putBoolean("restore_projection", enabled).putBoolean("restore_splash", splash).apply()
    }

    val pagingAutoResume get() = prefs.getBoolean("paging_auto_resume", false)
    val pagingGestureResume get() = prefs.getBoolean("paging_gesture_resume", true)

    fun setPagingRecovery(autoResume: Boolean, gestureResume: Boolean) {
        prefs.edit()
            .putBoolean("paging_auto_resume", autoResume)
            .putBoolean("paging_gesture_resume", gestureResume)
            .apply()
    }

    var outputMode: ClusterOutputMode
        get() {
            val saved = prefs.getString("output_mode", null)
            return ClusterOutputMode.entries.firstOrNull { it.name == saved } ?: ClusterOutputMode.FULL_THEME
        }
        set(value) {
            prefs.edit().putString("output_mode", value.name).apply()
        }
}
