package org.wulingcluster.theme

import android.graphics.Bitmap
import java.util.Locale
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.StandardVehicleState

/**
 * 路线 A 运行时信号：
 * - [PrimaryLamp]：`vehicle.lamp_primary`，按优先级只输出当前最重要的一个灯名（如同时亮 READY/近光/示廓/AVH 只输出「近光」）。
 * - [driveModeText]：`vehicle.drive_mode`，纯中文四档（标准 / 经济 / 经济+ / 运动），不带英文与动力类型。
 */
object RuntimeSignals {
    /** 与音乐主题预览、signals_media_proposal.json 保持一致的灯语优先级。 */
    val LAMP_PRIORITY: List<String> =
        listOf(
            "turn_left", "turn_right",
            "tire_pressure", "epb_fault", "abs_fault", "airbag", "brake_system",
            "door_open", "hood_open", "trunk_open", "engine_fault", "eps_fault",
            "thermal_runaway", "insulated_fault", "soc_low", "power_limit",
            "high_beam", "front_fog", "rear_fog", "low_beam", "side_marker",
            "epb_work", "lam_off", "avh_work",
            "charging_status", "power_recycle", "hv_ready",
        )

    fun lampLabel(key: String): String =
        when (key) {
            "turn_left" -> "左转"
            "turn_right" -> "右转"
            "hv_ready" -> "READY"
            "low_beam" -> "近光"
            "high_beam" -> "远光"
            "side_marker" -> "示廓"
            "front_fog" -> "前雾"
            "rear_fog" -> "后雾"
            "lam_off" -> "车道"
            "door_open" -> "车门"
            "hood_open" -> "机盖"
            "trunk_open" -> "尾门"
            "antitheft" -> "防盗"
            "seat_belt" -> "主带"
            "seat_belt2" -> "副带"
            "airbag" -> "气囊"
            "epb_work" -> "P驻车"
            "epb_fault" -> "EPB"
            "avh_work" -> "AVH"
            "avh_fault" -> "AV!"
            "tire_pressure" -> "胎压"
            "eps_fault" -> "EPS"
            "esc_work" -> "ESC"
            "esc_off" -> "ESCF"
            "hdc" -> "HDC"
            "adas_collision" -> "FCW"
            "abs_fault" -> "ABS"
            "brake_system" -> "制动"
            "power_recycle" -> "回收"
            "charging_line" -> "枪连"
            "charging_status" -> "充电"
            "batt_heat" -> "加热"
            "soc_low" -> "低电"
            "batt_12v_fault" -> "12V"
            "thermal_runaway" -> "失控"
            "vehicle_fault" -> "整车"
            "insulated_fault" -> "绝缘"
            "power_limit" -> "限功"
            "motor_overheat" -> "电机"
            "evp_fault" -> "EVP"
            "water_overheat" -> "水温"
            "trans_mlf" -> "变速"
            "gpf_warn" -> "GPF"
            "engine_fault" -> "发故"
            "eng_oil_prs" -> "机油"
            else -> key.take(4).uppercase(Locale.ROOT)
        }

    /** 当前只输出一个灯名；无灯返回空串（主题端不占位）。 */
    fun primaryLamp(s: StandardVehicleState): String =
        LAMP_PRIORITY.firstOrNull { s.hasLamp(it) }?.let(::lampLabel) ?: ""

    /**
     * XG10 0x3B 为单字节 ASCII：N→标准、E→经济、S→运动。
     * 经济+ 的原始字符待实车抓包确认，这里先兼容常见的 EP / E+ / ECO+ / ECON+ 写法。
     */
    fun driveModeText(raw: String): String =
        when (raw.trim().uppercase(Locale.ROOT)) {
            "E" -> "经济"
            "S" -> "运动"
            "EP", "E+", "ECO+", "ECON+" -> "经济+"
            else -> "标准"
        }

    /** `vehicle.fault_codes`：故障位图 W1/W2 原始十六进制（与车辆信息页一致，无 DTC 解码）。 */
    fun faultCodes(s: StandardVehicleState): String =
        "W1=0x${java.lang.Long.toHexString(s.lampWord1).uppercase(Locale.ROOT)} W2=0x${java.lang.Long.toHexString(s.lampWord2).uppercase(Locale.ROOT)}"

    /** `vehicle.fault_active`：故障位图任一位置位为 1，供 `lt/gt` 条件切换高亮样式。 */
    fun faultActive(s: StandardVehicleState): Float =
        if (s.lampWord1 != 0L || s.lampWord2 != 0L) 1f else 0f
}

/**
 * `media.*` 信号的最新可渲染值。由 [ThemeCanvasRenderer.syncMusicSignals] 在渲染线程写入；
 * 可见性条件（如 `lt:media.playing:1`）与数值绑定读取同一份快照，保证同一帧一致。
 */
object ThemeMediaState {
    @Volatile var version: Long = Long.MIN_VALUE
        private set
    @Volatile var hasTrack: Boolean = false
        private set
    @Volatile var playing: Boolean = false
        private set
    @Volatile var title: String = "--"
        private set
    @Volatile var artist: String = "--"
        private set
    @Volatile var stateText: String = "无音乐"
        private set
    @Volatile var positionMs: Long = 0L
        private set
    @Volatile var durationMs: Long = 0L
        private set
    @Volatile var progress: Float = 0f
        private set
    @Volatile var positionText: String = "--:--"
        private set
    @Volatile var remainingText: String = "--:--"
        private set
    @Volatile var durationText: String = "--:--"
        private set
    @Volatile var lyricPrev: String = ""
        private set
    @Volatile var lyricCurrent: String = ""
        private set
    @Volatile var lyricNext: String = ""
        private set
    /** 当前曲目实时封面的副本（音乐桥会回收旧位图，这里保留独立副本供动态封面/氛围底图缓存使用）。 */
    @Volatile var coverBitmap: Bitmap? = null
        private set
    @Volatile var coverRevision: Long = 0L
        private set
    private var coverSource: Bitmap? = null

    fun reset() {
        version = Long.MIN_VALUE
        hasTrack = false
        playing = false
        title = "--"
        artist = "--"
        stateText = "无音乐"
        positionMs = 0L
        durationMs = 0L
        progress = 0f
        positionText = "--:--"
        remainingText = "--:--"
        durationText = "--:--"
        lyricPrev = ""
        lyricCurrent = ""
        lyricNext = ""
        coverBitmap = null
        coverRevision = 0L
        coverSource = null
    }

    /** 写入最新音乐快照；返回可见内容是否变化（版本变化但画面内容相同返回 false）。 */
    fun update(render: L31MusicRenderState, nowElapsedMs: Long): Boolean {
        val snap = render.snapshot
        val has = snap.hasTrack
        val dur = if (has) snap.durationMs.coerceAtLeast(0L) else 0L
        val pos = if (has) snap.estimatePositionMs(nowElapsedMs).coerceAtLeast(0L).let { if (dur > 0) it.coerceAtMost(dur) else it } else 0L
        val isPlaying = has && snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING
        val prog = if (dur > 0L) (pos.toDouble() * 100.0 / dur).toFloat().coerceIn(0f, 100f) else 0f
        val state =
            when {
                !has -> "无音乐"
                snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING -> "正在播放"
                snap.playbackState == L31MusicSnapshot.PLAYBACK_PAUSED -> "已暂停"
                snap.playbackState == L31MusicSnapshot.PLAYBACK_STOPPED -> "已停止"
                else -> "无音乐"
            }
        var p = ""
        var c = ""
        var n = ""
        if (has) {
            val lines = render.lyrics
            if (lines.isNotEmpty()) {
                val idx = lines.indexOfLast { it.timeMs <= pos }
                if (idx < 0) {
                    c = lines.first().text
                    n = lines.getOrNull(1)?.text ?: ""
                } else {
                    p = lines.getOrNull(idx - 1)?.text ?: ""
                    c = lines[idx].text
                    n = lines.getOrNull(idx + 1)?.text ?: ""
                }
            }
        }
        val t = if (has) snap.title.ifBlank { "--" } else "--"
        val ar = if (has) snap.artist.ifBlank { "--" } else "--"
        val posTxt = if (has) mmss(pos) else "--:--"
        val remTxt = if (has && dur > 0L) "-" + mmss((dur - pos).coerceAtLeast(0L)) else "--:--"
        val durTxt = if (has && dur > 0L) mmss(dur) else "--:--"

        val nextSource = if (has) render.coverBitmap?.takeIf { !it.isRecycled } else null
        val coverChanged =
            nextSource !== coverSource || (nextSource != null && render.coverRevision != coverRevision)
        if (coverChanged) {
            coverBitmap =
                if (nextSource != null) {
                    runCatching { nextSource.copy(Bitmap.Config.ARGB_8888, false) }
                        .getOrNull()
                        ?.takeIf { !it.isRecycled }
                } else null
            coverRevision = if (nextSource != null) render.coverRevision else 0L
            coverSource = nextSource
        }

        val changed =
            has != hasTrack || isPlaying != playing || t != title || ar != artist || state != stateText ||
                pos != positionMs || dur != durationMs || prog != progress || posTxt != positionText ||
                remTxt != remainingText || durTxt != durationText ||
                p != lyricPrev || c != lyricCurrent || n != lyricNext || coverChanged
        hasTrack = has
        playing = isPlaying
        title = t
        artist = ar
        stateText = state
        positionMs = pos
        durationMs = dur
        progress = prog
        positionText = posTxt
        remainingText = remTxt
        durationText = durTxt
        lyricPrev = p
        lyricCurrent = c
        lyricNext = n
        version = render.stateVersion
        return changed
    }

    fun text(key: String): String? =
        when (key) {
            "media_title" -> title
            "media_artist" -> artist
            "media_state" -> stateText
            "media_playing" -> if (playing) "1" else "0"
            "media_has_track" -> if (hasTrack) "1" else "0"
            "media_position_ms" -> positionMs.toString()
            "media_duration_ms" -> durationMs.toString()
            "media_progress" -> progress.roundToIntString()
            "media_position_text" -> positionText
            "media_remaining_text" -> remainingText
            "media_duration_text" -> durationText
            "media_lyric_prev" -> lyricPrev
            "media_lyric_current" -> lyricCurrent
            "media_lyric_next" -> lyricNext
            else -> null
        }

    fun number(key: String): Float? =
        when (key) {
            "media_playing" -> if (playing) 1f else 0f
            "media_has_track" -> if (hasTrack) 1f else 0f
            "media_position_ms" -> positionMs.toFloat()
            "media_duration_ms" -> durationMs.toFloat()
            "media_progress" -> progress
            else -> null
        }

    private fun Float.roundToIntString(): String = kotlin.math.round(this).toInt().toString()

    private fun mmss(ms: Long): String {
        val totalSec = ms.coerceAtLeast(0L) / 1000L
        return "%d:%02d".format(Locale.ROOT, totalSec / 60L, totalSec % 60L)
    }
}
