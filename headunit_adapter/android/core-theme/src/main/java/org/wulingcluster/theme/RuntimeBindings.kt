package org.wulingcluster.theme

import java.util.Calendar
import java.util.Locale
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/** Only the host publishes values. Themes have no reflection, command or filesystem access. */
object ThemeRuntimeSource {
    @Volatile var provider: (() -> Map<String, Any?>)? = null
}

internal val String.isNavBinding get() = startsWith("nav.") || startsWith("nav:")
internal val String.isRuntimeBinding get() = startsWith("app.") || startsWith("app:") ||
    startsWith("system.") || startsWith("media.online.")
internal val String.isExtraMedia get() = (startsWith("media.") && !startsWith("media.online.")) || startsWith("media:")
internal val String.isBayBinding get() = startsWith("media:bay.") || this == "bay.currentPage" || this == "alert.takeover"
internal val String.isAlertBinding get() = startsWith("alert.") || isBayBinding
internal val String.isMediaBinding get() = startsWith("media_") || isExtraMedia || isBayBinding

internal object RuntimeBindings {
    val names = mapOf(
        "app.port10010Connected" to "控制与图像通道在线",
        "app.port10011Connected" to "仪表数据通道在线",
        "app.instrumentPage" to "原车当前页号（帧头）",
        "app.previousThemeId" to "上一主题 ID",
        "app.showAllIconsPreview" to "全灯预览开关",
        "app.fullWidthNavPreview" to "全宽导航预览",
        "app.navPreviewActive" to "导航预览中",
        "app.running" to "基座服务运行中",
        "app.vehicleFresh" to "仪表数据新鲜",
        "app.animDone" to "仪表动画完成",
        "app.allowDisp" to "允许投屏",
        "app.sessionReady" to "投屏会话就绪",
        "app.dispMode" to "仪表显示模式",
        "app.sentFrames" to "累计发送帧数",
        "app.clusterDecodedFrames" to "仪表累计解码帧数",
        "app.clusterErrFrames" to "仪表错误帧数",
        "app.rejectedSession" to "拒绝会话码",
        "app.restartSupport" to "重启标记支持状态",
        "app.lastFrameKb" to "最近帧大小KB",
        "app.outputFps" to "输出帧率",
        "app.device.modelId" to "识别车型",
        "app.device.displayName" to "车型名称",
        "app.device.detectedBy" to "识别来源",
        "app.device.swVersion" to "仪表软件版本",
        "app.device.screenWidth" to "屏幕宽度",
        "app.device.screenHeight" to "屏幕高度",
        "app.device.caps" to "设备能力位图",
        "app.cpuPercent" to "进程CPU百分比",
        "app.vehicleHz" to "车况输入频率",
        "app.drawFps" to "绘制帧率",
        "app.sendFps" to "发送帧率",
        "app.previewFps" to "预览帧率",
        "app.gcCount" to "垃圾回收次数",
        "app.drawMs" to "绘制耗时ms",
        "app.convertMs" to "转换耗时ms",
        "app.encodeMs" to "编码耗时ms",
        "app.writeMs" to "写入耗时ms",
        "app.longestWriteMs" to "最长写入ms",
        "app.pingCount" to "保活次数",
        "app.restartFrames" to "重启标记帧",
        "app.patchFrames" to "补丁帧",
        "app.partialFrames" to "局部帧",
        "app.candidateStrips" to "候选条带",
        "app.encodedStrips" to "编码条带",
        "app.skippedFrames" to "跳过帧数",
        "app.windowMs" to "统计窗口ms",
        "app.frameP95Ms" to "帧耗时P95ms",
        "app.writeP95Ms" to "写入P95ms",
        "app.framePeakMs" to "帧峰值ms",
        "app.previewPeakMs" to "预览峰值ms",
        "app.heapMiB" to "堆内存MiB",
        "app.retries" to "重试次数",
        "app.encodeFailures" to "编码失败数",
        "app.navWaitMs" to "导航等待ms",
        "app.navOverdueMs" to "导航超期ms",
        "app.coalesced" to "合并次数",
        "app.navPeakQueued" to "导航排队峰值",
        "app.navOldestMs" to "导航最早排队ms",
        "app.replaced" to "替换次数",
        "app.loadTier" to "降载等级",
        "app.confirmedHz" to "确认频率",
        "app.encodes" to "编码次数",
        "app.qualityLimit" to "质量上限",
        "app.sentQuality" to "发送质量",
        "app.protectedBlocks" to "清晰保护块数或回退码",
        "app.frameLimit" to "帧限制",
        "app.confirmation.criticalP95Ms" to "关键确认P95ms",
        "app.confirmation.criticalP99Ms" to "关键确认P99ms",
        "app.confirmation.turnP95Ms" to "转向确认P95ms",
        "app.confirmation.turnP99Ms" to "转向确认P99ms",
        "app.confirmation.criticalSamples" to "关键确认样本",
        "app.confirmation.turnSamples" to "转向确认样本",
        "app.confirmation.latestMs" to "最近确认ms",
        "app.confirmation.lastAtMs" to "最近确认时间戳",
        "app.confirmation.total" to "累计确认数",
        "app.confirmation.paced" to "确认节流",
        "app.confirmation.outstanding" to "待确认数",
        "app.confirmation.waitingMs" to "待确认时间ms",
        "app.confirmation.lastBytes" to "最近确认字节数",
        "app.confirmation.timeouts" to "确认超时次数",
        "app.confirmation.rejects" to "拒收次数",
        "app.delivery.criticalP95Ms" to "关键送达P95ms",
        "app.delivery.criticalP99Ms" to "关键送达P99ms",
        "app.delivery.criticalSamples" to "关键送达样本",
        "app.delivery.criticalMissed" to "关键送达缺失",
        "app.delivery.turnP95Ms" to "转向送达P95ms",
        "app.delivery.turnP99Ms" to "转向送达P99ms",
        "app.delivery.turnSamples" to "转向送达样本",
        "app.delivery.turnMissed" to "转向送达缺失",
        "app.delivery.ackP95Ms" to "回执P95ms",
        "app.delivery.ackSamples" to "回执样本",
        "app.delivery.sendFailures" to "发送失败",
        "app.delivery.inputGapPeakMs" to "输入间隔峰值ms",
        "media.online.permissionGranted" to "音乐权限已授权",
        "media.online.usingStandard" to "标准媒体会话",
        "media.online.usingVendor" to "厂商媒体会话",
        "media.online.phase" to "歌词匹配状态",
        "media.online.provider" to "歌词来源",
        "app.colorTone" to "主题色调",
        "app.followVehicleDayNight" to "跟随车辆日夜",
        "app.manualDayMode" to "手动日间",
        "app.subPanelMode" to "副舱模式",
        "app.inspectAll45Lamps" to "全灯检查",
        "app.version" to "版本名称",
        "app.versionCode" to "版本编号",
        "app.outputMode" to "输出模式",
        "app.targetSelection" to "车型选择",
        "app.amapProtocol" to "高德协议设置",
        "app.themeId" to "当前主题ID",
        "app.themeName" to "当前主题名称",
        "app.themeCount" to "可用主题数",
        "app.startOnBoot" to "开机启动",
        "app.persistEnabled" to "上电恢复投屏",
        "app.restoreSplash" to "恢复启动画面",
        "app.pagingAutoResume" to "五秒自动恢复",
        "app.pagingGestureResume" to "五连翻恢复",
        "app.widgetsAboveVideo" to "组件置于视频上方",
        "app.safetyOverlay" to "安全图层",
        "app.whitelistEnabled" to "白名单限制",
        "app.allowedCount" to "允许应用数量",
        "app.videoLayers" to "视频图层数",
        "app.subscribers" to "数据订阅数",
        "app.webClients" to "网页连接数",
        "app.panelOrder" to "副舱顺序",
        "app.panelDisabled" to "停用副舱",
        "app.androidVersion" to "安卓版本",
        "app.androidApi" to "安卓API级别",
        "media.source_package" to "音乐来源包名",
        "media.source_epoch" to "音乐来源代次",
        "media.track_revision" to "曲目版本",
        "media.sequence" to "媒体序号",
        "media.playback_state" to "原始播放状态",
        "media.playback_speed" to "播放倍速",
        "media.captured_ms" to "进度采样时间戳",
        "media.cover_revision" to "封面版本",
        "media.lyrics_revision" to "歌词版本",
        "media.bridge_available" to "音乐桥可用",
        "media.unavailable_reason" to "音乐不可用原因",
        "media.has_cover" to "存在封面",
        "media.has_lyrics" to "存在歌词",
        "media.lyric_count" to "歌词行数",
        "media.lyric_index" to "当前歌词行号从1开始",
        "media.lyric_start_ms" to "本句开始毫秒",
        "media.lyric_end_ms" to "本句结束毫秒",
        "media.lyric_progress" to "本句进度百分比",
        "media.remaining_ms" to "剩余毫秒",
        "system.date" to "系统日期",
        "system.time" to "系统时间",
        "system.weekday_text" to "星期",
        "system.year" to "系统年份",
        "system.month" to "系统月份",
        "system.day" to "系统日",
        "system.weekday" to "星期数周一为1",
        "system.hour" to "系统时",
        "system.minute" to "系统分",
        "system.second" to "系统秒",
        "system.timestamp_ms" to "系统时间戳毫秒",
        "system.timezone" to "系统时区",
    ) + mapOf(
        "alert.active" to "当前有关键故障或胎压告警",
        "alert.level" to "告警等级（0 正常、1 胎压、2 关键故障）",
        "alert.type" to "最高告警类型（none / tire / critical）",
        "alert.title" to "当前告警标题",
        "alert.message" to "全部告警内容",
        "alert.summary" to "副舱告警简述",
        "alert.count" to "告警项数（胎压合计一项）",
        "alert.takeover" to "告警正在抢占副舱",
        "bay.currentPage" to "副舱实际页面（music / trip / tires / faults）",
    ) + (0..9).associate { "alert.item.$it" to "告警明细第 ${it + 1} 项" }
    val numeric = (names.keys - setOf(
        "app.previousThemeId", "app.sentFrames", "app.clusterDecodedFrames", "app.restartSupport", "app.device.modelId",
        "app.device.displayName", "app.device.detectedBy", "app.device.swVersion", "app.confirmation.lastAtMs",
        "app.confirmation.total", "media.online.phase", "media.online.provider", "app.colorTone",
        "app.subPanelMode", "app.version", "app.outputMode", "app.targetSelection",
        "app.amapProtocol", "app.themeId", "app.themeName", "app.panelOrder",
        "app.panelDisabled", "app.androidVersion", "media.source_package", "media.source_epoch",
        "media.track_revision", "media.sequence", "media.captured_ms", "media.cover_revision",
        "media.lyrics_revision", "media.unavailable_reason", "system.date", "system.time",
        "system.weekday_text", "system.timestamp_ms", "system.timezone",
        "alert.type", "alert.title", "alert.message", "alert.summary", "bay.currentPage",
    )).filterNot { it.startsWith("alert.item.") }
    val conditions = mapOf(
        "app:ready" to "投屏会话就绪", "app:fresh" to "仪表数据新鲜",
        "app:video" to "控制与图像通道已连接",
        "app:connected" to "仪表数据通道已连接", "app:display" to "仪表允许投屏",
        "media:playing" to "正在播放音乐", "media:track" to "有曲目",
        "media:lyrics" to "有同步歌词", "media:cover" to "有封面",
        "media:bridge" to "音乐桥可用",
        "media:bay.music" to "智能副舱显示音乐",
        "media:bay.trip" to "智能副舱显示行程",
        "media:bay.tires" to "智能副舱显示胎压或胎压告警",
        "media:bay.faults" to "智能副舱显示关键故障详情",
        "media:bay.reminder" to "智能副舱显示未解除的告警提醒",
    )

    fun sample(wallTime: Long = System.currentTimeMillis()): Map<String, Any?> = buildMap {
        ThemeRuntimeSource.provider?.let { provider -> runCatching { provider() }.getOrNull()?.let { putAll(it) } }
        val c = Calendar.getInstance().apply { timeInMillis = wallTime }
        val weekday = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1
        put("system.date", String.format(Locale.ROOT, "%tF", c))
        put("system.time", String.format(Locale.ROOT, "%tT", c))
        put("system.weekday_text", "星期" + "一二三四五六日"[weekday - 1])
        put("system.year", c.get(Calendar.YEAR))
        put("system.month", c.get(Calendar.MONTH) + 1)
        put("system.day", c.get(Calendar.DAY_OF_MONTH))
        put("system.weekday", weekday)
        put("system.hour", c.get(Calendar.HOUR_OF_DAY))
        put("system.minute", c.get(Calendar.MINUTE))
        put("system.second", c.get(Calendar.SECOND))
        put("system.timestamp_ms", wallTime)
        put("system.timezone", c.timeZone.id)
    }
}

/** Immutable per-scene snapshot. Keep a previous snapshot for gauges and incremental damage. */
internal class BindingFrame(
    val nav: ClusterNavSnapshot = ClusterNavSnapshot.EMPTY,
    private val now: Long = 0,
    private val music: L31MusicRenderState? = null,
    val runtime: Map<String, Any?> = emptyMap(),
    val selectedBay: L31RightBayMode? = null,
    val alerts: AlertSnapshot = AlertSnapshot.unavailable,
) {
    private val track = music?.snapshot
    private val hasTrack = track?.hasTrack == true
    private val duration = track?.durationMs?.takeIf { it > 0 && hasTrack }
    private val position = if (hasTrack) track!!.estimatePositionMs(now).coerceAtMost(duration ?: Long.MAX_VALUE) else 0
    private val lines get() = music?.lyrics.orEmpty()
    private val lineIndex by lazy(LazyThreadSafetyMode.NONE) {
        if (hasTrack) lines.indexOfLast { it.timeMs <= position } else -1
    }
    private val lineStart get() = lines.getOrNull(lineIndex)?.timeMs
    private val lineEnd get() = if (lineIndex < 0) null else lines.getOrNull(lineIndex + 1)?.timeMs ?: duration

    private fun value(key: String): Any? = when (key) {
        "media.source_package" -> track?.sourcePkg
        "media.source_epoch" -> track?.sourceEpoch
        "media.track_revision" -> track?.trackRevision
        "media.sequence" -> track?.seq
        "media.playback_state" -> track?.playbackState
        "media.playback_speed" -> track?.playbackSpeed?.takeIf { hasTrack && it.isFinite() }
        "media.captured_ms" -> track?.positionCapturedElapsedMs?.takeIf { hasTrack }
        "media.cover_revision" -> track?.coverRevision
        "media.lyrics_revision" -> track?.lyricsRevision
        "media.bridge_available" -> track?.bridgeAvailable
        "media.unavailable_reason" -> track?.unavailableReason
        "media.has_cover" -> hasTrack && music?.coverBitmap?.isRecycled == false
        "media.has_lyrics" -> hasTrack && lines.isNotEmpty()
        "media.lyric_count" -> lines.size.takeIf { hasTrack }
        "media.lyric_index" -> (lineIndex + 1).takeIf { it > 0 }
        "media.lyric_start_ms" -> lineStart
        "media.lyric_end_ms" -> lineEnd
        "media.lyric_progress" -> {
            val start = lineStart
            val end = lineEnd
            if (start != null && end != null && end > start)
                (100f * (position - start) / (end - start)).coerceIn(0f, 100f) else null
        }
        "media.remaining_ms" -> duration?.minus(position)
        else -> if (key.isAlertBinding) alerts.value(key, selectedBay) else runtime[key]
    }

    fun number(key: String): Float? {
        if (key.isNavBinding) return NavBindingSignals.number(key, nav, now)
        if (key !in Signals.numericKeys) return null
        return when (val v = value(key)) {
            is Boolean -> if (v) 1f else 0f
            is Number -> v.toFloat().takeIf { it.isFinite() }
            else -> null
        }
    }
    fun text(key: String): String? {
        if (key.isNavBinding) return NavBindingSignals.text(key, nav, now)
        if (key !in RuntimeBindings.names) return null
        return when (val v = value(key)) {
            is Boolean -> if (v) "1" else "0"
            is Float -> if (v.isFinite()) v.toString() else "—"
            else -> v?.toString()?.takeIf { it.isNotBlank() } ?: "—"
        }
    }
    fun matches(rule: String) = when (rule) {
        "app:ready" -> runtime["app.sessionReady"] == true
        "app:fresh" -> runtime["app.vehicleFresh"] == true
        "app:connected" -> runtime["app.port10011Connected"] == true
        "app:video" -> runtime["app.port10010Connected"] == true
        "app:display" -> runtime["app.allowDisp"] == true
        "media:playing" -> ThemeMediaState.playing
        "media:track" -> hasTrack
        "media:bay.music" -> selectedBay == L31RightBayMode.MUSIC
        "media:bay.trip" -> selectedBay == L31RightBayMode.TRIP
        "media:bay.tires", "media:bay.faults", "media:bay.reminder" -> alerts.matches(rule, selectedBay)
        "media:lyrics" -> value("media.has_lyrics") == true
        "media:cover" -> value("media.has_cover") == true
        "media:bridge" -> track?.bridgeAvailable == true
        else -> NavBindingSignals.matches(rule, nav, now)
    }

    companion object {
        val empty = BindingFrame()
        private val local = ThreadLocal<BindingFrame>()
        var current: BindingFrame
            get() = local.get() ?: empty
            set(value) = local.set(value)

        fun preview(
            theme: ThemePackage, nav: ClusterNavSnapshot?, now: Long, music: L31MusicRenderState?,
            state: StandardVehicleState? = null, prefs: L31VisualPrefs = L31VisualPrefs(),
        ) {
            current = BindingFrame(nav ?: ClusterNavSnapshot.EMPTY, now, music,
                if (theme.usesRuntimeBindings) RuntimeBindings.sample() else emptyMap(),
                if (theme.usesNavBay && state != null) L31AuroraWingLogic.selectedBay(state, prefs, music) else null,
                AlertSnapshot.read(state))
            if (theme.usesMusicWidgets || theme.usesMediaAmbient || theme.usesMediaCover) {
                if (music != null) ThemeMediaState.update(music, now) else ThemeMediaState.reset()
            }
        }
    }
}
