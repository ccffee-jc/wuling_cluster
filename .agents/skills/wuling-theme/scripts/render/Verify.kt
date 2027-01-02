package local

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import org.wulingcluster.protocol.TargetRegistry
import org.wulingcluster.sdk.*
import org.wulingcluster.theme.*
import java.io.File

/** Simulated inputs for the actual project renderer. No vehicle or device connection. */
object Verify {
    private const val WIDTH = 1280
    private const val HEIGHT = 480
    private fun profile(model: String) = TargetProfile(
        model, WIDTH, HEIGHT, TargetRegistry.pages(TargetRegistry.byId(model)), TargetRegistry.lampLabels()
    )

    private fun property(key: String) = requireNotNull(System.getProperty(key)) { "Missing property $key" }
    private val output = File(property("shots"))
    private val icons = object : ClusterIconProvider {
        private val root = File(property("icons")).canonicalFile
        override fun loadIcon(fileName: String): Bitmap? {
            val icon = File(root, fileName).canonicalFile
            return if (icon.startsWith(root) && icon.isFile) BitmapFactory.decodeFile(icon.path) else null
        }
    }

    private val cover by lazy {
        Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xff144264.toInt())
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = 0xff7eeec7.toInt()
            Canvas(this).drawCircle(48f, 48f, 25f, paint)
        }
    }
    private val playback by lazy { L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            title = "沿江的风", artist = "本地演示", sourcePkg = "local.preview", playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
            hasTrack = true, bridgeAvailable = true, durationMs = 189000, positionMs = 56000,
            positionCapturedElapsedMs = 1000, lyricsRevision = 1, coverRevision = 1
        ),
        lyrics = listOf(
            L31LyricLine(24000, "上四句示例"),
            L31LyricLine(32000, "上三句示例"),
            L31LyricLine(40000, "上两句示例"),
            L31LyricLine(48000, "橙色的天桥在身后"),
            L31LyricLine(55000, "风把云吹向了远方"),
            L31LyricLine(65000, "落日倒映在江面上"),
            L31LyricLine(72000, "下两句示例"),
            L31LyricLine(80000, "下三句示例"),
            L31LyricLine(88000, "下四句示例 · 长文字超出边界时检查省略号和行间距"),
        ),
        coverBitmap = cover, coverRevision = 1, stateVersion = 1
    ) }
    private val paused by lazy { playback.copy(
        snapshot = playback.snapshot.copy(
            title = "从海边出发沿着暮色中的公路一直到远方", coverRevision = 0,
            playbackState = L31MusicSnapshot.PLAYBACK_PAUSED,
        ),
        coverBitmap = null, coverRevision = 0, stateVersion = 2,
    ) }
    private fun source(track: L31MusicRenderState) = object : L31MusicDataSource {
        override fun snapshotMusic() = track
        override fun musicStateVersion() = track.stateVersion
    }
    private val guide = NavGuideData(
        curRoadName = "云杉路", nextRoadName = "银杏大道", turnIcon = 2, segRemainDis = 320,
        limitedSpeed = 80, routeRemainDis = 7300, routeRemainTime = 780, etaText = "16:56",
        curSegNum = 3, nextSegRemainTime = 52, routeAllTime = 1200, mapSpeed = 62, roadSpeedRaw = 68,
        updatedAtElapsedMs = 1000L, expiresAtElapsedMs = 60000L, source = NavChannelSource.DEMO
    )
    private val route = ClusterNavSnapshot(mode = NavMode.NAVIGATING, guide = guide)
    private val lights = NavTrafficLightData(
        dir = 2, status = 2, greenLastSec = 20, anchorElapsedMs = 1000L,
        expiresAtElapsedMs = 60000L, source = NavChannelSource.DEMO,
        items = listOf(
            NavTrafficLightItem(dir = 1, status = 1, redCountDownSec = 28),
            NavTrafficLightItem(dir = 2, status = 2, greenLastSec = 20),
            NavTrafficLightItem(dir = 3, status = 3),
            NavTrafficLightItem(dir = 4, status = 1, redCountDownSec = 122, waitRound = 2)
        )
    )
    private val cruiseRoad = ClusterNavSnapshot(
        mode = NavMode.CRUISE, trafficLight = lights,
        guide = NavGuideData(curRoadName = "沿江南路", limitedSpeed = 60, updatedAtElapsedMs = 1000L,
            expiresAtElapsedMs = 60000L, source = NavChannelSource.DEMO)
    )
    private val camera = NavCameraAlertData(
        active = true, cameraType = 3, cameraName = "人行道拍照", breakRuleSubTypes = listOf(15),
        distanceMeters = 160, updatedAtElapsedMs = 1000L, expiresAtElapsedMs = 60000L,
        source = NavChannelSource.DEMO
    )
    private val busyRoute = route.copy(
        guide = guide.copy(nextRoadName = "新区科技创新产业园南环快速路辅路", sapaName = "东湖服务区",
            sapaType = 1, sapaDist = 1500, routeRemainTrafficLightNum = 7, endPoiName = "北站"),
        trafficLight = lights,
        lanes = NavLaneData(enabled = true, items = listOf(
            NavLaneItem(1, 1, true), NavLaneItem(2, 0), NavLaneItem(3, 2)
        ), updatedAtElapsedMs = 1000L, expiresAtElapsedMs = 60000L, source = NavChannelSource.DEMO),
        tmc = NavTmcData(enabled = true, totalDistance = 10000, remainDistance = 7300,
            finishDistance = 2700, items = listOf(NavTmcItem(1, 6000, 0.6f), NavTmcItem(3, 4000, 0.4f)),
            updatedAtElapsedMs = 1000L, expiresAtElapsedMs = 60000L, source = NavChannelSource.DEMO)
    )
    private val normal = StandardVehicleState(
        gear = "D", gearValid = true, speedKmh = 67, clockText = "16:43",
        powerKw = 12, powerPct = 18, soc = 74, powertrain = "PHEV", powertrainCode = 1,
        fuelBars = 43, fuelRangeKm = 315, evRangeKm = 86, odoKm = 23456, tripKm = 66.7, driveMode = "E",
        tireKpa = intArrayOf(235, 240, 238, 239), tireTempC = intArrayOf(29, 29, 28, 28),
        activeLamps = listOf("hv_ready"), lampWord1 = 1L, vehicleFresh = true, allowDisp = true,
        animDone = true, dispMode = 2, instrumentMonth = 12, instrumentDay = 28, instrumentSecond = 4,
        frameSequence = 1200, frameFlags = 0, powerRaw = 1140,
        pageStatusWord = 0L, soundWord = 0L, soundWordHigh = 0L, mcuVersionMajor = 1, mcuVersionMinor = 2
    )

    // See DriverAssistState for ACC, set speed, time gap, working indicator and lane display bits.
    private fun cruise(speed: Long) = DriverAssistState(
        (1L shl 5) or (speed shl 8) or (3L shl 16) or (4L shl 19),
        (1L shl 2) or (1L shl 5) or (2L shl 8) or (1L shl 11) or (3L shl 16) or (1L shl 20)
    )
    private val assist = cruise(75)
    private val warning = DriverAssistState(assist.word60 or (2L shl 22) or 8L, assist.word64 or (1L shl 28))

    // Fixed values for checking dashboard layout only. No timing or receiver is involved.
    private fun performanceSample(reduced: Boolean): Map<String, Any> {
        val sent = if (reduced) 15f else 58f
        val confirmed = if (reduced) 8f else 29f
        val total = if (reduced) 23L else 87L
        val decoded = if (reduced) 44L else 174L
        val pending = if (reduced) 1 else 0
        val quality = if (reduced) 78 else 90
        return mapOf(
            "app.windowMs" to 1000L, "app.vehicleHz" to 20f,
            "app.frameLimit" to if (reduced) 30 else 60,
            "app.drawFps" to if (reduced) 30f else 60f,
            "app.sendFps" to sent, "app.outputFps" to sent,
            "app.previewFps" to if (reduced) 2f else 10f,
            "app.confirmedHz" to confirmed, "app.confirmation.paced" to false,
            "app.confirmation.outstanding" to pending,
            "app.confirmation.waitingMs" to if (reduced) 45L else 0L,
            "app.confirmation.latestMs" to if (reduced) 65L else 14L,
            "app.confirmation.lastAtMs" to if (reduced) 2950L else 2999L,
            "app.confirmation.total" to total, "app.sentFrames" to decoded + pending,
            "app.clusterDecodedFrames" to decoded, "app.confirmation.lastBytes" to if (reduced) 49152 else 65536,
            "app.confirmation.timeouts" to 0L, "app.confirmation.rejects" to 0L,
            "app.delivery.ackSamples" to total, "app.delivery.ackP95Ms" to if (reduced) 110L else 16L,
            "app.delivery.turnSamples" to 4L, "app.confirmation.turnSamples" to 4L,
            "app.delivery.turnP95Ms" to if (reduced) 45L else 10L,
            "app.confirmation.turnP95Ms" to if (reduced) 150L else 26L,
            "app.delivery.sendFailures" to 0L,
            "app.cpuPercent" to if (reduced) 92f else 35f,
            "app.frameP95Ms" to if (reduced) 45L else 10L,
            "app.encodeMs" to if (reduced) 18f else 4f,
            "app.writeP95Ms" to if (reduced) 9L else 2L,
            "app.loadTier" to if (reduced) 2 else 0,
            "app.qualityLimit" to quality, "app.sentQuality" to quality, "app.protectedBlocks" to 4
        )
    }

    private fun draw(pkg: ThemePackage, model: String) {
        val eq100 = model == "EQ100"
        val sample = normal.copy(modelId = model, themeDark = true, swVersion = "DEMO-" + model)
        // EQ100 is EV only. Its raw power zero is 4100 and its secondary frame carries a part number.
        val base = if (eq100) sample.copy(
            powertrain = "EV", powertrainCode = 0, fuelBars = 0, fuelRangeKm = 0, evRangeKm = 318,
            powerRaw = 4220, powerPct = 12,
            soundWord = null, soundWordHigh = null, mcuVersionMajor = null, mcuVersionMinor = null,
        ) else sample.copy(
            energyFlowRaw = 8,
            avgFuelRaw = if (model == "F410S") 52 else 19,
            avgElectricRaw = if (model == "F410S") 643 else 571,
            combinedFuelRaw = when (model) { "F410S" -> 47; "F510S" -> 39; else -> null },
        )
        fun shot(
            name: String, state: StandardVehicleState, nav: ClusterNavSnapshot = route,
            mode: L31SubPanelMode = L31SubPanelMode.MUSIC, music: Boolean = true,
            track: L31MusicRenderState = playback, tone: L31ColorTone = L31ColorTone.BLUE,
            acknowledged: Long = 0L,
            performance: Map<String, Any> = emptyMap(),
        ) {
            val previous = ThemeRuntimeSource.provider
            val fresh = state.vehicleFresh != false
            ThemeRuntimeSource.provider = {
                mapOf(
                    "app.version" to "DEMO", "app.device.modelId" to model, "app.device.swVersion" to state.swVersion,
                    "app.device.displayName" to TargetRegistry.byId(model)?.displayName,
                    "app.device.screenWidth" to WIDTH, "app.device.screenHeight" to HEIGHT,
                    "app.sessionReady" to fresh, "app.vehicleFresh" to fresh, "app.port10010Connected" to fresh,
                    "app.port10011Connected" to fresh, "app.allowDisp" to state.allowDisp, "app.animDone" to state.animDone,
                    "app.dispMode" to state.dispMode, "app.cpuPercent" to 17.5f, "app.sentQuality" to 90,
                    "app.drawFps" to 20f, "app.themeName" to pkg.manifest.name, "app.themeId" to pkg.manifest.id
                ) + performance
            }
            val renderer = ThemeCanvasRenderer()
            val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            try {
                renderer.setIconProvider(icons)
                renderer.setL31VisualPrefs(L31VisualPrefs(
                    colorTone = tone, followVehicleDayNight = true, subPanelMode = mode,
                    manualPanelAlerts = acknowledged,
                ))
                renderer.setL31MusicDataSource(if (music) source(track) else null)
                renderer.syncMusicSignals(3000L)
                renderer.preview(
                    Canvas(bitmap), pkg, state, elapsedMs = 3000L, navSnapshot = nav,
                    navRoadFrozenPhase = 0f, fixedDateText = "12/28"
                )
                val pixels = IntArray(WIDTH * HEIGHT)
                bitmap.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                check(pixels.any { it != pixels[0] }) { "Blank frame: $model/$name" }
                File(output, "$model-$name.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally {
                ThemeRuntimeSource.provider = previous
                renderer.clearCache()
                bitmap.recycle()
            }
        }

        shot("day", base.copy(themeDark = false))
        shot("night", base)
        if (System.getProperty("performanceSamples").toBoolean()) {
            shot("fps60", base, performance = performanceSample(reduced = false))
            shot("fps15", base, performance = performanceSample(reduced = true))
        }
        shot("adas", base.copy(driverAssist = assist))
        val acc = cruise(120)
        check(acc.accState == 1 && acc.setSpeedKmh == 120)
        shot("acc120", base.copy(speedKmh = 120, driverAssist = acc), route.copy(guide = guide.copy(limitedSpeed = 120)))
        shot("alert", base.copy(adasPopupId = 5, driverAssist = warning), mode = L31SubPanelMode.TPMS)
        shot("ev", base.copy(
            themeDark = false, powertrain = "EV", powertrainCode = 0, avgFuelRaw = null, combinedFuelRaw = null,
            fuelBars = 0, fuelRangeKm = 0, evRangeKm = 318
        ), mode = L31SubPanelMode.TRIP)
        val parked = base.copy(gear = "P", speedKmh = 0, powerKw = 0, powerRaw = if (eq100) 4100 else 1020,
            powerPct = 0, energyFlowRaw = if (eq100) null else 0)
        shot("idle", parked, ClusterNavSnapshot.EMPTY, L31SubPanelMode.TPMS)
        shot("door", parked.copy(
            carBodyWord = NavCarSignals.LEFT_FRONT or NavCarSignals.LOW_BEAM,
            lampWord1 = (1L shl 2) or (1L shl 8) or (1L shl 20),
            activeLamps = listOf("low_beam", "door_open", "epb_work")
        ), ClusterNavSnapshot.EMPTY, L31SubPanelMode.TPMS)
        if (eq100) {
            val ambient = parked.copy(
                carBodyWord = NavCarSignals.AMBIENT or NavCarSignals.LOW_BEAM,
                lampWord1 = parked.lampWord1 or (1L shl 2), activeLamps = parked.activeLamps + "low_beam"
            )
            shot("ambient", ambient, ClusterNavSnapshot.EMPTY)
            shot("tail", ambient.copy(
                carBodyWord = ambient.carBodyWord or NavCarSignals.TAIL,
                lampWord1 = ambient.lampWord1 or (1L shl 8), activeLamps = ambient.activeLamps + "door_open"
            ), ClusterNavSnapshot.EMPTY)
        }
        shot("reverse", parked.copy(gear = "R",
            carBodyWord = NavCarSignals.REVERSE or NavCarSignals.BRAKE or NavCarSignals.TURN_LEFT,
            lampWord1 = 1L or (1L shl 6), activeLamps = listOf("hv_ready", "turn_left")
        ), ClusterNavSnapshot.EMPTY)
        shot("charging", parked.copy(
            driverAssist = DriverAssistState(0L, 0L, chargingPage = 3),
            lampWord1 = (1L shl 11) or (1L shl 12), activeLamps = listOf("charging_line", "charging_status")
        ), ClusterNavSnapshot.EMPTY, music = false)
        shot("tires", base.copy(tireKpa = intArrayOf(178, 239, 310, 0),
            tireAlert = intArrayOf(1, 0, 4, 0)), mode = L31SubPanelMode.TPMS)

        // Preserve the previous mask, not the current one, when a new fault follows a manual turn.
        val fault = base.copy(activeLamps = base.activeLamps + "vehicle_fault", lampWord2 = 1L shl 2)
        val faults = fault.copy(
            activeLamps = fault.activeLamps + listOf("airbag", "tire_pressure"),
            lampWord1 = fault.lampWord1 or (1L shl 28), lampWord2 = fault.lampWord2 or (1L shl 3),
            tireKpa = intArrayOf(178, 239, 238, 239), tireAlert = intArrayOf(1, 0, 0, 0),
        )
        val oldAlerts = L31AuroraWingLogic.panelAlerts(fault)
        check(oldAlerts != 0L && (L31AuroraWingLogic.panelAlerts(faults) and oldAlerts.inv()) != 0L)
        shot("fault", fault)
        shot("faults", faults)
        shot("reminder", fault, mode = L31SubPanelMode.TRIP, acknowledged = oldAlerts)
        shot("new-alert", faults, mode = L31SubPanelMode.TRIP, acknowledged = oldAlerts)
        shot("paused", base, track = paused)
        shot("lyrics-first", base, track = playback.copy(
            snapshot = playback.snapshot.copy(positionMs = playback.lyrics.first().timeMs)))
        shot("lyrics-last", base, track = playback.copy(
            snapshot = playback.snapshot.copy(positionMs = playback.lyrics.last().timeMs)))
        shot("lyrics-single", base, track = playback.copy(lyrics = listOf(L31LyricLine(0, "原厂单句示例"))))
        shot("lyrics-empty", base, track = playback.copy(lyrics = emptyList()))
        shot("gold", base, tone = L31ColorTone.GOLD)
        shot("regen", base.copy(
            powerKw = -15, powerPct = -22, powerRaw = if (eq100) 3950 else 870,
            activeLamps = base.activeLamps + "power_recycle", lampWord1 = base.lampWord1 or (1L shl 16),
        ))
        // Include unassisted SR targets. Receiving a target does not imply that ACC is active.
        for (target in NavFrontTarget.entries) {
            val raw = (target.code.toLong() shl 16) or (1L shl 20)
            shot("target-" + target.code, base.copy(driverAssist = DriverAssistState(0L, raw)))
        }
        shot("navigation", base.copy(driveMode = "S"), busyRoute)
        shot("cruise", base.copy(driveMode = "N"), cruiseRoad)
        shot("cruise-day", base.copy(themeDark = false, driveMode = "e"), cruiseRoad)
        shot("cruise-lanes", base.copy(driverAssist = assist), cruiseRoad.copy(lanes = busyRoute.lanes))
        shot("camera", base, route.copy(camera = camera))
        shot("violation", base, cruiseRoad.copy(camera = camera.copy(cameraName = "", breakRuleSubTypes = listOf(17))))
        shot("interval", base, route.copy(camera = camera.copy(cameraName = "", breakRuleSubTypes = emptyList(),
            cameraType = 8, intervalDistance = 2000, averageSpeed = 68, limitSpeed = 80)))
        shot("expired", base, cruiseRoad.copy(
            trafficLight = lights.copy(expiresAtElapsedMs = 3000L),
            camera = camera.copy(expiresAtElapsedMs = 3000L)))
        shot("no-media", base, music = false)
        shot("invalid", StandardVehicleState(modelId = model, vehicleFresh = false, gear = "?", gearValid = false,
            powertrain = "", soc = -1, fuelBars = -1, evRangeKm = 0, fuelRangeKm = 0, clockText = "",
            tireKpa = IntArray(4), tireTempC = IntArray(4)), ClusterNavSnapshot.EMPTY, music = false)
        profile(model).pages.forEach { page ->
            // Theme pages 4 and 5 are logical slots. EQ100 has no corresponding raw page numbers.
            val word = if (eq100) page.toLong().takeIf { page in 0..2 } else page.toLong() shl 1
            shot("p$page", base.copy(curPage = page, pageStatusWord = word))
        }
    }

    fun verify(ctx: Context) {
        val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
        check(addAssetPath.invoke(ctx.assets, property("apk")) as Int != 0) { "APK assets unavailable" }
        NavFullBleedVisual.register()
        val input = File(property("themeZip"))
        check(input.isFile && input.length() > 0)
        val repo = ThemeRepository(ctx, profile("MULTI_XG10"))
        val original = input.inputStream().use { repo.importThemeZip(it) }
        val manifest = original.manifest
        check(!manifest.builtIn && manifest.schemaVersion == 2)
        println("IMPORTED ${manifest.id}, ${original.widgets.size} nodes, ${manifest.variants.size} variants")

        val round = File(output, "roundtrip.wctheme.zip")
        repo.exportThemeZip(manifest.id, round)
        val back = round.inputStream().use { repo.importThemeZip(it) }
        check(back.manifest.id != manifest.id)
        check(back.manifest.name == manifest.name && back.manifest.variants == manifest.variants)
        check(back.widgets == original.widgets) { "Widget changes after reimport" }
        println("EXPORT+REIMPORT MATCH")
        val requested = manifest.supportedModels.ifEmpty { property("defaultModels").split(',') }
        val models = requested.filter { TargetRegistry.byId(it) != null }
        check(models.isNotEmpty()) { "No locally supported target in $requested" }
        for (model in listOf("MULTI_XG10") + models) {
            val target = profile(model)
            val store = ThemeRepository(ctx, target)
            val pkg = store.getTheme(manifest.id).forDisplay(target)
            val reloaded = store.getTheme(back.manifest.id).forDisplay(target)
            store.check(pkg)
            store.check(reloaded)
            check(pkg.widgets == reloaded.widgets)
            store.activate(manifest.id)
            val live = store.loadActiveTheme { throw it }
            check(live.manifest.id == manifest.id)
            println("DISPLAY+CHECK+ACTIVATE OK: $model ${pkg.widgets.size} nodes")
            if (model != "MULTI_XG10") draw(live, model)
        }
        println("RENDER COMPLETE ${models.joinToString()} 1280x480")
    }
}
