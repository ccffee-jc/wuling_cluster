package org.wulingcluster.theme

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavChannelSource
import org.wulingcluster.sdk.NavManeuverVectorData
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.NavTrafficLightData
import org.wulingcluster.sdk.NavTurnStatus

/** 渲染和脱敏诊断使用同一裁决逻辑，各自持有缓存，避免跨线程共享可变状态。 */
internal class NavDirectionResolver {
    private var lastVector: NavManeuverVectorData? = null
    private var normalized: NormalizedManeuverSet? = null
    private var lastIcon = -1
    private var lastLegacy = -1
    private var lastRound = -1
    private var decision: NavVisualGuidance? = null
    var revision = 0L
        private set

    fun clear() {
        lastVector = null
        normalized = null
        decision = null
    }

    /** 距离、位置、倒计时变化时复用已归一化的路口和裁决。 */
    fun resolve(snap: ClusterNavSnapshot, now: Long): NavVisualGuidance {
        val guide = snap.guide?.takeIf { it.expiresAtElapsedMs <= 0L || now < it.expiresAtElapsedMs }
        val vector = snap.maneuverVector?.takeIf {
            guide != null && guide.acceptsManeuverIcon(it.iconId) &&
                (it.routeEpoch == 0L || snap.routeEpoch == 0L || it.routeEpoch == snap.routeEpoch) &&
                (it.expiresAtElapsedMs <= 0L || now < it.expiresAtElapsedMs)
        }
        val changed = !F510sNavVisualGeometry.isSameManeuverCache(lastVector, vector)
        if (changed) normalized = F510sAmapNavVectorLogic.normalizeManeuverVector(vector)
        lastVector = vector
        val modern = guide?.newTurnIcon ?: -1
        val legacy = guide?.turnIcon ?: -1
        val round = guide?.roundAboutNum ?: 0
        val cached = decision
        if (!changed && cached != null && lastIcon == modern && lastLegacy == legacy && lastRound == round) {
            return cached
        }
        lastIcon = modern
        lastLegacy = legacy
        lastRound = round
        revision++
        return F510sNavVisualGeometry.resolveVisualGuidance(guide, normalized).also { decision = it }
    }
}

/** 只记录方向证据和裁决，禁写路名、坐标、目的地、原始报文。每条导航数据流独享一个实例。 */
class NavDirectionDiagnostics {
    private val resolver = NavDirectionResolver()
    private var lastRevision = -1L
    private var lastSource = NavChannelSource.NONE
    private var lastStatus = NavTurnStatus.MISSING
    private var lastPending: Int? = null
    private var lastRoute = -1L
    private var lastLine: String? = null

    fun onSnapshot(snapshot: ClusterNavSnapshot, nowElapsedMs: Long): String? {
        val guide = snapshot.guide
        if (snapshot.mode != NavMode.NAVIGATING || guide == null) {
            resolver.clear()
            lastLine = null
            return null
        }
        val visual = resolver.resolve(snapshot, nowElapsedMs)
        val status = snapshot.diagnostics.turnStatus
        val pending = snapshot.diagnostics.pendingVectorIcon
        if (resolver.revision == lastRevision && status == lastStatus && lastSource == guide.source &&
            lastPending == pending && lastRoute == snapshot.routeEpoch
        ) return null

        val geometry = F510sNavVisualGeometry
        val raw = snapshot.maneuverVector
        val reason = when {
            guide.expiresAtElapsedMs > 0L && nowElapsedMs >= guide.expiresAtElapsedMs -> "引导过期"
            !visual.trusted && geometry.guideGlyph(guide) != null -> "矢量冲突"
            !visual.trusted && guide.newTurnIcon <= 0 && guide.turnIcon <= 0 -> "无方向"
            !visual.trusted && geometry.knownGlyph(guide.newTurnIcon) == null &&
                geometry.knownGlyph(guide.turnIcon) == null -> "未知图标"
            !visual.trusted -> "图标冲突"
            guide.newTurnIcon > 0 && geometry.knownGlyph(guide.newTurnIcon) == null -> "旧版图标"
            visual.vector != null -> "矢量一致"
            pending != null || (raw != null && !guide.acceptsManeuverIcon(raw.iconId)) -> "矢量不匹配"
            raw != null -> "仅用图标"
            else -> "引导图标"
        }
        val line = "导航方向 ${guide.source}/$status icon=${guide.turnIcon} new=${guide.newTurnIcon} " +
            "vector=${raw?.iconId ?: "-"} pending=${pending ?: "-"} " +
            "glyph=${visual.glyph ?: "NEUTRAL"} $reason"
        val repeated = lastRoute == snapshot.routeEpoch && line == lastLine
        lastRevision = resolver.revision
        lastSource = guide.source
        lastStatus = status
        lastPending = pending
        lastRoute = snapshot.routeEpoch
        lastLine = line
        return if (repeated) null else line
    }
}

/**
 * 红绿灯渲染裁决诊断（纯 Kotlin、零 Android 依赖、仅在裁决状态跃迁时输出）：
 * - 在快照入口处复用渲染层同一套裁决逻辑，覆盖分层组件、整屏导航与全幅地图全路径；
 * - 显式标注拒显原因（expired / no_active / same_dir_conflict / multi_dir_ambiguous），
 *   消除“数据层有灯但画面无灯”的排查盲区，同时避免 60fps 渲染热路径刷屏与每帧字符串分配。
 */
class NavTrafficLightDiagnostics {
    private val directions = NavDirectionResolver()
    private val cruiseLights = NavCruiseLights()
    private val displayLight = NavDisplayLight()
    private val probeLight = NavDisplayLight()
    private var lastLine: String? = null

    fun onSnapshot(snapshot: ClusterNavSnapshot, nowElapsedMs: Long): String? {
        val light = snapshot.trafficLight
        val mode = snapshot.mode
        if (mode == NavMode.STANDBY || light == null) {
            if (mode != NavMode.NAVIGATING) directions.clear()
            if (lastLine == null) return null
            val reason = if (mode == NavMode.STANDBY) "standby" else "empty"
            return emitIfChanged("mode=$mode shown=false reason=$reason")
        }

        if (mode == NavMode.CRUISE) {
            directions.clear()
            val count = cruiseLights.resolve(light, nowElapsedMs)
            val dirs = formatCruiseDirs(count)
            val reason = if (count > 0) "ok" else diagnoseHiddenReason(light, 0, mode, nowElapsedMs)
            return emitIfChanged(
                "mode=CRUISE shown=${count > 0} count=$count dirs=$dirs " +
                    "items=${light.items.size} status=${light.status} reason=$reason",
            )
        }

        val visual = directions.resolve(snapshot, nowElapsedMs)
        val expectedDir = F510sAmapNavVectorLogic.resolveExpectedLightDir(mode, visual)
        val shown = F510sAmapNavVectorLogic.resolveDisplayTrafficLight(
            light, visual, mode, nowElapsedMs, displayLight,
        )
        if (!shown) {
            val fallbackCount = cruiseLights.resolve(light, nowElapsedMs, mode)
            if (fallbackCount > 0) {
                val dirs = formatCruiseDirs(fallbackCount)
                return emitIfChanged(
                    "mode=$mode shown=true fallback=multi_dir count=$fallbackCount dirs=$dirs " +
                        "expectedDir=$expectedDir items=${light.items.size} status=${light.status} reason=fallback_multi_dir",
                )
            }
        }
        val reason = if (shown) "ok" else diagnoseHiddenReason(light, expectedDir, mode, nowElapsedMs)
        return emitIfChanged(
            "mode=$mode shown=$shown dir=${displayLight.dir} phase=${displayLight.phase} " +
                "showDir=${displayLight.showDirection} trusted=${displayLight.directionTrusted} " +
                "expectedDir=$expectedDir items=${light.items.size} status=${light.status} reason=$reason",
        )
    }

    private fun formatCruiseDirs(count: Int): String = if (count > 0) {
        buildString {
            for (i in 0 until count) {
                if (i > 0) append(',')
                val slot = cruiseLights[i]
                append(slot.dir).append(':').append(slot.phase)
            }
        }
    } else "-"

    private fun diagnoseHiddenReason(
        light: NavTrafficLightData,
        expectedDir: Int,
        mode: NavMode,
        nowElapsedMs: Long,
    ): String {
        if (light.isExpiredAt(nowElapsedMs)) return "expired"
        val items = light.items
        if (items.isNotEmpty()) {
            val logic = F510sAmapNavVectorLogic
            if (expectedDir in 1..4 &&
                logic.pickDirWithoutConflict(light, items, expectedDir, nowElapsedMs, probeLight, mode) < 0
            ) {
                return "same_dir_conflict"
            }
            var activeDirs = 0
            var conflict = false
            for (dir in 1..4) {
                val res = logic.pickDirWithoutConflict(light, items, dir, nowElapsedMs, probeLight, mode)
                if (res < 0) conflict = true else if (res > 0) activeDirs++
            }
            return when {
                conflict -> "same_dir_conflict"
                activeDirs > 1 -> "multi_dir_ambiguous"
                else -> "no_active"
            }
        }
        return "no_active"
    }

    private fun emitIfChanged(line: String): String? {
        if (line == lastLine) return null
        lastLine = line
        return line
    }
}
