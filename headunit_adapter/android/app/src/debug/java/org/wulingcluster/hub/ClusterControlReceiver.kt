package org.wulingcluster.hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import org.wulingcluster.hub.nav.NavDemoFixtures
import org.wulingcluster.hub.nav.NavDemoPreset
import org.wulingcluster.hub.update.updateParked
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.theme.NavCruiseLights

/**
 * 仪表基座调试与实车验收控制广播接收器（仅 Debug 注册 + DUMP 权限 + FLAG_DEBUGGABLE 双重门禁，零 root/su）。
 */
class ClusterControlReceiver : BroadcastReceiver() {

    // 仅在手工查询时输出协议和方向，便于核对车机是否传入路名，不记录实际路名或坐标。
    private fun cruiseStatus(): String {
        val nav = ClusterHubRuntime.navSnapshot.value
        if (nav.mode != NavMode.CRUISE) return ""
        val signals = NavCruiseLights()
        val count = signals.resolve(nav.trafficLight, SystemClock.elapsedRealtime())
        val visible = (0 until count).joinToString("|") { i ->
            val item = signals[i]
            "${item.dir}/${item.phase}/${item.remainingSec}"
        }
        val road = !nav.guide?.curRoadName.isNullOrBlank()
        return " cruise(road=$road,protocols=${nav.diagnostics.seenProtocolIds},signals=[$visible])"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            Log.w(TAG, "Ignored control broadcast in non-debuggable build")
            return
        }
        val action = intent.action ?: return
        if (action == ACTION_SET_DRAW_FPS) {
            // 不为调试请求启动服务。未接入仪表或车辆未停稳时，只允许切回自动。
            val fps = intent.getIntExtra(EXTRA_FPS, -1)
            val msg = when {
                !ProjectionPreferences.validDrawRate(fps) -> "SET_DRAW_FPS ok=false err=invalid_fps"
                !ClusterHubRuntime.runtimeReady -> "SET_DRAW_FPS ok=false err=not_ready"
                fps != 0 && !parkedForDrawTest() -> "SET_DRAW_FPS ok=false err=not_parked"
                else -> {
                    ClusterHubRuntime.setDrawMode(fps)
                    "SET_DRAW_FPS ok=true fps=$fps"
                }
            }
            Log.i(TAG, msg)
            if (isOrderedBroadcast) resultData = msg
            return
        }
        val appContext = context.applicationContext
        ClusterHubRuntime.init(appContext)

        when (action) {
            ACTION_STATUS -> {
                // 手工验收时只报告电子眼分类依据，不打印原文、位置或完整导航报文。
                val nav = ClusterHubRuntime.navBridgeClient.snapshot()
                val cameraStatus = nav.camera?.takeIf { it.isValidAt(SystemClock.elapsedRealtime()) }?.let {
                    " camera(source=${it.source},type=${it.cameraType},sub=${it.breakRuleSubTypes},named=${it.cameraName.isNotBlank()})"
                }.orEmpty()
                val summary = ClusterHubRuntime.getStatusSummary() + cruiseStatus() + cameraStatus +
                    " fixedDrawFps=${ClusterHubRuntime.fixedDrawFps.value}"
                Log.i(TAG, "STATUS $summary")
                if (isOrderedBroadcast) resultData = summary
            }

            ACTION_SET_GATE -> {
                if (!intent.hasExtra(EXTRA_ENABLE)) {
                    Log.w(TAG, "SET_GATE ignored: missing boolean extra '$EXTRA_ENABLE'")
                    if (isOrderedBroadcast) resultData = "missing extra: enable"
                    return
                }
                val enable = intent.getBooleanExtra(EXTRA_ENABLE, false)
                val splash = intent.getBooleanExtra(EXTRA_SPLASH, false)
                ClusterHubRuntime.toggleGate(enable = enable, playSplash = splash)
                val summary = ClusterHubRuntime.getStatusSummary()
                Log.i(TAG, "SET_GATE enable=$enable splash=$splash | $summary")
                if (isOrderedBroadcast) resultData = "gate=$enable splash=$splash | $summary"
            }

            ACTION_SET_PREVIEW_ALL_ICONS -> {
                if (!intent.hasExtra(EXTRA_ENABLED)) {
                    Log.w(TAG, "SET_PREVIEW_ALL_ICONS ignored: missing boolean extra '$EXTRA_ENABLED'")
                    if (isOrderedBroadcast) resultData = "missing extra: enabled"
                    return
                }
                val enabled = intent.getBooleanExtra(EXTRA_ENABLED, true)
                ClusterHubRuntime.setShowAllIconsPreview(enabled)
                val summary = ClusterHubRuntime.getStatusSummary()
                Log.i(TAG, "SET_PREVIEW_ALL_ICONS enabled=$enabled | $summary")
                if (isOrderedBroadcast) resultData = "previewAll=$enabled"
            }

            ACTION_SET_NAV_DEMO -> {
                val rawScenario = intent.getStringExtra(EXTRA_SCENARIO)
                val preset = NavDemoFixtures.parsePreset(rawScenario)
                if (preset == null) {
                    val msg = "SET_NAV_DEMO ok=false err=invalid_scenario raw=${rawScenario ?: "-"}"
                    Log.w(TAG, msg)
                    if (isOrderedBroadcast) resultData = msg
                    return
                }
                if (preset != NavDemoPreset.OFF) {
                    val (themeId, navCapable) = activeThemeNavCapability()
                    if (!navCapable) {
                        val msg = "SET_NAV_DEMO ok=false err=theme_not_nav_capable theme=$themeId"
                        Log.w(TAG, msg)
                        if (isOrderedBroadcast) resultData = msg
                        return
                    }
                }
                if (intent.hasExtra(EXTRA_FULL_PREVIEW)) {
                    ClusterHubRuntime.setFullWidthNavPreview(intent.getBooleanExtra(EXTRA_FULL_PREVIEW, false))
                }
                if (preset == NavDemoPreset.OFF) {
                    NavPreview.setNavDemoPreset(NavDemoPreset.OFF)
                } else {
                    val explicitActive = intent.getBooleanExtra(EXTRA_ACTIVE, true)
                    NavPreview.setNavDemoPreset(preset, explicitActive = explicitActive)
                }
                val summary = ClusterHubRuntime.getStatusSummary()
                val msg = "SET_NAV_DEMO ok=true scenario=${preset.name} | $summary"
                Log.i(TAG, msg)
                if (isOrderedBroadcast) resultData = msg
            }

            ACTION_DUMP_SENT_JPEG -> {
                // Fixed private cache file, no caller-supplied path or demo frame.
                if (intent.hasExtra(LEGACY_EXTRA_OUT_PATH) || intent.hasExtra(EXTRA_FILE_NAME)) {
                    if (isOrderedBroadcast) resultData = "DUMP_SENT_JPEG ok=false err=fixed_path_only"
                    return
                }
                if (!dumpingJpeg.compareAndSet(false, true)) {
                    if (isOrderedBroadcast) resultData = "DUMP_SENT_JPEG ok=false err=busy"
                    return
                }
                val ordered = isOrderedBroadcast
                val pending = goAsync()
                Thread({
                    try {
                        val result = dumpSentJpeg(appContext)
                        Log.i(TAG, result)
                        if (ordered) pending.resultData = result
                    } catch (e: Exception) {
                        val msg = "DUMP_SENT_JPEG ok=false err=${e.javaClass.simpleName}"
                        Log.w(TAG, msg)
                        if (ordered) pending.resultData = msg
                    } finally {
                        dumpingJpeg.set(false)
                        pending.finish()
                    }
                }, "ClusterDumpSentJpeg").start()
            }

            ACTION_DUMP_FRAME -> {
                if (intent.hasExtra(LEGACY_EXTRA_OUT_PATH)) {
                    val msg = "DUMP_FRAME ok=false err=outPath_not_allowed"
                    Log.w(TAG, "$msg (use optional '$EXTRA_FILE_NAME' instead)")
                    if (isOrderedBroadcast) resultData = msg
                    return
                }
                val fileName = if (intent.hasExtra(EXTRA_FILE_NAME)) {
                    intent.getStringExtra(EXTRA_FILE_NAME)?.trim().orEmpty()
                } else {
                    ClusterHubRuntime.DEFAULT_CAPTURE_FILE_NAME
                }
                if (!ClusterHubRuntime.isValidCaptureFileName(fileName)) {
                    val msg = "DUMP_FRAME ok=false err=invalid_file_name"
                    Log.w(TAG, "$msg fileName='$fileName'")
                    if (isOrderedBroadcast) resultData = msg
                    return
                }
                val presetOverride = if (intent.hasExtra(EXTRA_SCENARIO)) {
                    val rawScenario = intent.getStringExtra(EXTRA_SCENARIO)
                    val parsed = NavDemoFixtures.parsePreset(rawScenario)
                    if (parsed == null) {
                        val msg = "DUMP_FRAME ok=false err=invalid_scenario raw=${rawScenario ?: "-"}"
                        Log.w(TAG, msg)
                        if (isOrderedBroadcast) resultData = msg
                        return
                    }
                    parsed
                } else {
                    null
                }
                val (hasFrozenPhase, frozenPhase) = readOptionalFloatExtra(intent, EXTRA_FROZEN_PHASE)
                if (hasFrozenPhase && frozenPhase == null) {
                    val msg = "DUMP_FRAME ok=false err=invalid_frozen_phase"
                    Log.w(TAG, msg)
                    if (isOrderedBroadcast) resultData = msg
                    return
                }
                val fixedDate = intent.getStringExtra(EXTRA_FIXED_DATE)?.trim()?.takeIf { it.isNotEmpty() }
                val captureDynamic = intent.getBooleanExtra(EXTRA_DYNAMIC, false)
                if (shouldUseNavDemoDump(presetOverride)) {
                    val (themeId, navCapable) = activeThemeNavCapability()
                    if (!navCapable) {
                        val msg = "DUMP_FRAME ok=false err=theme_not_nav_capable theme=$themeId"
                        Log.w(TAG, msg)
                        if (isOrderedBroadcast) resultData = msg
                        return
                    }
                }
                val pending = goAsync()
                val ordered = isOrderedBroadcast
                Thread({
                    try {
                        val useDemoDump = shouldUseNavDemoDump(presetOverride)
                        val blockedThemeId = if (useDemoDump) {
                            val (themeId, navCapable) = activeThemeNavCapability()
                            if (!navCapable) themeId else null
                        } else {
                            null
                        }
                        if (blockedThemeId != null) {
                            val msg = "DUMP_FRAME ok=false err=theme_not_nav_capable theme=$blockedThemeId"
                            Log.w(TAG, msg)
                            if (ordered) pending.resultData = msg
                        } else {
                            val saved = if (useDemoDump) {
                                NavPreview.capture(
                                    fileName = fileName,
                                    frozenPhase = frozenPhase,
                                    fixedDateText = fixedDate,
                                    presetOverride = presetOverride,
                                    captureDynamic = captureDynamic,
                                )
                            } else {
                                ClusterHubRuntime.dumpLatestFramePng(fileName)
                            }
                            val ok = saved != null
                            val path = saved?.canonicalPath ?: "-"
                            val bytes = if (saved != null && saved.exists()) saved.length() else 0L
                            val msg = "DUMP_FRAME ok=$ok path=$path bytes=$bytes"
                            Log.i(TAG, msg)
                            if (ordered) pending.resultData = msg
                        }
                    } catch (e: Exception) {
                        val msg = "DUMP_FRAME ok=false fileName=$fileName err=${e.message}"
                        Log.w(TAG, msg)
                        if (ordered) pending.resultData = msg
                    } finally {
                        pending.finish()
                    }
                }, "ClusterDumpFrame").start()
            }
        }
    }

    private fun parkedForDrawTest(): Boolean {
        if (!ClusterHubRuntime.serviceRunning) return false
        val adapter = ClusterHubRuntime.adapter
        val car = adapter.currentSample()?.state ?: return false
        val link = adapter.currentLink()
        return link.port10010Connected && link.port10011Connected && link.sessionReady && updateParked(link, car)
    }

    private fun dumpSentJpeg(context: Context): String {
        val dir = context.cacheDir.toPath()
        val target = dir.resolve("cluster_sent.jpg")
        Files.deleteIfExists(target)
        val sent = ClusterHubRuntime.compositor.captureLatestDeliveredJpeg()
            ?: return "DUMP_SENT_JPEG ok=false err=no_active_full_frame"
        val tmp = Files.createTempFile(dir, "cluster_sent_", ".tmp")
        try {
            Files.write(tmp, sent.bytes)
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
        return "DUMP_SENT_JPEG ok=true session=${sent.session} quality=${sent.quality} " +
            "bytes=${sent.bytes.size} q100Blocks=${sent.protectedBlocks} path=$target"
    }

    private fun activeThemeNavCapability(): Pair<String, Boolean> {
        val activeTheme = ClusterHubRuntime.activeTheme.value
        val themeId = activeTheme?.manifest?.id ?: "-"
        val navCapable = activeTheme != null && ClusterHubRuntime.isNavVectorTheme(activeTheme)
        return themeId to navCapable
    }

    private fun shouldUseNavDemoDump(presetOverride: NavDemoPreset?): Boolean =
        when {
            presetOverride != null -> presetOverride != NavDemoPreset.OFF
            else -> NavPreview.navDemoPreset.value != NavDemoPreset.OFF
        }

    private fun readOptionalFloatExtra(intent: Intent, key: String): Pair<Boolean, Float?> {
        if (!intent.hasExtra(key)) return false to null
        @Suppress("DEPRECATION")
        val raw = intent.extras?.get(key) ?: return true to null
        val parsed = when (raw) {
            is Float -> raw
            is Double -> raw.toFloat()
            is Number -> raw.toFloat()
            is String -> raw.trim().toFloatOrNull()
            else -> null
        }
        return true to parsed?.takeIf { it.isFinite() }
    }

    companion object {
        private const val TAG = "ClusterControl"
        private val dumpingJpeg = AtomicBoolean()
        const val ACTION_STATUS = "org.wulingcluster.hub.ACTION_STATUS"
        const val ACTION_SET_GATE = "org.wulingcluster.hub.ACTION_SET_GATE"
        const val ACTION_SET_DRAW_FPS = "org.wulingcluster.hub.ACTION_SET_DRAW_FPS"
        const val ACTION_SET_PREVIEW_ALL_ICONS = "org.wulingcluster.hub.ACTION_SET_PREVIEW_ALL_ICONS"
        const val ACTION_SET_NAV_DEMO = "org.wulingcluster.hub.ACTION_SET_NAV_DEMO"
        const val ACTION_DUMP_FRAME = "org.wulingcluster.hub.ACTION_DUMP_FRAME"
        const val ACTION_DUMP_SENT_JPEG = "org.wulingcluster.hub.ACTION_DUMP_SENT_JPEG"

        const val EXTRA_FPS = "fps"
        const val EXTRA_ENABLE = "enable"
        const val EXTRA_SPLASH = "splash"
        const val EXTRA_ENABLED = "enabled"
        const val EXTRA_FILE_NAME = "fileName"
        const val EXTRA_SCENARIO = "scenario"
        const val EXTRA_FULL_PREVIEW = "fullPreview"
        const val EXTRA_ACTIVE = "active"
        const val EXTRA_FROZEN_PHASE = "frozen_phase"
        const val EXTRA_FIXED_DATE = "fixed_date"
        const val EXTRA_DYNAMIC = "dynamic"
        private const val LEGACY_EXTRA_OUT_PATH = "outPath"
    }
}
