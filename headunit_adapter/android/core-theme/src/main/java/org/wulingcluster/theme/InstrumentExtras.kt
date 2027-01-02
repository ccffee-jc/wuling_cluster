package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.F510sAmapNavVectorLogic as Nav
import org.wulingcluster.theme.F510sNavWidgetLayout as Layout
import org.wulingcluster.theme.L31AuroraWingLogic as Wing
import org.wulingcluster.theme.L31AuroraWingPalette.Companion.withAlpha

/** 每个绘制器独占缓存。组件收到本帧快照，在节点局部坐标中绘制，不自行订阅导航或媒体。 */
internal class InstrumentExtras {
    private var road: OfficialRoadComponents? = null
    fun holdVehicleRoad(nowMs: Long) = road?.holdVehicleRoad(nowMs)
    private var wings: OfficialWingComponents? = null
    private val wingRenderer get() = wings ?: OfficialWingComponents().also { wings = it }
    val officialWing: L31AuroraWingRenderer get() = wingRenderer.wing
    private var lastTopBarError: String? = null
    private var navRenderer: F510sAmapNavVectorRenderer? = null
    private var albumRenderer: L31AuroraWingRenderer? = null
    private val navigation get() = navRenderer ?: F510sAmapNavVectorRenderer().also { navRenderer = it }
    private val labelStyle = F510sNavVisualStyle()
    private val cardLyrics = NavBayLyricCanvas(NavLyricLayout.CARD)
    private val standaloneLyrics = NavBayLyricCanvas(NavLyricLayout.STANDALONE)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cardClip = Path()
    private val needle = Path()
    private var needleRadius = Float.NaN
    private var needleHalfWidth = Float.NaN
    private val oval = RectF()
    private val trailAlpha = IntArray(20) { withAlpha(0, (it + 1) / 20f) }
    private val elapsedLabel = DurationLabel()
    private val totalLabel = DurationLabel()
    private var lastTrip = Long.MIN_VALUE
    private var tripLabel = ""
    private var lastOdo = Long.MIN_VALUE
    private var odoLabel = ""
    private var lastHev = Long.MIN_VALUE
    private var hevLabel = ""

    fun lyricsScrolling(kind: ClusterComponent): Boolean = when (kind) {
        ClusterComponent.NAV_BAY -> wings?.lyricsScrolling == true
        ClusterComponent.MUSIC -> cardLyrics.isScrolling
        ClusterComponent.LYRICS -> standaloneLyrics.isScrolling
        else -> false
    }

    fun clear() {
        road?.clear()
        road = null
        wings?.clear()
        wings = null
        lastTopBarError = null
        navRenderer?.clearCache()
        navRenderer = null
        albumRenderer?.clearCache()
        albumRenderer = null
        labelStyle.clearCache()
        cardLyrics.reset()
        standaloneLyrics.reset()
    }

    fun draw(
        canvas: Canvas,
        kind: ClusterComponent,
        widget: ThemeWidget,
        state: StandardVehicleState,
        elapsedMs: Long,
        nav: ClusterNavSnapshot,
        music: L31MusicRenderState?,
        accent: Int,
        dateText: String,
        numeric: Float? = null,
        roadAdvance: Boolean = false,
        allowSimSpeed: Boolean = false,
        allowOfflineFallback: Boolean = false,
        prefs: L31VisualPrefs = L31VisualPrefs(),
        icons: ClusterIconProvider? = null,
        lampsOnly: Boolean = false,
        roadCar: Bitmap? = null,
        colorActive: Boolean = false,
    ) {
        if (kind.isOfficialRoad) {
            val renderer = road ?: OfficialRoadComponents().also { road = it }
            renderer.draw(canvas, kind, widget, state, elapsedMs, nav, prefs,
                roadAdvance, allowSimSpeed, allowOfflineFallback, roadCar)
            return
        }
        if (kind.isOfficialWing) {
            val result = wingRenderer.draw(canvas, kind, widget, state, elapsedMs, prefs, music, dateText, icons,
                lampsOnly = lampsOnly,
                decorationsOnly = kind == ClusterComponent.NAV_BACKDROP &&
                    widget.wallpaper?.resolve(state, state.themeDark, nav.mode == NavMode.NAVIGATING) != null)
            // 仅顶栏有安全回执。其他分区重绘时保留诊断，避免同一故障逐帧重复输出。
            if (result != null && result.errorReason != lastTopBarError) {
                lastTopBarError = result.errorReason
                result.errorReason?.let { Log.w("InstrumentExtras", "官方导航顶栏绘制异常 $it") }
            }
            return
        }
        val palette = L31AuroraWingPalette.resolve(L31ColorTone.BLUE, !state.themeDark)
        val p = palette.m5
        val modeKey = state.driveModeDisplay.paletteKey
        val media = music.takeIf { Wing.hasValidMedia(it) }
        val guiding = nav.mode == NavMode.NAVIGATING
        val active = nav.mode != NavMode.STANDBY
        val footer = if (widget.visual == NavigationPart.FOOTER) NavFooterLayout.OFFICIAL else NavFooterLayout.STANDARD
        when (kind) {
            ClusterComponent.MAP_FULLBLEED -> {
                if (ThemeVisualRegistry.keyOf(widget) == "nav.card") {
                    // 卡片式自绘地图：按节点圆角裁剪，1280×480 场景等比例 cover 缩放居中裁入卡片。
                    // 进入本方法时画布已平移到控件左上角，这里必须用局部坐标（0..w, 0..h）。
                    val r = oval
                    r.set(0f, 0f, widget.width.toFloat(), widget.height.toFloat())
                    val saved = canvas.save()
                    try {
                        val radius = widget.cornerRadius.takeIf { it > 0f } ?: 20f
                        cardClip.rewind()
                        cardClip.addRoundRect(r, radius, radius, Path.Direction.CW)
                        canvas.clipPath(cardClip)
                        val scale = maxOf(r.width() / 1280f, r.height() / 480f)
                        val ox = r.left + (r.width() - 1280f * scale) / 2f
                        val oy = r.top + (r.height() - 480f * scale) / 2f
                        canvas.translate(ox, oy)
                        canvas.scale(scale, scale)
                        navigation.render(
                            canvas, nav, palette, modeKey, elapsedMs, state,
                            navRoadAdvance = roadAdvance,
                            allowNavRoadSimSpeed = allowSimSpeed,
                            allowNavRoadOfflineFallback = allowOfflineFallback,
                            fullBleed = true,
                            visualKey = ClusterComponent.MAP_FULLBLEED.defaultVisualKey,
                            visualParams = widget.paramsValue,
                        )
                    } finally {
                        canvas.restoreToCount(saved)
                    }
                } else {
                    navigation.render(
                        canvas, nav, palette, modeKey, elapsedMs, state,
                        navRoadAdvance = roadAdvance,
                        allowNavRoadSimSpeed = allowSimSpeed,
                        allowNavRoadOfflineFallback = allowOfflineFallback,
                        fullBleed = true,
                        visualKey = ThemeVisualRegistry.keyOf(widget),
                        visualParams = widget.paramsValue,
                    )
                }
            }
            ClusterComponent.NAV_TURN -> if (guiding) {
                navigation.prepareWidgets(palette, modeKey)
                if (widget.visual == NavigationPart.NEXT_TURN) {
                    canvas.fit(widget, Nav.CONTENT_LEFT, Layout.LIMIT_TOP, Nav.CONTENT_LEFT + 84f, Layout.LIMIT_BOTTOM) {
                        navigation.drawTurnPanel(canvas, nav, elapsedMs, widget.visual)
                    }
                } else {
                    val right = if (widget.visual == NavigationPart.COMPACT_TURN) Layout.EXIT_RIGHT_WITH_LIGHT + 4f
                        else Nav.CONTENT_RIGHT
                    canvas.fit(widget, Nav.CONTENT_LEFT, Nav.TBT_TOP, right, Nav.TBT_BOTTOM) {
                        navigation.drawTurnPanel(canvas, nav, elapsedMs, widget.visual)
                    }
                }
            }
            ClusterComponent.NAV_LIMIT -> if (active) {
                val limit = nav.guide?.limitedSpeed ?: return
                canvas.fit(widget, Layout.LIMIT_LEFT, Layout.LIMIT_TOP, Layout.LIMIT_RIGHT, Layout.LIMIT_BOTTOM) {
                    navigation.prepareWidgets(palette, modeKey).drawLimit(canvas, limit)
                }
            }
            ClusterComponent.NAV_LIGHT -> if (active) {
                val row = widget.visual == NavigationPart.CRUISE_LIGHTS
                val wide = row || widget.visual == NavigationPart.CRUISE_LIGHTS_ONLY
                canvas.fit(widget, if (wide) Nav.CONTENT_LEFT else Layout.SIGNAL_LEFT,
                    if (row) Nav.STAGE_TOP + 44f else Layout.SIGNAL_TOP, Layout.SIGNAL_RIGHT, Layout.SIGNAL_BOTTOM) {
                    navigation.prepareWidgets(palette, modeKey)
                    navigation.drawLightPanel(canvas, nav, elapsedMs, widget.visual)
                }
            }
            ClusterComponent.NAV_EVENTS -> if (active) {
                val inset = if (widget.visual == NavigationPart.EVENTS) NavigationPart.INSET else 0
                canvas.fit(widget, Layout.EVENT_LEFT - inset, Layout.EVENT_TOP - inset,
                    Layout.EVENT_RIGHT + inset, Layout.EVENT_BOTTOM + inset) {
                    navigation.prepareWidgets(palette, modeKey).drawEvent(canvas, nav.safetyAlert, nav.camera, elapsedMs)
                }
            }
            ClusterComponent.NAV_TRIP -> if (guiding && nav.guide != null) {
                canvas.fit(widget, Nav.CONTENT_LEFT, Layout.FOOTER_TOP, Layout.FOOTER_ETA_RIGHT, footer.bottom) {
                    navigation.prepareWidgets(palette, modeKey, footer).drawTrip(canvas, nav.guide)
                }
            }
            ClusterComponent.NAV_TRAFFIC -> if (guiding) {
                canvas.fit(widget, Layout.TMC_BAR_LEFT, footer.tickTop, Layout.TMC_BAR_RIGHT, footer.tickBottom) {
                    navigation.prepareWidgets(palette, modeKey, footer).drawHorizontalTmc(canvas, nav.tmc, elapsedMs)
                }
            }
            ClusterComponent.NAV_SERVICE -> if (guiding) {
                val inset = if (footer == NavFooterLayout.OFFICIAL) NavigationPart.INSET else 0
                canvas.fit(widget, Layout.SERVICE_LEFT - inset, Layout.FOOTER_TOP, Layout.SERVICE_RIGHT + inset, footer.bottom) {
                    navigation.prepareWidgets(palette, modeKey, footer).drawService(canvas, nav.guide)
                }
            }
            ClusterComponent.NAV_ROAD -> if (active) {
                val name = nav.guide?.curRoadName?.takeIf { it.isNotBlank() } ?: return
                canvas.fit(widget, 0f, 0f, 264f, 44f) {
                    label(canvas, name, 132f, 31f, 260f, 24f, p.ink, true, Paint.Align.CENTER)
                }
            }
            ClusterComponent.MUSIC -> canvas.fit(widget, 0f, 0f, 460f, 196f) {
                canvas.drawRoundRect(0f, 0f, 460f, 196f, 18f, 18f, ink(withAlpha(p.chip, .94f)))
                // 保留旧主题的 460×196 画布、曲名、进度和时长，紧凑排列上半区给歌词留出三行。
                cover(canvas, media, palette, 21f, 8f, 96f)
                canvas.offset(142f, 0f) { track(canvas, media, elapsedMs, p, accent) }
                canvas.offset(142f, 62f) { progress(canvas, media, elapsedMs, p, accent) }
                canvas.drawRect(16f, 111f, 444f, 112f, ink(p.div))
                if (media == null) cardLyrics.reset()
                else cardLyrics.draw(canvas, media, elapsedMs, frozen = false, p = p)
            }
            ClusterComponent.COVER -> canvas.fit(widget, 0f, 0f, 152f, 152f) {
                cover(canvas, media, palette, 0f, 0f, 152f)
            }
            ClusterComponent.TRACK -> canvas.fit(widget, 0f, 0f, 296f, 76f) {
                track(canvas, media, elapsedMs, p, accent)
            }
            ClusterComponent.MUSIC_PROGRESS -> canvas.fit(widget, 0f, 0f, 300f, 50f) {
                progress(canvas, media, elapsedMs, p, accent)
            }
            ClusterComponent.LYRICS -> if (media == null) standaloneLyrics.reset() else {
                canvas.fit(widget, 0f, 0f, 420f, 94f) {
                    standaloneLyrics.draw(canvas, media, elapsedMs, frozen = false, p = p)
                }
            }
            ClusterComponent.DATE -> canvas.fit(widget, 0f, 0f, 126f, 38f) {
                val date = dateText.ifBlank { instrumentDate() }
                label(canvas, date, 63f, 29f, 124f, 27f, p.ink, true, Paint.Align.CENTER)
            }
            ClusterComponent.TRIP -> canvas.fit(widget, 0f, 0f, 304f, 156f) {
                trip(canvas, state, p, accent)
            }
            ClusterComponent.NEEDLE, ClusterComponent.TRAIL, ClusterComponent.SEGMENTS -> {
                val value = numeric ?: Signals.number(widget.binding, state) ?: return
                if (!value.isFinite() || widget.max <= widget.min) return
                if (kind == ClusterComponent.SEGMENTS) {
                    val color = if (widget.binding == "soc" && state.lowBattery && !colorActive) p.red else accent
                    segments(canvas, widget, widget.fraction(widget.barValue(state, value)), p, color)
                } else {
                    dial(canvas, widget, widget.fraction(value), p, accent, kind == ClusterComponent.TRAIL)
                }
            }
            ClusterComponent.POWER_RAIL -> {
                val railOnly = widget.visual == GaugeTemplates.NATIVE_RAIL
                canvas.fit(widget, 0f, if (railOnly) 32f else 0f, 280f, if (railOnly) 48f else 54f) {
                    powerRail(canvas, state, numeric.takeIf { widget.binding == "power_pct" }, p, accent, railOnly)
                }
            }
            else -> Unit
        }
    }

    /** 在原坐标系直接绘制矢量内容，避免截取或缩放整帧位图。 */
    private inline fun Canvas.fit(
        w: ThemeWidget, left: Float, top: Float, right: Float, bottom: Float, block: () -> Unit,
    ) {
        val saved = save()
        try {
            val scale = min(w.width / (right - left), w.height / (bottom - top))
            translate((w.width - (right + left) * scale) * .5f, (w.height - (bottom + top) * scale) * .5f)
            this.scale(scale, scale)
            if (clipRect(left, top, right, bottom)) block()
        } finally {
            restoreToCount(saved)
        }
    }

    private inline fun Canvas.offset(x: Float, y: Float, block: () -> Unit) {
        val saved = save()
        try {
            translate(x, y)
            block()
        } finally {
            restoreToCount(saved)
        }
    }

    private fun ink(color: Int): Paint {
        fill.color = color
        return fill
    }

    private fun label(
        canvas: Canvas, text: String, x: Float, y: Float, width: Float, size: Float, color: Int,
        bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT,
    ) {
        if (text.isBlank()) return
        val paint = labelStyle.text(size, color, bold, align)
        canvas.drawText(labelStyle.fit(text, width), x, y, paint)
    }

    private fun cover(canvas: Canvas, media: L31MusicRenderState?, palette: L31AuroraWingPalette,
        x: Float, y: Float, size: Float,
    ) {
        val renderer = albumRenderer ?: L31AuroraWingRenderer().also { albumRenderer = it }
        canvas.offset(x, y) {
            canvas.scale(size / 152f, size / 152f)
            renderer.drawAlbumArt(canvas, media, palette)
        }
    }

    private fun track(canvas: Canvas, media: L31MusicRenderState?, now: Long, p: M5Tokens, accent: Int) {
        val snap = media?.snapshot
        if (snap == null) {
            label(canvas, "暂无播放", 0f, 46f, 296f, 22f, p.sub)
            return
        }
        val playing = snap.playbackState == L31MusicSnapshot.PLAYBACK_PLAYING
        label(canvas, snap.title.ifBlank { "未知曲目" }, 0f, 32f, 248f, 25f, p.ink, true)
        label(canvas, snap.artist.ifBlank { "未知歌手" }, 0f, 63f, 288f, 18f, p.sub)
        // 装饰性律动沿播放进度推进。暂停时改画静态暂停标识。
        if (playing) {
            val position = snap.estimatePositionMs(now)
            repeat(5) { i ->
                val h = playbackBarHalfHeight(position, i)
                val x = 260f + i * 7f
                canvas.drawRoundRect(x, 23f - h, x + 4f, 23f + h, 2f, 2f, ink(accent))
            }
        } else {
            canvas.drawRoundRect(268f, 12f, 274f, 34f, 1f, 1f, ink(p.sub))
            canvas.drawRoundRect(280f, 12f, 286f, 34f, 1f, 1f, ink(p.sub))
        }
    }

    private class DurationLabel {
        private var second = Long.MIN_VALUE
        private var label = ""
        operator fun invoke(ms: Long): String {
            if (second != ms / 1000L) {
                second = ms / 1000L
                label = Wing.formatMmSs(ms)
            }
            return label
        }
    }

    private fun progress(canvas: Canvas, media: L31MusicRenderState?, now: Long, p: M5Tokens, accent: Int) {
        val snap = media?.snapshot ?: return
        val fraction = Wing.computeProgressFraction(snap, now)
        canvas.drawRoundRect(4f, 10f, 296f, 15f, 2.5f, 2.5f, ink(p.empty))
        if (fraction != null) {
            val end = 4f + 292f * fraction
            canvas.drawRoundRect(4f, 10f, end, 15f, 2.5f, 2.5f, ink(accent))
            canvas.drawCircle(end, 12.5f, 4f, ink(accent))
        }
        label(canvas, elapsedLabel(snap.estimatePositionMs(now)), 4f, 40f, 138f, 16f, p.sub)
        label(canvas, if (fraction != null) totalLabel(snap.durationMs) else "--:--",
            296f, 40f, 138f, 16f, p.sub, false, Paint.Align.RIGHT)
    }

    private fun trip(canvas: Canvas, state: StandardVehicleState, p: M5Tokens, accent: Int) {
        val tenths = if (state.tripKm.isFinite()) (state.tripKm * 10).roundToLong() else -1L
        if (tenths != lastTrip) {
            lastTrip = tenths
            tripLabel = if (tenths < 0) "—" else "${tenths / 10}.${tenths % 10}"
        }
        if (lastOdo != state.odoKm) {
            lastOdo = state.odoKm
            odoLabel = if (lastOdo < 0) "—" else lastOdo.toString()
        }
        if (lastHev != state.hevOdoKm) {
            lastHev = state.hevOdoKm
            hevLabel = if (lastHev < 0) "—" else lastHev.toString()
        }
        canvas.drawRoundRect(0f, 0f, 304f, 156f, 16f, 16f, ink(withAlpha(p.chip, .94f)))
        canvas.drawRoundRect(16f, 14f, 20f, 31f, 2f, 2f, ink(accent))
        label(canvas, "行程信息", 28f, 30f, 196f, 18f, p.ink, true)
        label(canvas, "km", 286f, 30f, 66f, 16f, p.sub, align = Paint.Align.RIGHT)
        canvas.drawRect(16f, 42f, 288f, 43f, ink(p.div))
        val hybrid = state.powertrain.equals("PHEV", ignoreCase = true)
        tripRow(canvas, "小计里程", tripLabel, if (hybrid) 72f else 84f, p, p.ink)
        tripRow(canvas, "总里程", odoLabel, if (hybrid) 106f else 131f, p, p.ink)
        if (hybrid) tripRow(canvas, "混动累计里程", hevLabel, 140f, p, p.fuel)
    }

    private fun tripRow(canvas: Canvas, title: String, value: String, y: Float, p: M5Tokens, color: Int) {
        label(canvas, title, 16f, y, 110f, 16f, p.sub)
        label(canvas, value, 286f, y, 154f, 23f, color, true, Paint.Align.RIGHT)
    }

    private fun segments(canvas: Canvas, w: ThemeWidget, fraction: Float, p: M5Tokens, color: Int) {
        val width = w.width / 20f
        val inset = min(width * .09f, w.height * .06f)
        val radius = min(width * .18f, w.height * .25f)
        val lit = fraction * 20f
        repeat(20) { index ->
            val x = index * width + inset
            val right = (index + 1) * width - inset
            val bottom = w.height.toFloat()
            canvas.drawRoundRect(x, 0f, right, bottom, radius, radius, ink(p.empty))
            val level = (lit - index).coerceIn(0f, 1f)
            if (level > 0f) {
                canvas.drawRoundRect(x, 0f, x + (right - x) * level, bottom, radius, radius, ink(color))
            }
        }
    }

    /** 指针和拖尾使用同一角度定义，可分别与已有弧表叠放。 */
    private fun dial(canvas: Canvas, w: ThemeWidget, fraction: Float, p: M5Tokens, color: Int, trail: Boolean) {
        val stroke = w.arcStroke()
        // 与 ThemeCanvasRenderer.arcOval 的椭圆半轴一致，非正方形表盘也要对准刻度。
        val rx = w.width * .5f - stroke
        val ry = w.height * .5f - stroke
        val r = min(rx, ry)
        val sweep = w.arcSweep.coerceIn(-360f, 360f)
        val start = w.arcStart % 360f
        val angle = start + fraction * sweep
        canvas.offset(w.width * .5f, w.height * .5f) {
            if (trail) {
                oval.set(-rx, -ry, rx, ry)
                line.strokeWidth = stroke
                val tipOnly = w.visual == GaugeTemplates.NATIVE_TIP
                val bandOnly = w.visual == GaugeTemplates.NATIVE_BAND
                if (!tipOnly && !bandOnly) {
                    line.color = withAlpha(p.track, .65f)
                    canvas.drawArc(oval, start, sweep, false, line)
                }
                val delta = (fraction - w.fraction(0f)) * sweep
                if (delta == 0f) return@offset
                if (tipOnly) {
                    val theta = Math.toRadians(angle.toDouble())
                    canvas.drawCircle(rx * kotlin.math.cos(theta).toFloat(), ry * sin(theta).toFloat(), stroke * .35f, ink(color))
                    return@offset
                }
                line.color = withAlpha(color, .24f)
                canvas.drawArc(oval, angle - delta, delta, false, line)
                val step = delta.coerceIn(-42f, 42f) / 20f
                val rgb = color and 0x00FFFFFF
                val segment = step * 1.04f
                for (i in trailAlpha.indices) {
                    val a = angle - (trailAlpha.size - i) * step
                    line.color = trailAlpha[i] or rgb
                    canvas.drawArc(oval, a, segment, false, line)
                }
                if (bandOnly) return@offset
                val theta = Math.toRadians(angle.toDouble())
                canvas.drawCircle(rx * kotlin.math.cos(theta).toFloat(), ry * sin(theta).toFloat(), stroke * .35f, ink(p.tip))
            } else {
                canvas.scale(rx / r, ry / r)
                canvas.rotate(angle)
                val halfWidth = min(stroke * .45f, r * .045f)
                // 同尺寸只旋转画布。换主题、长宽比或线宽时按实际半径和半宽重建。
                if (needleRadius != r || needleHalfWidth != halfWidth) {
                    needle.rewind()
                    needle.moveTo(-.15f * r, -halfWidth)
                    needle.lineTo(r, -.16f * halfWidth)
                    needle.lineTo(r, .16f * halfWidth)
                    needle.lineTo(-.15f * r, halfWidth)
                    needle.close()
                    needleRadius = r
                    needleHalfWidth = halfWidth
                }
                canvas.drawPath(needle, ink(color))
                if (w.visual == GaugeTemplates.NATIVE_BLADE) return@offset
                canvas.drawCircle(0f, 0f, r * .084f, ink(p.div))
                canvas.drawCircle(0f, 0f, r * .058f, ink(color))
                canvas.drawCircle(0f, 0f, r * .024f, ink(p.ink))
            }
        }
    }

    private var lastKw = 0
    private var kwLabel = "0 kW"
    private fun powerRail(
        canvas: Canvas, state: StandardVehicleState, numeric: Float?, p: M5Tokens, accent: Int, railOnly: Boolean,
    ) {
        val target = state.powerPct.coerceIn(-100, 100)
        val conflict = Wing.isPowerDirectionMismatch(state.powerKw, target)
        val value = if (conflict || target == 0) 0f else
            numeric?.takeIf { it.isFinite() && it * target >= 0f }?.coerceIn(-100f, 100f) ?: target.toFloat()
        val color = when {
            value < 0 -> p.green
            value >= 70 -> p.hot
            else -> accent
        }
        if (!railOnly) {
            if (lastKw != state.powerKw) {
                lastKw = state.powerKw
                kwLabel = Wing.formatPowerKw(state.powerKw) + " kW"
            }
            label(canvas, "回收", 4f, 23f, 56f, 15f, if (value < 0f) p.green else p.sub)
            label(canvas, "驱动", 276f, 23f, 56f, 15f, if (value > 0f) color else p.sub, align = Paint.Align.RIGHT)
            label(canvas, if (conflict) "—" else kwLabel, 140f, 24f, 150f, 22f, p.ink, true, Paint.Align.CENTER)
        }
        canvas.drawRoundRect(4f, 36f, 137f, 44f, 4f, 4f, ink(p.empty))
        canvas.drawRoundRect(143f, 36f, 276f, 44f, 4f, 4f, ink(p.empty))
        if (value != 0f) {
            val base = if (value < 0f) 137f else 143f
            val end = base + value * 1.33f
            canvas.drawRoundRect(minOf(base, end), 36f, maxOf(base, end), 44f, 4f, 4f, ink(color))
        }
        canvas.drawRect(139f, 33f, 141f, 47f, ink(p.ink))
    }
}
