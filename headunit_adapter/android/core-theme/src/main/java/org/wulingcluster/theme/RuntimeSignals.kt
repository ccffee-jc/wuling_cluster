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
        ).let { it + (org.wulingcluster.sdk.ClusterLampLabels.names.keys - it.toSet()) }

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
            else -> org.wulingcluster.sdk.ClusterLampLabels.names[key] ?: key.take(4).uppercase(Locale.ROOT)
        }

    /** 当前只输出一个灯名；无灯返回空串（主题端不占位）。 */
    fun primaryLamp(s: StandardVehicleState): String =
        LAMP_PRIORITY.firstOrNull { s.hasLamp(it) }?.let(::lampLabel) ?: ""

    /** 原厂大小写是两种驾驶模式。旧主题的多字符别名也保留。 */
    fun driveModeText(raw: String, modelId: String? = null): String {
        val mode = raw.trim()
        if (mode.uppercase(Locale.ROOT) in listOf("EP", "E+", "ECO+", "ECON+")) return "经济+"
        val resolved = DriveModeDisplay.resolve(mode, modelId)
        return if (modelId == null && mode != "P" && resolved == DriveModeDisplay.UNKNOWN)
            DriveModeDisplay.STANDARD.label else resolved.label
    }

    // XG10 pkt10 灯字。仅已识别的故障告警，不把 READY、转向、开门、安全带等状态计作故障。
    // W1: 12V、制动红/黄、EPB/AVH 故障、限功、绝缘、EVP、EPS、胎压、ABS。
    private const val FAULT_W1 = 0xFFAE_4000L
    // W2: 热失控、电机过热、整车、气囊、发动机、机油、水温、颗粒捕捉器、变速器。
    private const val FAULT_W2 = 0x0001_F00FL

    private fun words(w1: Long, w2: Long): String =
        "W1=0x${w1.toString(16).uppercase(Locale.ROOT)} W2=0x${w2.toString(16).uppercase(Locale.ROOT)}"

    fun lampWords(s: StandardVehicleState): String = words(s.lampWord1, s.lampWord2)

    /** 故障灯位图，保留原始位号，不代表诊断故障码（DTC）。 */
    fun faultCodes(s: StandardVehicleState): String = words(s.lampWord1 and FAULT_W1, s.lampWord2 and FAULT_W2)

    /** 条件绑定使用经驻车充电判断的告警，诊断位图 faultCodes 仍输出实际亮灯。 */
    fun faultActive(s: StandardVehicleState): Float {
        val check = VehicleAlerts.chargingCheckMask(s)
        val w1 = s.lampWord1 and FAULT_W1 and (check and VehicleAlerts.BATTERY_W1).inv()
        val w2 = s.lampWord2 and FAULT_W2 and (check and (VehicleAlerts.ENGINE_W2 or VehicleAlerts.OIL_W2)).inv()
        return if (w1 != 0L || w2 != 0L) 1f else 0f
    }
}

/** One immutable signal projection. Retain the old numeric values for incremental gauge damage. */
internal class MediaValues(
    val version: Long = Long.MIN_VALUE,
    val hasTrack: Boolean = false,
    val playing: Boolean = false,
    val title: String = "--",
    val artist: String = "--",
    val stateText: String = "无音乐",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val progress: Float = 0f,
    val positionText: String = "--:--",
    val remainingText: String = "--:--",
    val durationText: String = "--:--",
    val lyrics: LyricWindow = LyricWindow.EMPTY,
    val coverBitmap: Bitmap? = null,
    val coverRevision: Long = 0L,
    val coverSource: Bitmap? = null,
) {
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
            else -> LyricBindings.offset(key)?.let { lyrics.text(it) }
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
}

/** Conditions, text and gauges share a snapshot. UI previews must never overwrite the compositor. */
object ThemeMediaState {
    internal val empty = MediaValues()
    private val local = ThreadLocal<MediaValues>()
    internal var current: MediaValues
        get() = local.get() ?: empty
        set(value) { local.set(value) }

    val version: Long get() = current.version
    val hasTrack: Boolean get() = current.hasTrack
    val playing: Boolean get() = current.playing
    val title: String get() = current.title
    val artist: String get() = current.artist
    val stateText: String get() = current.stateText
    val positionMs: Long get() = current.positionMs
    val durationMs: Long get() = current.durationMs
    val progress: Float get() = current.progress
    val positionText: String get() = current.positionText
    val remainingText: String get() = current.remainingText
    val durationText: String get() = current.durationText
    val lyricPrev: String get() = current.lyrics.text(-1)
    val lyricCurrent: String get() = current.lyrics.text(0)
    val lyricNext: String get() = current.lyrics.text(1)
    val coverBitmap: Bitmap? get() = current.coverBitmap
    val coverRevision: Long get() = current.coverRevision

    fun reset() = local.remove()
    fun text(key: String): String? = current.text(key)
    fun number(key: String): Float? = current.number(key)

    /** 写入最新音乐快照；返回可见内容是否变化（版本变化但画面内容相同返回 false）。 */
    fun update(render: L31MusicRenderState, nowElapsedMs: Long): Boolean =
        update(render, nowElapsedMs, copyCover = true)

    internal fun update(render: L31MusicRenderState, nowElapsedMs: Long, copyCover: Boolean): Boolean {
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
        val old = current
        val lyrics = old.lyrics.select(render, pos)
        val t = if (has) snap.title.ifBlank { "--" } else "--"
        val ar = if (has) snap.artist.ifBlank { "--" } else "--"
        // Reuse the formatted labels until the displayed second changes.
        val posTxt = when {
            !has -> "--:--"
            old.hasTrack && pos / 1000L == old.positionMs / 1000L -> old.positionText
            else -> mmss(pos)
        }
        val remTxt = when {
            !has || dur == 0L -> "--:--"
            old.durationMs > 0 && (dur - pos) / 1000L == (old.durationMs - old.positionMs) / 1000L -> old.remainingText
            else -> "-" + mmss(dur - pos)
        }
        val durTxt = when {
            !has || dur == 0L -> "--:--"
            dur == old.durationMs -> old.durationText
            else -> mmss(dur)
        }
        val source = if (copyCover && has) render.coverBitmap?.takeUnless { it.isRecycled } else null
        val revision = if (source != null) render.coverRevision else 0L
        val coverChanged = source !== old.coverSource || revision != old.coverRevision
        val copy = if (!coverChanged) old.coverBitmap else source?.let {
            runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()?.takeUnless { it.isRecycled }
        }
        val changed = has != old.hasTrack || isPlaying != old.playing || t != old.title || ar != old.artist ||
            state != old.stateText || pos != old.positionMs || dur != old.durationMs ||
            lyrics !== old.lyrics || coverChanged
        if (changed || render.stateVersion != old.version) {
            current = MediaValues(
                version = render.stateVersion, hasTrack = has, playing = isPlaying,
                title = t, artist = ar, stateText = state, positionMs = pos, durationMs = dur,
                progress = prog, positionText = posTxt, remainingText = remTxt, durationText = durTxt,
                lyrics = lyrics,
                coverBitmap = copy, coverRevision = revision, coverSource = source,
            )
        }
        return changed
    }

    private fun mmss(ms: Long): String {
        val totalSec = ms.coerceAtLeast(0L) / 1000L
        return "%d:%02d".format(Locale.ROOT, totalSec / 60L, totalSec % 60L)
    }
}
