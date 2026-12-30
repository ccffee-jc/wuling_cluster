package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState

class WidgetEffectsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val speed = ThemeWidget("speed", "车速", WidgetType.TEXT, 10, 20, 180, 100,
        binding = "speed_kmh", topSafety = true)
    private val image = ThemeWidget("car", "车辆", WidgetType.IMAGE, 260, 30, 200, 80)
    private val profile = TargetProfile("F510S", 1280, 480, listOf(0), emptyMap())
    private val day = StandardVehicleState(themeDark = false, speedKmh = 50)
    private fun theme(vararg widgets: ThemeWidget) = ThemePackage(ThemeManifest("test", "效果"), widgets.toList())

    @Test fun stateOrderAllConditionsAndInvalidInputFallback() {
        val rules = WidgetEffects(states = listOf(
            StateStyle(listOf("day", "ge:vehicle.speed:50"), assetDark = "assets/day.png",
                dx = 3, dy = -4, width = 110, height = 60, opacity = 50),
            StateStyle(listOf("has:vehicle.speed"), assetDark = "assets/dark.png"),
        ))
        val player = EffectPlayer()
        val w = image.copy(effects = rules, opacity = 60)
        val matched = player.resolve(w, day, 0)!!.widget
        assertEquals("assets/day.png", matched.assetLight)
        assertEquals(263, matched.x)
        assertEquals(26, matched.y)
        assertEquals(110, matched.width)
        assertEquals(30, matched.opacity)
        assertEquals("assets/dark.png", player.resolve(w, day.copy(themeDark = true), 1)!!.widget.assetDark)
        assertEquals("assets/dark.png", player.resolve(w, day.copy(speedKmh = 0), 2)!!.widget.assetDark)
        val offline = day.copy(vehicleFresh = false)
        assertSame(w, player.resolve(w, offline, 3)!!.widget)
        assertNull(player.resolve(w.copy(effects = rules.copy(hideDefault = true)), offline, 4))
        assertEquals(260, w.x)
        assertEquals(60, w.opacity)
    }

    @Test fun stateCanBlinkOnlyAtThresholdAndHonorsExplicitMotionPeriod() {
        val rules = WidgetEffects(states = listOf(
            StateStyle(listOf("gt:vehicle.speed:80"), blinkMs = 900, colorLight = "#113355", format = "%s!"),
        ))
        val w = speed.copy(effects = rules)
        assertEquals(w, SceneFormat.decode(SceneFormat.encode(w)))
        val player = EffectPlayer()
        assertSame(w, player.resolve(w, day, 480)!!.widget)
        assertNull(player.blinkHalfMs)
        val fast = day.copy(speedKmh = 110)
        val off = player.resolve(w, fast, 481)!!
        assertEquals(450L, player.blinkHalfMs)
        assertEquals(0, off.widget.opacity)
        assertEquals("#113355", off.widget.colorDark)
        assertTrue(off.colorActive)
        assertEquals("%s!", off.widget.format)
        assertEquals(100, player.resolve(w, fast, 900)!!.widget.opacity)
        val motion = WidgetMotion(EffectKind.BLINK, durationMs = 2000)
        val steady = w.copy(effects = rules.copy(motions = listOf(motion)))
        assertEquals(100, player.resolve(steady, fast, 500)!!.widget.opacity)
        assertEquals(1000L, player.blinkHalfMs)
    }

    @Test fun mappedMotionUsesClampedRangesAndRestoresNeutralTransformOnMissingInput() {
        val player = EffectPlayer()
        val w = speed.copy(effects = WidgetEffects(motions = listOf(
            WidgetMotion(EffectKind.ROTATE, "speed_kmh", from = -130f, to = 130f),
            WidgetMotion(EffectKind.TRANSLATE_X, "speed_kmh", from = 200f, to = 0f),
            WidgetMotion(EffectKind.TRANSLATE_Y, from = 30f),
            WidgetMotion(EffectKind.OPACITY, "speed_kmh", from = 0f, to = 100f),
            WidgetMotion(EffectKind.SCALE, "speed_kmh", from = 1f, to = 2f),
            WidgetMotion(EffectKind.SCROLL, durationMs = 2000),
        )))
        val frame = player.resolve(w, day, 500)!!
        assertEquals(0f, frame.degrees)
        assertEquals(1.5f, frame.scale)
        assertEquals(100f, frame.tx)
        assertEquals(30f, frame.ty)
        assertEquals(50, frame.widget.opacity)
        assertEquals(.25f, frame.scroll)
        val peak = player.resolve(w, day.copy(speedKmh = 220), 1000)!!
        assertEquals(130f, peak.degrees)
        assertEquals(0f, peak.tx)
        val missing = player.resolve(w, day.copy(vehicleFresh = false), 2000)!!
        assertEquals(1f, missing.scale)
        assertEquals(0f, missing.tx)
        assertEquals(100, missing.widget.opacity)
        assertEquals(0f, missing.scroll)
    }

    @Test fun smoothingStartsAfterIdleSettlesAndDoesNotLeakAcrossChanges() {
        val player = EffectPlayer()
        val w = image.copy(effects = WidgetEffects(motions = listOf(
            WidgetMotion(EffectKind.TRANSLATE_X, "speed_kmh", smoothingMs = 300),
        )))
        assertEquals(50f, player.resolve(w, day, 0)!!.tx)
        assertFalse(player.needsMotion)
        val target = day.copy(speedKmh = 100)
        val first = player.resolve(w, target, 10000)!!.tx
        assertTrue(first > 50f && first < 100f)
        assertTrue(player.needsMotion)
        repeat(40) { player.resolve(w, target, 10000L + it * 33) }
        assertFalse(player.needsMotion)
        assertEquals(100f, player.resolve(w, target, 11500)!!.tx)
        assertEquals(50f, player.resolve(w.copy(id = "new"), day, 11510)!!.tx)
    }

    @Test fun safeSpeedMustRemainVisibleInEveryState() {
        val tint = StateStyle(listOf("night"), colorDark = "#FFEEDD", fontSize = 110f)
        val valid = speed.copy(effects = WidgetEffects(states = listOf(tint)))
        assertTrue(theme(valid).scene.problems(profile).isEmpty())
        val tickets = listOf(tint.copy(hidden = true), tint.copy(opacity = 0), tint.copy(format = "—"),
            tint.copy(colorDark = "#00FFFFFF"), tint.copy(blinkMs = 1200), tint.copy(dy = 8))
        for (bad in tickets) {
            val item = valid.copy(effects = WidgetEffects(states = listOf(bad)))
            assertTrue(theme(item).scene.problems(profile).any { "车速" in it })
            assertTrue(theme(item, speed.copy(id = "extra")).scene.problems(profile).isEmpty())
        }
        val cover = ThemeWidget("cover", "图形", WidgetType.BACKGROUND, 0, 0, 1280, 480,
            topSafety = true, cornerRadius = 0f)
        fun errors(kind: EffectShape) = theme(speed, cover.copy(
            effects = WidgetEffects(shape = ShapeStyle(kind)))).scene.problems(profile)
        assertTrue(errors(EffectShape.TICKS).isEmpty())
        assertTrue(errors(EffectShape.RECT).any { "完全遮挡" in it })
    }

    @Test fun appearanceRoundTripsScalesAndProtectsReadableSpeed() {
        val fx = WidgetEffects(mirrorX = true, mirrorY = true, clipCorners = true, shadow = WidgetShadow())
        assertEquals(fx, SceneFormat.decode(SceneFormat.encode(image.copy(effects = fx))).effects)
        assertFalse(fx.empty)
        assertEquals(WidgetShadow(dx = 4f, dy = 9f, blur = 8f), fx.scaled(2f, 3f).shadow)
        assertTrue(theme(speed.copy(effects = WidgetEffects(mirrorX = true))).scene.problems(profile)
            .any { "常显" in it })
        assertTrue(theme(speed.copy(effects = WidgetEffects(shadow = WidgetShadow()))).scene.problems(profile).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { fx.validate(speed) }
        assertThrows(IllegalArgumentException::class.java) { fx.copy(shadow = WidgetShadow(dx = 65f)).validate(image) }
        assertThrows(IllegalArgumentException::class.java) { fx.copy(shadow = WidgetShadow(blur = 0f)).validate(image) }
        assertThrows(IllegalArgumentException::class.java) { fx.copy(shadow = WidgetShadow(colorDark = "abc")).validate(image) }
        val arc = image.copy(type = WidgetType.ARC_GAUGE, binding = "soc", assetDark = "",
            effects = WidgetEffects(mirrorY = true))
        assertFalse(ThemeCompiler.compile(theme(arc)).nodes.single().track)
    }

    @Test fun validatesEffectCommandsAndTargetSignals() {
        fun reject(effects: WidgetEffects) {
            assertThrows(IllegalArgumentException::class.java) { theme(image.copy(effects = effects)).scene }
        }
        fun badState(s: StateStyle) = reject(WidgetEffects(states = listOf(s)))
        badState(StateStyle(listOf("unknown:1")))
        badState(StateStyle(listOf("gt:media.artist:0")))
        badState(StateStyle(listOf("lt:vehicle.speed:NaN")))
        badState(StateStyle(listOf("night", "night")))
        badState(StateStyle(assetDark = "assets/../videos/oops.png"))
        badState(StateStyle(fontSize = 80f))
        badState(StateStyle(colorLight = " #ffeecc"))
        badState(StateStyle(blinkMs = 10))
        reject(WidgetEffects(pivotX = Float.POSITIVE_INFINITY))
        reject(WidgetEffects(motions = listOf(WidgetMotion(EffectKind.SCROLL))))
        reject(WidgetEffects(motions = List(2) { WidgetMotion(EffectKind.BLINK) }))
        reject(WidgetEffects(motions = listOf(WidgetMotion(EffectKind.ROTATE, "gear"))))
        reject(WidgetEffects(motions = listOf(WidgetMotion(EffectKind.OPACITY, from = -1f))))
        val visual = image.copy(effects = WidgetEffects(states = listOf(
            StateStyle(listOf("has:nav.curRoadName", "media:playing"), assetLight = "assets/day.png")
        ), motions = listOf(WidgetMotion(EffectKind.TRANSLATE_Y, "system.month"))))
        val pkg = theme(speed, visual)
        assertTrue(pkg.usesMusicWidgets && pkg.usesRuntimeBindings && pkg.usesNavigationWidgets)
        assertTrue(pkg.scene.problems(profile).isEmpty())
        val limited = profile.copy(signals = profile.signals - "nav.curRoadName" - "system.month")
        assertEquals(2, pkg.scene.problems(limited).size)
    }

    @Test fun allVersionFourFeaturesRaiseMinimumEvenWithLaterWallpaperAndNoUserMetadata() {
        val wallpaper = ThemeWidget("wall", "壁纸", WidgetType.BACKGROUND, 0, 0, 1280, 480,
            wallpaper = Wallpaper(listOf(WallpaperRule(style = WallpaperStyle(kind = "solid")))))
        val cover = image.copy(dynamic = DYNAMIC_COVER)
        assertTrue(theme(speed, cover).scene.problems(profile).isEmpty())
        assertTrue(theme(speed, image).scene.problems(profile).isNotEmpty())
        for (w in listOf(
            image.copy(effects = WidgetEffects(states = listOf(StateStyle(listOf("day"), hidden = true)))),
            cover, image.copy(condition = "media:bay.trip"), speed.copy(binding = "fuel_gauge_percent"),
            image.copy(condition = "has:vehicle.fuel_gauge_percent"),
            ClusterComponent.ASSIST_ROAD.create("a", 1280, 480).copy(visual = "native.road.surface"),
        )) {
            val m = theme(w, wallpaper).portableManifest()
            assertEquals(4, m.minRuntime)
            assertEquals(10004, m.minAppVersionCode)
            assertEquals("1.0.4", m.minAppVersionName)
            assertThrows(IllegalArgumentException::class.java) { m.checkCompatibility("F510S", 10003) }
            m.checkCompatibility("F510S", 10004)
        }
    }

    @Test fun variantEffectsCollectResourcesAndPreserveScaledGeometryAndBindings() {
        val root = tmp.newFolder()
        val file = File(root, "variants/ev.json")
        file.parentFile!!.mkdirs()
        val light = File(root, "assets/turn.png")
        light.parentFile!!.mkdirs()
        light.writeText("test")
        val style = StateStyle(listOf("body:turn_left"), assetDark = "assets/turn.png", dx = 4, dy = 7)
        val effects = WidgetEffects(states = listOf(style), hideDefault = true,
            motions = listOf(WidgetMotion(EffectKind.TRANSLATE_X, "speed_kmh", from = 10f, to = 50f)))
        val alt = theme(speed, image.copy(effects = effects))
        file.writeText(alt.toLayoutJson().put("width", 640).put("height", 240).toString())
        val pkg = ThemePackage(ThemeManifest("test", "组件", variants = mapOf("F510S" to "variants/ev.json")),
            listOf(speed), root.path)
        val archive = ThemeArchive(tmp.newFolder())
        val stream = ByteArrayOutputStream()
        archive.exportZip(pkg, stream)
        val imported = archive.importZip(stream.toByteArray().inputStream())
        assertEquals(4, imported.manifest.minRuntime)
        assertEquals("test", File(imported.rootDirPath, "assets/turn.png").readText())
        val scaled = imported.forDisplay(profile).widgets.last().effects!!
        assertEquals(8, scaled.states.single().dx)
        assertEquals(14, scaled.states.single().dy)
        assertEquals(100f, scaled.motions.single().to)
        assertEquals("speed_kmh", scaled.motions.single().source)
        assertEquals(listOf("assets/copy.png"), effects.mapAssets { "assets/copy.png" }.imagePaths)
    }
}
