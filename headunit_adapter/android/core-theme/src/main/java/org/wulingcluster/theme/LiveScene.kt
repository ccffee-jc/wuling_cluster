package org.wulingcluster.theme

import java.util.BitSet
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31VisualPrefs
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import org.wulingcluster.sdk.StandardVehicleState

internal const val NAV_WIDE_THEME_ID = "preset_f510s_nav_wide"

private val L31MusicRenderState?.wideCardVisible: Boolean
    get() = this != null && snapshot.hasTrack && (snapshot.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING ||
        snapshot.playbackState == L31MusicSnapshot.PLAYBACK_PAUSED)

/** Only these visuals consume the interpolated speed or power. Text always uses the sample. */
internal val ThemeWidget.usesGaugeMotion: Boolean
    get() = type == WidgetType.ARC_GAUGE || type == WidgetType.PROGRESS_BAR ||
        (type == WidgetType.INSTRUMENT && component?.group == ComponentGroup.GAUGE &&
            !visual.startsWith(OfficialDial.PREFIX)) ||
        effects?.shape?.kind == EffectShape.SEGMENTS

/** Preserve the authored 30 fps feel across frame rates without counting idle time as movement. */
internal fun gaugeFactor(deltaMs: Long, moving: Boolean, retention: Float): Float {
    val dt = deltaMs.coerceIn(0L, if (moving) 250L else 33L)
    return 1f - retention.pow(dt / 33.333f)
}

internal fun approachGauge(from: Float, target: Float, factor: Float): Float {
    val value = from + (target - from) * factor
    return if (abs(value - target) < 0.25f) target else value
}

/** Turn indicators follow the vehicle bit. Other custom lamps retain their authored period. */
internal val ThemeWidget.blinksLocally: Boolean
    get() = type == WidgetType.LAMP && blinkMs > 0 &&
        lampKey != "turn_left" && lampKey != "turn_right"

/**
 * Worker-owned projection of the live scene. Raw frame data and diagnostics only
 * invalidate explicit subscribers. Visibility includes all ancestor conditions.
 */
class LiveScene(val theme: ThemePackage) {
    // The compositor uses the authored theme's identity as the scene lifetime.
    internal val renderLayout = theme.renderLayout
    private val paletteBound = renderLayout.widgets.any { it.colorRole != null }
    internal val compiled = theme.baked ?: ThemeCompiler.compile(theme)
    private val nodes = compiled.nodes
    private val index = compiled.index
    private val screen = PaintArea(0, 0, theme.manifest.width, theme.manifest.height)
    private val effects = nodes.indices.filter { nodes[it].widget.effects != null }
        .map { LiveEffect(it, nodes[it].widget, screen) }
    private val effectMap = effects.associateBy { nodes[it.index].widget.id }
    internal fun effect(id: String) = effectMap[id]
    private var runtimeDeadline = Long.MAX_VALUE
    private var bindings = BindingFrame.empty
    internal var previousBindings = BindingFrame.empty
        private set

    internal fun activateBindings() {
        BindingFrame.current = bindings
        if (!index.media.isEmpty) ThemeMediaState.current = mediaValues
    }
    private val eligible = BitSet()
    private val drawable = BitSet()
    private val hits = BitSet()
    private val candidates = BitSet()
    internal val dirty = BitSet()
    internal var repaintAll = true
        private set

    private val visible = BitSet()
    private val visibilityChanges = BitSet()
    internal val base = ArrayList<ThemeWidget>()
    internal val tracks = ArrayList<ThemeWidget>()
    private val baked = BitSet()
    internal val normal = ArrayList<ThemeWidget>()
    internal val safety = ArrayList<ThemeWidget>()
    /** Fullscreen external video (e.g. CarPlay Ultra): keep only lamp language on top of the video. */
    internal val ultraSafety = ArrayList<ThemeWidget>()
    internal var baseDirty = true
    internal var speed = 0f
    internal var power = 0f
    internal var frameTime = 0L
    private var last: StandardVehicleState? = null
    internal var previous: StandardVehicleState? = null
        private set

    internal var previousSpeed = 0f
        private set

    internal var previousPower = 0f
        private set

    private var speedVisible = false
    private var powerVisible = false
    private var speedAnimated = false
    private var powerAnimated = false
    private val blinking = ArrayList<Int>()
    private val instruments = ArrayList<Int>()
    // Only visible wallpaper nodes participate. The decoded pixels belong to the current
    // frame, never to the baked layout or the immutable theme shared with the editor.
    private val backgrounds = nodes.indices.filter { nodes[it].widget.wallpaper != null }
    internal val wallpapers = LinkedHashMap<String, WallpaperStyle>()
    internal val videoFrames = HashMap<String, WallpaperFrame>()
    internal val gpuVideoFrames = HashMap<String, Long>()
    internal fun wallpaperChanged(id: String) {
        for (i in backgrounds) if (nodes[i].widget.id == id && drawable[i]) dirty.set(i)
    }

    /** A periodic wake is only a minimum redraw rate. The original full video pass
     * evaluates continuous animation at the current frame time, even between wakes. */
    internal fun refreshVideoAnimations(movie: ThemeWidget) {
        // Keep a lamp-only patch small when a critical edge deferred the movie.
        if (backgrounds.none { dirty[it] && nodes[it].widget === movie }) return
        for (i in instruments) {
            val kind = nodes[i].widget.component ?: continue
            if ((kind == ClusterComponent.ENERGY_FLOW && (last?.energyFlowCode ?: 0) > 0) ||
                (kind.group == ComponentGroup.MEDIA && mediaTickVisible) ||
                (kind.group == ComponentGroup.NAV && navSnapshot !== ClusterNavSnapshot.EMPTY)) {
                dirty.set(i)
            }
        }
    }

    private class Sequence(val rule: WallpaperRule, val start: Long)
    private val sequences = HashMap<String, Sequence>()
    var nextWallpaperChange = Long.MAX_VALUE
        private set

    private fun updateWallpapers(s: StandardVehicleState, nav: ClusterNavSnapshot, now: Long) {
        nextWallpaperChange = Long.MAX_VALUE
        for (i in backgrounds) {
            val w = nodes[i].widget
            val rule = if (drawable[i]) w.wallpaper?.match(s, s.themeDark, nav.mode == NavMode.NAVIGATING, nav.mode == NavMode.CRUISE) else null
            val selected = if (rule == null || rule.additionalStyles.isEmpty()) {
                sequences.remove(w.id)
                rule?.style
            } else {
                // An unrelated car update must not restart the slide. Hidden pages own no timer.
                val previous = sequences[w.id]
                val sequence = if (previous?.rule === rule && previous.start <= now) previous
                    else Sequence(rule, now).also { sequences[w.id] = it }
                val elapsed = now - sequence.start
                val duration = rule.intervalSeconds * 1000L
                nextWallpaperChange = min(nextWallpaperChange, now + (duration - elapsed % duration))
                rule.styles[((elapsed / duration) % rule.styles.size).toInt()]
            }
            if (wallpapers[w.id] === selected) continue
            if (selected == null) wallpapers.remove(w.id) else wallpapers[w.id] = selected
            videoFrames.remove(w.id)
            gpuVideoFrames.remove(w.id)
            // Include the old rectangle when a rule stops matching.
            dirty.set(i)
        }
    }
    internal var navSnapshot = ClusterNavSnapshot.EMPTY
        private set
    private var navMapVersion = -1L
    internal var media: L31MusicRenderState? = null
        private set
    private val wideCard = theme.manifest.id == NAV_WIDE_THEME_ID
    val usesMusic = wideCard || !index.media.isEmpty || nodes.any { it.widget.component?.group == ComponentGroup.MEDIA }
    internal var previousMediaValues = ThemeMediaState.empty
        private set
    private var mediaValues = ThemeMediaState.empty
    internal var ambientFrameTime = 0L
        private set
    internal var wideCardDirty = false
        private set
    internal var wideCardVisible = false
        private set
    private var timedMediaVisible = false
    private var timedRuleActive = false
    private var bayVisible = false
    private var bayMode: L31RightBayMode? = null
    private var visualPrefs = L31VisualPrefs()
    private val scrollingWidgets = HashSet<String>()
    val lyricsScrolling: Boolean get() = scrollingWidgets.isNotEmpty()
    internal fun setScrolling(id: String, active: Boolean) {
        if (active) scrollingWidgets.add(id) else scrollingWidgets.remove(id)
    }
    val mediaTickVisible: Boolean get() = timedMediaVisible || timedRuleActive || wideCardVisible ||
        bayMode == L31RightBayMode.MUSIC
    var officialTopVisible = false
        private set
    var assistRoadVisible = false
        private set
    var navigationRoadVisible = false
        private set
    private val activeAmbient = BitSet()
    val ambientVisible: Boolean get() = !activeAmbient.isEmpty
    var navRoadVisible = false
        private set
    var navigationVisible = false
        private set
    internal var roadAdvance = false
        private set
    internal var allowNavRoadSimSpeed = false
        private set
    internal var allowNavRoadOfflineFallback = false
        private set
    private var dateVisible = false
    var dateText = ""
        private set
    private var nextDateCheck = 0L
    private var lastMotionTime = 0L
    private var nextMediaCheck = Long.MAX_VALUE
    var moving = false
        private set

    /** Numeric readouts may have an unsettled cache but never require animation ticks. */
    val needsMotionFrames: Boolean
        get() {
            val state = last ?: return false
            return (speedAnimated && speed != state.speedKmh.toFloat()) ||
                (powerAnimated && power != state.powerPct.toFloat()) || effects.any { it.needsTick }
        }

    var nextBlink = Long.MAX_VALUE
        private set

    private fun selectLayout(s: StandardVehicleState) {
        val layout = compiled.layout(s.curPage, s.themeDark)
        eligible.clear()
        visible.clear()
        base.clear()
        tracks.clear()
        baked.clear()
        for (i in nodes.indices) {
            when (layout[i]) {
                Layer.ABSENT,
                Layer.COVERED -> continue
                Layer.BASE -> {
                    base.add(nodes[i].widget)
                    baked.set(i)
                }
                Layer.TRACK -> tracks.add(nodes[i].widget)
                Layer.DRAW -> Unit
            }
            eligible.set(i)
        }
        baseDirty = true
    }

    internal fun intersecting(damage: DirtyRects): BitSet {
        compiled.grid.query(damage, hits)
        hits.and(drawable)
        return hits
    }

    private fun project(s: StandardVehicleState) {
        normal.clear()
        safety.clear()
        ultraSafety.clear()
        timedMediaVisible = false
        bayVisible = false
        officialTopVisible = false
        dateVisible = false
        assistRoadVisible = false
        navigationRoadVisible = false
        navRoadVisible = false
        navigationVisible = eligible.intersects(index.navigation)
        blinking.clear()
        instruments.clear()
        speedVisible = false
        powerVisible = false
        speedAnimated = false
        powerAnimated = false
        drawable.clear()
        drawable.or(visible)
        drawable.andNot(baked)
        var cursor = drawable.nextSetBit(0)
        while (cursor >= 0) {
            val i = cursor
            cursor = drawable.nextSetBit(i + 1)
            val w = nodes[i].widget
            if (w.topSafety) {
                safety.add(w)
                if (w.isSafetyLamp) ultraSafety.add(w)
            } else normal.add(w)
            val component = w.component
            if (component != null) {
                instruments.add(i)
                if (component.group == ComponentGroup.NAV) navigationVisible = true
                if (component.usesRoad) {
                    navRoadVisible = true
                    if (component == ClusterComponent.ASSIST_ROAD) assistRoadVisible = true
                    else navigationRoadVisible = true
                }
                if (component.isSafetyTopBar) officialTopVisible = true
                if (component == ClusterComponent.DATE) dateVisible = true
                if (component == ClusterComponent.NAV_BAY) bayVisible = true
                else if (component.group == ComponentGroup.MEDIA && component != ClusterComponent.COVER)
                    timedMediaVisible = true
            }
            if (w.binding.isTimedMediaSignal) timedMediaVisible = true
            if (w.blinksLocally && s.hasLamp(w.lampKey)) blinking.add(i)
            if (w.binding == "speed_kmh") {
                speedVisible = true
                speedAnimated = speedAnimated || w.usesGaugeMotion
            }
            if (w.binding == "power_pct") {
                powerVisible = true
                powerAnimated = powerAnimated || w.usesGaugeMotion
            }
        }
        if (scrollingWidgets.isNotEmpty()) {
            scrollingWidgets.removeAll { id -> instruments.none { nodes[it].widget.id == id } }
        }
    }

    /**
     * True only when a visual input changed. The caller also wakes at nextBlink and while needsMotionFrames is true.
     */
    fun update(
        s: StandardVehicleState, now: Long, reset: Boolean = false,
        nav: ClusterNavSnapshot = ClusterNavSnapshot.EMPTY,
        music: L31MusicRenderState? = null,
        advanceRoad: Boolean = false,
        navDue: Boolean = false,
        allowSimSpeed: Boolean = false,
        allowOfflineFallback: Boolean = false,
        advanceMotion: Boolean = true,
        // Null keeps clients that manually publish ThemeMediaState on the vehicle clock working.
        mediaDirty: Boolean? = null,
        ambientDue: Boolean = false,
        musicIntervalMs: Long = 200L,
        prefs: L31VisualPrefs = visualPrefs,
        overlayNeedsDate: Boolean = false,
    ): Boolean {
        allowNavRoadSimSpeed = allowSimSpeed
        allowNavRoadOfflineFallback = allowOfflineFallback
        val old = last
        val paletteChanged = visualPrefs.colorTone != prefs.colorTone ||
            visualPrefs.followVehicleDayNight != prefs.followVehicleDayNight ||
            visualPrefs.manualDayMode != prefs.manualDayMode
        var changed = reset || old == null || s.themeDark != old.themeDark || s.curPage != old.curPage ||
            (paletteBound && paletteChanged)
        repaintAll = changed
        previous = old
        previousSpeed = speed
        previousPower = power
        dirty.clear()
        visibilityChanges.clear()
        if (changed) selectLayout(s)
        index.select(candidates, old, s, changed)
        candidates.and(eligible)
        val oldMedia = media
        val newMedia = if (usesMusic) music else null
        val legacySignals = mediaDirty == null && oldMedia == null && newMedia == null
        val clockPoll = legacySignals && old != null && old.clockText != s.clockText
        val musicChanged = usesMusic && (mediaDirty == true || oldMedia !== newMedia && oldMedia != newMedia)
        val playing = newMedia?.snapshot?.let { it.hasTrack && it.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING } == true
        // Only a visibly scrolling synchronized line needs positions between media samples.
        val progressDue = playing && (now >= nextMediaCheck || advanceMotion && effects.any { it.needsLyricTick })
        previousMediaValues = mediaValues
        if (!index.media.isEmpty) {
            // Read once before applying visibility rules, including inherited media conditions.
            // A newly eligible page must start at the current position, even while the old page slept.
            if (!legacySignals) {
                ThemeMediaState.current = mediaValues
                if (changed || musicChanged || progressDue || candidates.intersects(index.media)) {
                    if (newMedia == null) ThemeMediaState.reset()
                    else ThemeMediaState.update(newMedia, now, copyCover = eligible.intersects(index.covers))
                }
            }
            mediaValues = ThemeMediaState.current
            if (clockPoll || mediaValues !== previousMediaValues) {
                candidates.or(index.media)
                candidates.and(eligible)
            }
        }
        // Visibility (including a hidden parent) must also react to an independent data source.
        previousBindings = bindings
        val navActive = index.navigation.intersects(eligible)
        val runtimeActive = index.runtime.intersects(eligible)
        val runtimeDue = runtimeActive && (repaintAll || runtimeDeadline == Long.MAX_VALUE || now >= runtimeDeadline)
        val navRefresh = navActive && (repaintAll || nav !== bindings.nav || navDue ||
            now / 1000 != frameTime / 1000)
        val mediaRefresh = index.extraMedia.intersects(eligible) && (repaintAll || musicChanged || progressDue)
        if (!runtimeActive) runtimeDeadline = Long.MAX_VALUE
        // 告警抢占与方向盘翻页可以在曲目和车况都未更新时独立改变副舱。
        val selectedBay = if (index.bayRules.intersects(eligible))
            L31AuroraWingLogic.selectedBay(s, prefs, newMedia) else null
        // A switch from a tire warning to critical details keeps ALERT_S5, but
        // requires different child nodes. Manual page changes can happen without telemetry.
        val alerts = when {
            !index.alerts.intersects(eligible) -> AlertSnapshot.unavailable
            old === s && !repaintAll -> bindings.alerts
            else -> AlertSnapshot.read(s, bindings.alerts)
        }
        val alertsChanged = alerts !== bindings.alerts
        val bayRulesChanged = selectedBay != bindings.selectedBay
        if (runtimeDue || navRefresh || mediaRefresh || repaintAll || bayRulesChanged || alertsChanged) {
            val values = if (runtimeDue) {
                val wall = System.currentTimeMillis()
                runtimeDeadline = now + 1000L - wall % 1000L
                RuntimeBindings.sample(wall)
            } else if (runtimeActive) bindings.runtime else emptyMap()
            bindings = BindingFrame(if (navActive) nav else ClusterNavSnapshot.EMPTY, now, newMedia,
                values, selectedBay, alerts, mediaValues.lyrics)
            if (alertsChanged) candidates.or(index.alerts)
            if (bayRulesChanged) candidates.or(index.bayRules)
            if (runtimeDue) candidates.or(index.runtime)
            if (navRefresh) candidates.or(index.navigation)
            if (mediaRefresh) candidates.or(index.extraMedia)
            candidates.and(eligible)
        }
        BindingFrame.current = bindings
        for (effect in effects) {
            effect.beginFrame(repaintAll)
            if (effect.deadline <= now || advanceMotion && effect.needsTick) candidates.set(effect.index)
        }
        if (changed || !candidates.isEmpty) {
            var rebuild = changed
            var cursor = candidates.nextSetBit(0)
            while (cursor >= 0) {
                val i = cursor
                cursor = candidates.nextSetBit(i + 1)
                val w = nodes[i].widget
                var shown = nodes[i].enabled(s)
                if (w.effects != null) {
                    val effect = effectMap.getValue(w.id)
                    if (effect.update(shown, s, now)) dirty.set(i)
                    shown = effect.frame != null
                }
                if (visible[i] != shown) {
                    visible[i] = shown
                    visibilityChanges.set(i)
                    dirty.set(i)
                    changed = true
                    rebuild = true
                }
                if (shown && old != null && (
                        (old !== s && contentChanged(w, old, s, nav, now)) ||
                            (bindings !== previousBindings && dynamicChanged(w)) ||
                            (clockPoll && w.binding.startsWith("media_")) ||
                            (index.media[i] && mediaValues !== previousMediaValues && mediaContentChanged(w))
                    )) {
                    dirty.set(i)
                    changed = true
                    if (w.blinksLocally) rebuild = true
                }
            }
            if (rebuild) project(s)
            if (changed || candidates.intersects(index.timedMediaRules)) {
                timedRuleActive = timedRuleCanReveal(s)
            }
        }
        if (backgrounds.isNotEmpty()) updateWallpapers(s, nav, now)
        if (!index.ambient.isEmpty) {
            // An active wallpaper replaces the drifting album background on the same node.
            activeAmbient.clear()
            activeAmbient.or(index.ambient)
            activeAmbient.and(drawable)
            for (i in backgrounds) if (nodes[i].widget.id in wallpapers) activeAmbient.clear(i)
            if (ambientDue) dirty.or(activeAmbient)
            if (ambientVisible && (repaintAll || dirty.intersects(activeAmbient))) ambientFrameTime = now
        }
        media = newMedia
        val wasVisible = wideCardVisible
        wideCardVisible = wideCard && newMedia.wideCardVisible
        wideCardDirty = wasVisible != wideCardVisible ||
            (wideCardVisible && (progressDue || musicChanged && musicWidgetChanged(ClusterComponent.MUSIC, oldMedia, newMedia)))
        if (wideCardDirty) changed = true

        val animate = advanceMotion || reset || old == null
        val factor = when {
            reset || old == null -> 1f
            !animate -> 0f
            else -> gaugeFactor(now - lastMotionTime, needsMotionFrames, .72f)
        }
        if (animate) lastMotionTime = now
        speed = approachGauge(speed, s.speedKmh.toFloat(), if (speedVisible) factor else 1f)
        power = approachGauge(power, s.powerPct.toFloat(), if (powerVisible) factor else 1f)
        moving = speed != s.speedKmh.toFloat() || power != s.powerPct.toFloat()
        if (speedAnimated && previousSpeed != speed) dirty.or(index.speed)
        if (powerAnimated && previousPower != power) dirty.or(index.power)

        val oldBayMode = bayMode
        bayMode = if (!bayVisible) null else selectedBay ?: L31AuroraWingLogic.selectedBay(s, prefs, media)
        // 同级故障互换时文案也会改变，手动翻到音乐或行程后同样要更新标题旁的提醒。
        val reminderChanged = bayVisible && old != null && old !== s &&
            L31AuroraWingLogic.panelAlerts(old) != L31AuroraWingLogic.panelAlerts(s)
        val inspectionChanged = visualPrefs.inspectAll45Lamps != prefs.inspectAll45Lamps
        if (paletteChanged) dirty.or(index.dial)
        visualPrefs = prefs
        nextMediaCheck = when {
            !mediaTickVisible || !playing -> Long.MAX_VALUE
            progressDue || repaintAll || nextMediaCheck == Long.MAX_VALUE -> now + musicIntervalMs.coerceAtLeast(1L)
            else -> nextMediaCheck
        }
        nextBlink = min(nextMediaCheck, runtimeDeadline)
        for (effect in effects) nextBlink = min(nextBlink, effect.deadline)
        if (navActive && nav !== ClusterNavSnapshot.EMPTY)
            nextBlink = min(nextBlink, now + 1000L - now % 1000L)
        for (i in blinking) {
            val w = nodes[i].widget
            val phase = now / w.blinkMs
            if ((phase xor (frameTime / w.blinkMs)) and 1L != 0L) dirty.set(i)
            nextBlink = min(nextBlink, (phase + 1) * w.blinkMs)
        }
        // 外部叠加的顶栏也需要跨日刷新，即使布局本身没有仪表节点。
        val oldDate = dateText
        if (overlayNeedsDate || officialTopVisible || dateVisible) {
            if (repaintAll || now >= nextDateCheck) {
                dateText = instrumentDate()
                nextDateCheck = now + 1000L
            }
            nextBlink = min(nextBlink, nextDateCheck)
        }
        val dateChanged = oldDate != dateText
        if (overlayNeedsDate && dateChanged) changed = true
        if (instruments.isNotEmpty()) {
            updateInstruments(s, now, nav, oldMedia, advanceRoad, navDue, musicChanged, progressDue,
                paletteChanged, oldBayMode != bayMode || reminderChanged, dateChanged, inspectionChanged)
        }
        frameTime = now
        last = s
        return changed || !dirty.isEmpty
    }

    // Timed events share the same monotonic clock as the built-in renderer. Hidden pages
    // do not subscribe to a ticker. Only the affected component rectangle is invalidated.
    private fun updateInstruments(
        s: StandardVehicleState, now: Long, nav: ClusterNavSnapshot,
        oldMedia: L31MusicRenderState?, advance: Boolean, navDue: Boolean,
        musicChanged: Boolean, progressDue: Boolean,
        paletteChanged: Boolean, bayChanged: Boolean, dateChanged: Boolean, inspectionChanged: Boolean,
    ) {
        val oldNav = navSnapshot
        navSnapshot = nav
        val newNavMapVer = NavMapOverlayHub.version
        val navMapChanged = navMapVersion != newNavMapVer
        navMapVersion = newNavMapVer
        roadAdvance = advance
        fun blink(index: Int, half: Long?) {
            if (half == null) return
            if (now / half != frameTime / half) dirty.set(index)
            nextBlink = min(nextBlink, now + half - now % half)
        }
        // All projected road leaves share the same vehicle sample and blink phase.
        val assist = NavDriverAssist.forVehicle(s)
        val changingLane = assist != null && assist.laneChange in 1..2
        for (i in instruments) {
            val w = nodes[i].widget
            val type = w.component ?: continue
            if (paletteChanged && (type.isOfficialRoad || type.isOfficialWing)) dirty.set(i)
            if (type == ClusterComponent.NAV_MAP && navMapChanged) dirty.set(i)
            if (type.group == ComponentGroup.NAV && navWidgetChanged(w, oldNav, nav, now, frameTime, navDue))
                dirty.set(i)
            if (advance && type.usesRoad) dirty.set(i)
            if (type.group == ComponentGroup.MEDIA) {
                val bay = type == ClusterComponent.NAV_BAY
                if (bay && bayChanged) dirty.set(i)
                if ((!bay || bayMode == L31RightBayMode.MUSIC) &&
                    ((musicChanged && musicWidgetChanged(type, oldMedia, media)) ||
                        (progressDue && type != ClusterComponent.COVER))) dirty.set(i)
            }
            if (dateChanged && (type == ClusterComponent.DATE || type.isSafetyTopBar)) dirty.set(i)
            if (inspectionChanged && type.isSafetyTopBar) dirty.set(i)
            when (type) {
                // Only projected widgets with moving arrows need a tick. State edges are handled by changed().
                ClusterComponent.ENERGY_FLOW -> if ((s.energyFlowCode ?: 0) > 0) blink(i, 66L)
                ClusterComponent.CRUISE, ClusterComponent.NAV_LEFT_WING, ClusterComponent.TAKEOVER -> {
                    val cruise = type != ClusterComponent.TAKEOVER &&
                        NavDriverAssist.visibleIndicator(assist) == 1
                    val takeover = type != ClusterComponent.CRUISE && NavAssistDisplay.takeoverFor(s) in 2..3
                    if (cruise || takeover) blink(i, NavAssistDisplay.HALF_PERIOD_MS)
                }
                ClusterComponent.NAVIGATION, ClusterComponent.NAV_LANES, ClusterComponent.ASSIST_ROAD,
                ClusterComponent.LANE_CHANGE -> if (changingLane)
                    blink(i, NavAssistDisplay.HALF_PERIOD_MS)
                ClusterComponent.INDICATOR -> blink(i, F510sSafetyOverlayRenderer.blinkHalfPeriodMs(w.lampKey, s))
                ClusterComponent.SAFETY_BAR, ClusterComponent.NAV_TOP_BAR -> {
                    blink(i, F510sSafetyOverlayRenderer.blinkHalfPeriodMs("hdc", s))
                    blink(i, F510sSafetyOverlayRenderer.blinkHalfPeriodMs("adas_collision", s))
                }
                else -> Unit
            }
        }
    }

    // A hidden threshold such as gt:media.progress:50 can become true without another bridge
    // packet. Ignore it when a different parent condition or the selected page hides the node.
    private fun timedRuleCanReveal(state: StandardVehicleState): Boolean {
        var i = index.timedMediaRules.nextSetBit(0)
        while (i >= 0) {
            val node = nodes[i]
            if (eligible[i] && node.widget.lampVisible(state) &&
                node.rules.all { it.key.isTimedMediaSignal || it.matches(state) }) return true
            i = index.timedMediaRules.nextSetBit(i + 1)
        }
        return false
    }

    private fun mediaContentChanged(w: ThemeWidget): Boolean {
        val a = previousMediaValues
        val b = mediaValues
        if (w.dynamic == DYNAMIC_COVER || (w.dynamic == DYNAMIC_COVER_AMBIENT && w.id !in wallpapers)) {
            if (a.coverBitmap !== b.coverBitmap || a.coverRevision != b.coverRevision) return true
            if (w.dynamic == DYNAMIC_COVER_AMBIENT && a.playing != b.playing && b.coverBitmap != null) return true
        }
        if (!w.binding.startsWith("media_")) return false
        return if (w.type == WidgetType.TEXT && w.precision < 0) a.text(w.binding) != b.text(w.binding)
        else a.number(w.binding) != b.number(w.binding) || a.text(w.binding) != b.text(w.binding)
    }

    private fun musicWidgetChanged(
        kind: ClusterComponent, old: L31MusicRenderState?, next: L31MusicRenderState?,
    ): Boolean {
        if (old == null || next == null) return old !== next
        val a = old.snapshot
        val b = next.snapshot
        val cover = old.coverBitmap !== next.coverBitmap || old.coverRevision != next.coverRevision
        if (kind == ClusterComponent.COVER) return cover
        val position = a.positionMs != b.positionMs || a.positionCapturedElapsedMs != b.positionCapturedElapsedMs ||
            a.playbackSpeed != b.playbackSpeed || a.durationMs != b.durationMs
        val playback = a.hasTrack != b.hasTrack || a.playbackState != b.playbackState
        if (kind == ClusterComponent.MUSIC_PROGRESS) return playback || position
        val track = a.title != b.title || a.artist != b.artist
        if (kind == ClusterComponent.TRACK) return track || playback || position && b.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING
        val lyrics = old.lyrics != next.lyrics || a.lyricsRevision != b.lyricsRevision
        if (kind == ClusterComponent.LYRICS) return lyrics || position || playback || old.stateVersion != next.stateVersion
        return cover || playback || position || track || lyrics
    }

    /** A disappearing node still owns pixels on the previous canvas. */
    internal fun dirtyWidgets(
        visit: (widget: ThemeWidget, shown: Boolean, toggled: Boolean) -> Unit
    ) {
        var i = dirty.nextSetBit(0)
        while (i >= 0) {
            if (visible[i] || visibilityChanges[i])
                visit(nodes[i].widget, visible[i], visibilityChanges[i])
            i = dirty.nextSetBit(i + 1)
        }
    }

    private fun dynamicChanged(w: ThemeWidget): Boolean {
        val key = w.binding
        if (key.startsWith("alert.item.")) return previousBindings.alerts !== bindings.alerts
        if (key.isAlertBinding) return previousBindings.text(key) != bindings.text(key)
        if (!(key.isNavBinding || key.isRuntimeBinding || key.isExtraMedia)) return false
        // The service name fits into the space remaining after the distance.
        if (key == "nav.sapaName" && w.isFooterText &&
            previousBindings.number("nav.sapaDist") != bindings.number("nav.sapaDist")) return true
        if (key == "nav.diagnostics.connectionState" && w.visual == NavigationPart.CONNECTION)
            return NavigationPart.connectionHint(previousBindings.nav) != NavigationPart.connectionHint(bindings.nav)
        return if (w.type == WidgetType.TEXT && w.precision < 0) previousBindings.text(key) != bindings.text(key)
            else previousBindings.number(key) != bindings.number(key) || previousBindings.text(key) != bindings.text(key)
    }

    private fun contentChanged(
        w: ThemeWidget,
        a: StandardVehicleState,
        b: StandardVehicleState,
        nav: ClusterNavSnapshot,
        now: Long,
    ): Boolean {
        if (w.modeTint && a.driveModeDisplay != b.driveModeDisplay) return true
        if (w.binding == "soc" && (w.type == WidgetType.PROGRESS_BAR || w.isWingLeaf ||
            w.component == ClusterComponent.SEGMENTS || w.visual == GaugeTemplates.SEGMENT_TRACK) &&
            a.socStyleChanged(b)) return true
        if (w.isDialPower && (a.powerKw != b.powerKw || a.powerPct != b.powerPct)) return true
        if (w.visual == OfficialOdometer.TOTAL_UNIT && (a.odoKm != b.odoKm || a.vehicleFresh != b.vehicleFresh)) return true
        if (w.visual == OfficialOdometer.TRIP_CAPTION && (a.tripKm != b.tripKm || a.vehicleFresh != b.vehicleFresh)) return true
        if ((w.visual == OfficialDial.NEEDLE || w.visual == OfficialDial.TRAIL_KEY) &&
            Signals.number(w.binding, a) != Signals.number(w.binding, b)) return true
        if (w.type == WidgetType.PAGE_CARD) return pageChanged(a, b)
        if (w.carSkin?.custom == true) return w.carSkin.changed(a, b)
        // A bay mode switch is handled separately after resolving media and vehicle alerts.
        // Do not repaint hidden trip data or throttle music for an unrelated indicator.
        if (w.component == ClusterComponent.NAV_BAY) {
            if (a.modelId != b.modelId || a.driveModeDisplay.paletteKey != b.driveModeDisplay.paletteKey) return true
            return when (bayMode) {
                L31RightBayMode.TRIP -> ClusterComponent.TRIP.changed(a, b)
                L31RightBayMode.TPMS, L31RightBayMode.ALERT_S5 -> a.tireDataChanged(b)
                else -> false
            }
        }
        if (w.component != null && !w.component.isMeter) {
            val parkingLayer = w.component.usesRoad && (a.parkingRadar != null || b.parkingRadar != null) &&
                NavParkingRadar.usesLayer(w, nav, now)
            return w.component.changed(a, b, parkingLayer)
        }
        if (a.vehicleFresh != b.vehicleFresh && w.binding.isNotEmpty() && !w.binding.isMediaBinding &&
            !w.binding.isNavBinding && !w.binding.isRuntimeBinding) return true
        if (w.binding in InstrumentSignals.names) {
            return if (w.type == WidgetType.TEXT) {
                InstrumentSignals.text(w.binding, a) != InstrumentSignals.text(w.binding, b) ||
                    w.protectText(a) != w.protectText(b)
            } else Signals.number(w.binding, a) != Signals.number(w.binding, b)
        }
        if (w.lampKey == "ALL_STRIP") return a.lampStripChanged(b)
        if (w.lampKey.isNotEmpty() && a.hasLamp(w.lampKey) != b.hasLamp(w.lampKey)) return true
        return when (w.binding) {
            "",
            "page_label" -> false
            "speed_kmh" -> w.type == WidgetType.TEXT && a.speedKmh != b.speedKmh
            "power_pct" -> w.type == WidgetType.TEXT && a.powerPct != b.powerPct
            "gear",
            "gear_strip" -> a.gear != b.gear || a.gearValid != b.gearValid
            "clock" -> a.clockText != b.clockText
            "odo_km",
            "odo_short" -> a.odoKm != b.odoKm
            "trip_km" -> a.tripKm != b.tripKm
            "odo_trip" -> a.odoKm != b.odoKm || a.tripKm != b.tripKm
            "powertrain_mode" -> a.powertrain != b.powertrain || a.driveModeDisplay != b.driveModeDisplay
            "drive_mode" -> a.driveMode != b.driveMode || a.modelId != b.modelId
            "lamp_primary" -> a.activeLamps != b.activeLamps || a.driveMode != b.driveMode
            "fault_codes" -> RuntimeSignals.faultCodes(a) != RuntimeSignals.faultCodes(b)
            "fault_active" -> RuntimeSignals.faultActive(a) != RuntimeSignals.faultActive(b)
            "soc_range" -> a.soc != b.soc || a.evRangeKm != b.evRangeKm
            else -> Signals.number(w.binding, a) != Signals.number(w.binding, b)
        }
    }

    private fun pageChanged(a: StandardVehicleState, b: StandardVehicleState): Boolean =
        a.faultPopupId != b.faultPopupId || a.modelId != b.modelId ||
            when (b.curPage) {
                0 ->
                    a.pageDoors() != b.pageDoors() ||
                        a.driveStatusText() != b.driveStatusText()
                1 ->
                    a.evRangeKm != b.evRangeKm ||
                        a.pageShowsFuel != b.pageShowsFuel ||
                        (b.pageShowsFuel && a.fuelRangeKm != b.fuelRangeKm) ||
                        a.powerKw != b.powerKw ||
                        a.tripKm != b.tripKm
                2 -> a.tireDataChanged(b)
                4 -> a.adasPopupId != b.adasPopupId
                else ->
                    a.modelId != b.modelId ||
                        a.powertrain != b.powertrain ||
                        a.odoKm != b.odoKm ||
                        (b.pageShowsFuel && a.hevOdoKm != b.hevOdoKm) ||
                        a.lampWord1 != b.lampWord1 ||
                        a.lampWord2 != b.lampWord2 ||
                        a.swVersion != b.swVersion
            }
}
