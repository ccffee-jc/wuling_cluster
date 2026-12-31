package org.wulingcluster.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 透明叠加式 0-Hook 路线地图渲染器（`ClusterComponent.NAV_MAP`）：
 * - 专为叠加在「官方导航全景 (`NAVIGATION`)」之上设计：
 *   - **完全透明底图**（无不透明底板、无边框、无重复顶栏/底栏/红绿灯/转向牌/限速牌）；
 *   - 仅保留：**透明抠底的道路网+建筑轮廓**、**翡翠绿规划路线**、**电子眼/设施标注**、
 *     **始终正向的路名胶囊**与轻量指北针/自车标记；
 *   - **非导航态自动完全隐藏**（实车 `isPreview=false` 且无规划路线时零像素输出，绝不遮挡官方导航全景）；
 *   - 离屏 `Bitmap` 缓存，仅尺寸/日夜/定位/路线/瓦片变化时重绘，保证 `XG10` MJPEG 帧率稳定。
 */
internal object F410sNavMapArtwork {
    private const val SAFE_TOP_BAR_Y = 104
    private val lock = Any()
    private var tileProvider: F410sMapTileProvider? = null
    private var tileProviderDirPath: String = ""
    private var cachedBitmap: Bitmap? = null
    private var cachedW = 0
    private var cachedH = 0
    private var cachedTopY = SAFE_TOP_BAR_Y
    private var cachedIsDay = true
    private var cachedVersion = -1L
    private var cachedPreview = false
    private val topFadePaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var lastMatchedSegIdx = -1
    private var lastRoutePathId = 0L
    private var hasSmoothedBearing = false
    private var smoothedBearingDeg = 0f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val haloText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val routePath = Path()
    private val donePath = Path()
    private val arrowPath = Path()
    private val clipPath = Path()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val placedLabels = ArrayList<RectF>(12)
    private val drawnNames = HashSet<String>(8)
    private var cachedFadeW = -1
    private var cachedFadeH = -1
    private var cachedFadeSafeTop = -1f
    private var topFadeShader: LinearGradient? = null
    private var leftFadeShader: LinearGradient? = null
    private var rightFadeShader: LinearGradient? = null
    private var bottomFadeShader: LinearGradient? = null

    private fun ensureTileProvider(): F410sMapTileProvider {
        F410sNavMapState.onRelease = ::releaseResources
        val dir = F410sNavMapState.tileCacheDir
        val path = dir?.absolutePath.orEmpty()
        val cur = tileProvider
        if (cur != null && tileProviderDirPath == path) return cur
        cur?.shutdown()
        return F410sMapTileProvider(dir) {
            F410sNavMapState.notifyChanged()
        }.also {
            tileProvider = it
            tileProviderDirPath = path
        }
    }

    fun releaseResources() {
        synchronized(lock) {
            tileProvider?.shutdown()
            tileProvider = null
            tileProviderDirPath = ""
            cachedBitmap = null
            cachedW = 0
            cachedH = 0
            cachedVersion = -1L
            lastMatchedSegIdx = -1
            lastRoutePathId = 0L
            hasSmoothedBearing = false
        }
    }

    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        isDay: Boolean,
        isPreview: Boolean = false,
        widgetTopY: Int = SAFE_TOP_BAR_Y,
    ) {
        if (width < 40 || height < 40) return
        val route = F410sNavMapState.route
        val hasRoute = route != null && route.pointCount >= 2

        // 核心规则：非导航态（无路线）在实车运行中完全隐藏，不遮挡官方导航全景！
        if (!hasRoute && !isPreview) return

        val ver = F410sNavMapState.version
        synchronized(lock) {
            val needRedraw = cachedBitmap == null || cachedBitmap!!.isRecycled ||
                cachedW != width || cachedH != height ||
                cachedTopY != widgetTopY ||
                cachedIsDay != isDay || cachedVersion != ver ||
                cachedPreview != isPreview
            if (needRedraw) {
                val target = if (cachedBitmap != null && !cachedBitmap!!.isRecycled &&
                    cachedW == width && cachedH == height
                ) {
                    cachedBitmap!!
                } else {
                    // 不手动 recycle()，避免 UI 预览线程与 ClusterCompositor 线程并发引用已回收 Bitmap
                    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                        cachedBitmap = it
                        cachedW = width
                        cachedH = height
                    }
                }
                val off = Canvas(target)
                off.drawColor(0, PorterDuff.Mode.CLEAR)
                val safeTopLocal = (SAFE_TOP_BAR_Y - widgetTopY).coerceAtLeast(0).toFloat()
                if (hasRoute) {
                    renderOverlay(off, width.toFloat(), height.toFloat(), isDay, route!!, safeTopLocal)
                } else {
                    renderEditorPreview(off, width.toFloat(), height.toFloat(), isDay)
                }
                if (hasRoute) {
                    val wf = width.toFloat()
                    val hf = height.toFloat()
                    val topEnd = if (safeTopLocal > 0f) {
                        (safeTopLocal + 22f).coerceAtMost(hf)
                    } else {
                        24f.coerceAtMost(hf * 0.16f)
                    }
                    val topStart = if (safeTopLocal > 0f) {
                        (safeTopLocal - 12f).coerceAtLeast(0f)
                    } else {
                        0f
                    }
                    val sideFade = 46f.coerceAtMost(wf * 0.16f)
                    val bottomFade = 58f.coerceAtMost(hf * 0.24f)
                    if (cachedFadeW != width || cachedFadeH != height || cachedFadeSafeTop != safeTopLocal) {
                        topFadeShader = LinearGradient(
                            0f, topStart, 0f, topEnd,
                            Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP,
                        )
                        leftFadeShader = LinearGradient(
                            0f, 0f, sideFade, 0f,
                            Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP,
                        )
                        rightFadeShader = LinearGradient(
                            wf - sideFade, 0f, wf, 0f,
                            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                        )
                        bottomFadeShader = LinearGradient(
                            0f, hf - bottomFade, 0f, hf,
                            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                        )
                        cachedFadeW = width
                        cachedFadeH = height
                        cachedFadeSafeTop = safeTopLocal
                    }
                    topFadePaint.shader = topFadeShader
                    off.drawRect(0f, 0f, wf, topEnd, topFadePaint)
                    topFadePaint.shader = leftFadeShader
                    off.drawRect(0f, 0f, sideFade, hf, topFadePaint)
                    topFadePaint.shader = rightFadeShader
                    off.drawRect(wf - sideFade, 0f, wf, hf, topFadePaint)
                    topFadePaint.shader = bottomFadeShader
                    off.drawRect(0f, hf - bottomFade, wf, hf, topFadePaint)
                }
                cachedTopY = widgetTopY
                cachedIsDay = isDay
                cachedVersion = ver
                cachedPreview = isPreview
            }
            val bmp = cachedBitmap
            if (bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, 0f, 0f, null)
            }
        }
    }

    private fun renderOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        isDay: Boolean,
        route: F410sGlobalRouteData.RouteSnapshot,
        safeTopLocal: Float,
    ) {
        val dp = min(w / 420f, h / 260f).coerceIn(0.65f, 1.8f)
        val fix = F410sNavMapState.fix
        val hasEgo = fix != null && fix.isFresh(SystemClock.elapsedRealtime())
        if (route.pathId != lastRoutePathId) {
            lastRoutePathId = route.pathId
            lastMatchedSegIdx = -1
            hasSmoothedBearing = false
        }
        val progress = if (hasEgo) {
            F410sGlobalRouteData.computeProgress(
                route, fix!!.gcjLat, fix.gcjLon,
                fix.speedMps, fix.smoothedSpeedMps, fix.hasMovingSpeed,
                gpsBearingDeg = fix.bearingDeg,
                hasGpsBearing = fix.hasBearing,
                prevSegIdx = lastMatchedSegIdx,
            )
        } else null
        val matched = progress != null && progress.matched
        if (matched && progress != null) lastMatchedSegIdx = progress.segPtIdx
        val snapToRoute = matched && progress != null && progress.distToRouteM <= 30.0
        val egoDrawLat = if (snapToRoute) progress!!.projLat else (fix?.gcjLat ?: 0.0)
        val egoDrawLon = if (snapToRoute) progress!!.projLon else (fix?.gcjLon ?: 0.0)

        val rawMode = F410sNavMapState.mode
        val effectiveMode = if (hasEgo) rawMode else F410sNavMapState.MODE_OVERVIEW
        val rotated = effectiveMode == F410sNavMapState.MODE_HEADING_UP

        // 融合航向：在线路内优先采用 35m 前瞻切线消除路口抖动，高速转弯/偏离时平滑跟随 GPS
        val rawBearing = when {
            snapToRoute && progress != null -> {
                val routeBrg = progress.lookAheadBearingDeg
                if (fix != null && fix.hasBearing && fix.speedMps >= 3.0f) {
                    val diff = F410sGlobalRouteData.bearingDiffDeg(routeBrg, fix.bearingDeg)
                    if (kotlin.math.abs(diff) >= 40f) fix.bearingDeg
                    else F410sGlobalRouteData.normalizeBearing((routeBrg + 0.35f * diff).toDouble()).toFloat()
                } else {
                    routeBrg
                }
            }
            fix != null && fix.hasBearing && fix.speedMps >= 2.2f -> fix.bearingDeg
            progress != null && progress.matched -> progress.lookAheadBearingDeg
            fix != null && fix.hasBearing -> fix.bearingDeg
            else -> 0f
        }
        val bearing = if (!hasSmoothedBearing) {
            hasSmoothedBearing = true
            smoothedBearingDeg = rawBearing
            rawBearing
        } else {
            val delta = F410sGlobalRouteData.bearingDiffDeg(smoothedBearingDeg, rawBearing)
            smoothedBearingDeg = if (kotlin.math.abs(delta) >= 75f) {
                rawBearing
            } else {
                F410sGlobalRouteData.normalizeBearing((smoothedBearingDeg + 0.45f * delta).toDouble()).toFloat()
            }
            smoothedBearingDeg
        }

        val zoom: Int
        val refWX: Double
        val refWY: Double
        val anchorX: Float
        val anchorY: Float
        val rotateDeg: Float
        val renderScale: Float

        if (effectiveMode == F410sNavMapState.MODE_HEADING_UP || effectiveMode == F410sNavMapState.MODE_NORTH_UP) {
            val kmh = (fix?.speedMps ?: 0f) * 3.6f
            // 低速/静止默认 z=16 且 renderScale 上限 1.05，缩小乡道底图 3–5m 偏差的像素感并扩大路口视野
            zoom = if (kmh >= 80f) 15 else 16
            refWX = F410sMapTileProvider.lonToWorldX(egoDrawLon, zoom)
            refWY = F410sMapTileProvider.latToWorldY(egoDrawLat, zoom)
            anchorX = w * 0.5f
            // 定位锚点适当上移，避免 zIndex=5 位于官方导航下层时蓝色自车箭头被 3D 路面梯形遮挡
            anchorY = if (rotated) h * 0.54f else h * 0.48f
            rotateDeg = if (rotated) -bearing else 0f
            renderScale = (0.95f * dp).coerceIn(0.75f, 1.05f)
        } else {
            val padX = 20f * dp
            val padY = 16f * dp
            val drawW = max(24f, w - padX * 2f)
            val drawH = max(24f, h - padY * 2f)
            zoom = pickOverviewZoom(route, drawW, drawH)
            val minWX = F410sMapTileProvider.lonToWorldX(route.minLon, zoom)
            val maxWX = F410sMapTileProvider.lonToWorldX(route.maxLon, zoom)
            val minWY = F410sMapTileProvider.latToWorldY(route.maxLat, zoom)
            val maxWY = F410sMapTileProvider.latToWorldY(route.minLat, zoom)
            refWX = (minWX + maxWX) * 0.5
            refWY = (minWY + maxWY) * 0.5
            renderScale = min(drawW / max(40.0, maxWX - minWX), drawH / max(40.0, maxWY - minWY))
                .toFloat().coerceIn(0.35f, 1.6f)
            anchorX = w * 0.5f
            anchorY = h * 0.5f
            rotateDeg = 0f
        }

        val clipSaved = canvas.save()
        clipPath.reset()
        clipPath.addRect(0f, 0f, w, h, Path.Direction.CW)
        canvas.clipPath(clipPath)

        canvas.save()
        canvas.translate(anchorX, anchorY)
        if (rotateDeg != 0f) canvas.rotate(rotateDeg)

        // 1. 透明抠底道路网 + 极淡建筑轮廓（完全露出官方导航全景底图）
        drawOverlayTiles(canvas, w, h, anchorX, anchorY, rotated, isDay, zoom, refWX, refWY, renderScale)

        // 2. 不透明翡翠绿规划路线（修复 splitSeg 跳过拐点/末段消失问题，并按屏幕距离抽稀）
        val splitSeg = if (matched && progress != null) progress.segPtIdx else -1
        donePath.reset()
        routePath.reset()
        var doneStarted = false
        var fwdStarted = false
        val minStep2 = (1.5f * dp) * (1.5f * dp)
        var lastDoneX = 0f
        var lastDoneY = 0f
        var lastFwdX = 0f
        var lastFwdY = 0f
        val boundX = if (rotated) {
            hypot(max(anchorX, w - anchorX), max(anchorY, h - anchorY)) + 24f * dp
        } else {
            max(anchorX, w - anchorX) + 24f * dp
        }
        val boundY = if (rotated) boundX else max(anchorY, h - anchorY) + 24f * dp
        val lastIdx = route.pointCount - 1
        for (i in 0 until route.pointCount) {
            val sx = ((F410sMapTileProvider.lonToWorldX(route.latLons[i * 2 + 1], zoom) - refWX) * renderScale).toFloat()
            val sy = ((F410sMapTileProvider.latToWorldY(route.latLons[i * 2], zoom) - refWY) * renderScale).toFloat()
            val mustKeep = i == 0 || i == lastIdx || i == splitSeg || i == splitSeg + 1
            if (splitSeg >= 0 && i <= splitSeg) {
                if (!doneStarted) {
                    donePath.moveTo(sx, sy); doneStarted = true
                    lastDoneX = sx; lastDoneY = sy
                } else if (mustKeep || (sx - lastDoneX) * (sx - lastDoneX) + (sy - lastDoneY) * (sy - lastDoneY) >= minStep2) {
                    donePath.lineTo(sx, sy)
                    lastDoneX = sx; lastDoneY = sy
                }
            }
            if (splitSeg < 0 || i > splitSeg) {
                if (!fwdStarted) {
                    if (splitSeg >= 0 && progress != null) {
                        val px = ((F410sMapTileProvider.lonToWorldX(progress.projLon, zoom) - refWX) * renderScale).toFloat()
                        val py = ((F410sMapTileProvider.latToWorldY(progress.projLat, zoom) - refWY) * renderScale).toFloat()
                        if (doneStarted) donePath.lineTo(px, py)
                        routePath.moveTo(px, py)
                        // 修复：补上投影点到 splitSeg+1 顶点的连线，避免跳过前方拐点或丢失末段绿线
                        routePath.lineTo(sx, sy)
                    } else {
                        routePath.moveTo(sx, sy)
                    }
                    fwdStarted = true
                    lastFwdX = sx; lastFwdY = sy
                } else if (mustKeep || (sx - lastFwdX) * (sx - lastFwdX) + (sy - lastFwdY) * (sy - lastFwdY) >= minStep2) {
                    routePath.lineTo(sx, sy)
                    lastFwdX = sx; lastFwdY = sy
                }
            }
        }
        if (doneStarted) {
            stroke.strokeWidth = 4.5f * dp
            stroke.color = if (isDay) 0x8864748B.toInt() else 0x8894A3B8.toInt()
            canvas.drawPath(donePath, stroke)
        }
        if (fwdStarted) {
            stroke.strokeWidth = 10.5f * dp
            stroke.color = 0xFF15803D.toInt()
            canvas.drawPath(routePath, stroke)
            stroke.strokeWidth = 6.8f * dp
            stroke.color = 0xFF22C55E.toInt()
            canvas.drawPath(routePath, stroke)
        }

        // 3. 电子眼 / 道路设施 / 起终点（跳过视窗外点位）
        for (m in route.markers) {
            val sx = ((F410sMapTileProvider.lonToWorldX(m.lon, zoom) - refWX) * renderScale).toFloat()
            val sy = ((F410sMapTileProvider.latToWorldY(m.lat, zoom) - refWY) * renderScale).toFloat()
            if (kotlin.math.abs(sx) > boundX || kotlin.math.abs(sy) > boundY) continue
            if (m.isCamera) {
                val speedCam = F410sGlobalRouteData.isSpeedCamera(m.type)
                val rad = (if (speedCam) 4.4f else 3.5f) * dp
                fill.color = if (speedCam) 0xFFDC2626.toInt() else 0xFFF59E0B.toInt()
                canvas.drawCircle(sx, sy, rad, fill)
                stroke.strokeWidth = 1.2f * dp
                stroke.color = Color.WHITE
                canvas.drawCircle(sx, sy, rad, stroke)
            } else {
                fill.color = 0xFF0D9488.toInt()
                canvas.drawCircle(sx, sy, 2.8f * dp, fill)
                stroke.strokeWidth = 0.9f * dp
                stroke.color = Color.WHITE
                canvas.drawCircle(sx, sy, 2.8f * dp, stroke)
            }
        }

        val last = route.pointCount - 1
        val endX = ((F410sMapTileProvider.lonToWorldX(route.latLons[last * 2 + 1], zoom) - refWX) * renderScale).toFloat()
        val endY = ((F410sMapTileProvider.latToWorldY(route.latLons[last * 2], zoom) - refWY) * renderScale).toFloat()
        fill.color = 0xFFEF4444.toInt()
        canvas.drawCircle(endX, endY, 5.2f * dp, fill)
        stroke.strokeWidth = 1.5f * dp
        stroke.color = Color.WHITE
        canvas.drawCircle(endX, endY, 5.2f * dp, stroke)

        if (hasEgo && effectiveMode == F410sNavMapState.MODE_OVERVIEW) {
            val ex = ((F410sMapTileProvider.lonToWorldX(egoDrawLon, zoom) - refWX) * renderScale).toFloat()
            val ey = ((F410sMapTileProvider.latToWorldY(egoDrawLat, zoom) - refWY) * renderScale).toFloat()
            drawCarArrow(canvas, ex, ey, bearing, dp)
        }
        canvas.restore()

        // 4. 屏幕正向不透明路名胶囊与电子眼/设施标签（自动避开顶栏安全区）
        val minLabelY = max(20f * dp, safeTopLocal + 16f * dp)
        drawUprightLabels(canvas, w, h, anchorX, anchorY, rotateDeg, zoom, refWX, refWY, renderScale, route, progress, isDay, dp, minLabelY)

        // 5. 自车小蓝箭头（车头朝上/北朝上模式，轻量不遮挡官方车模）
        if (hasEgo && (effectiveMode == F410sNavMapState.MODE_HEADING_UP || effectiveMode == F410sNavMapState.MODE_NORTH_UP)) {
            drawCarArrow(canvas, anchorX, anchorY, if (rotated) 0f else bearing, dp)
        }
        canvas.restoreToCount(clipSaved)
    }

    /** 主题编辑器预览态（无实时导航数据时仍可见、可拖拽缩放）。 */
    private fun renderEditorPreview(canvas: Canvas, w: Float, h: Float, isDay: Boolean) {
        val dp = min(w / 420f, h / 260f).coerceIn(0.65f, 1.8f)
        val cx = w * 0.5f
        val cy = h * 0.5f
        // 极淡虚线参考框，不遮挡官方导航全景
        stroke.strokeWidth = 1.2f * dp
        stroke.color = if (isDay) 0x882563EB.toInt() else 0x8838BDF8.toInt()
        canvas.drawRoundRect(2f, 2f, w - 2f, h - 2f, 10f * dp, 10f * dp, stroke)

        routePath.reset()
        routePath.moveTo(cx - 8f * dp, h - 24f * dp)
        routePath.lineTo(cx - 8f * dp, cy - 8f * dp)
        routePath.lineTo(cx + 46f * dp, 26f * dp)
        stroke.strokeWidth = 8f * dp
        stroke.color = 0xFF15803D.toInt()
        canvas.drawPath(routePath, stroke)
        stroke.strokeWidth = 5f * dp
        stroke.color = 0xFF22C55E.toInt()
        canvas.drawPath(routePath, stroke)

        drawRoadPill(canvas, cx - 8f * dp, cy - 10f * dp, "透明叠加路线 (导航时显示)", isDay, dp)
        drawCarArrow(canvas, cx - 8f * dp, h - 46f * dp, 0f, dp)
    }

    private fun drawOverlayTiles(
        canvas: Canvas, w: Float, h: Float,
        anchorX: Float, anchorY: Float, rotated: Boolean, isDay: Boolean,
        zoom: Int, refWX: Double, refWY: Double, renderScale: Float,
    ) {
        val provider = ensureTileProvider()
        val halfL: Double
        val halfR: Double
        val halfT: Double
        val halfB: Double
        if (rotated) {
            val rad = (hypot(max(anchorX, w - anchorX), max(anchorY, h - anchorY)) / renderScale).toDouble()
            halfL = rad; halfR = rad; halfT = rad; halfB = rad
        } else {
            halfL = (anchorX / renderScale).toDouble()
            halfR = ((w - anchorX) / renderScale).toDouble()
            halfT = (anchorY / renderScale).toDouble()
            halfB = ((h - anchorY) / renderScale).toDouble()
        }
        val maxIdx = (1 shl zoom) - 1
        val minTx = max(0, floor((refWX - halfL) / F410sMapTileProvider.TILE_PX).toInt())
        val maxTx = min(maxIdx, floor((refWX + halfR) / F410sMapTileProvider.TILE_PX).toInt())
        val minTy = max(0, floor((refWY - halfT) / F410sMapTileProvider.TILE_PX).toInt())
        val maxTy = min(maxIdx, floor((refWY + halfB) / F410sMapTileProvider.TILE_PX).toInt())
        var count = 0
        for (ty in minTy..maxTy) {
            for (tx in minTx..maxTx) {
                if (++count > 49) return
                val tile = provider.getOverlayTile(isDay, zoom, tx, ty) ?: continue
                val l = ((tx * F410sMapTileProvider.TILE_PX.toDouble() - refWX) * renderScale).toFloat()
                val t = ((ty * F410sMapTileProvider.TILE_PX.toDouble() - refWY) * renderScale).toFloat()
                val rr = (((tx + 1) * F410sMapTileProvider.TILE_PX.toDouble() - refWX) * renderScale).toFloat() + 0.6f
                val b = (((ty + 1) * F410sMapTileProvider.TILE_PX.toDouble() - refWY) * renderScale).toFloat() + 0.6f
                srcRect.set(tile.srcLeft, tile.srcTop, tile.srcRight, tile.srcBottom)
                dstRect.set(l, t, rr, b)
                canvas.drawBitmap(tile.bitmap, srcRect, dstRect, tilePaint)
            }
        }
    }

    private fun drawUprightLabels(
        canvas: Canvas, w: Float, h: Float,
        anchorX: Float, anchorY: Float, rotateDeg: Float,
        zoom: Int, refWX: Double, refWY: Double, renderScale: Float,
        r: F410sGlobalRouteData.RouteSnapshot, p: F410sGlobalRouteData.RouteProgress?,
        isDay: Boolean, dp: Float,
        minLabelY: Float,
    ) {
        val rad = Math.toRadians(rotateDeg.toDouble())
        val cosR = cos(rad)
        val sinR = sin(rad)
        placedLabels.clear()
        drawnNames.clear()
        placedLabels.add(RectF(anchorX - 22f * dp, anchorY - 18f * dp, anchorX + 22f * dp, anchorY + 18f * dp))

        val startLink = if (p != null && p.matched) max(0, p.linkIdx) else 0
        text.textSize = 10.5f * dp
        haloText.textSize = 10.5f * dp
        haloText.strokeWidth = 3.0f * dp
        haloText.color = if (isDay) 0xF5FFFFFF.toInt() else 0xF00B1220.toInt()
        text.textAlign = Paint.Align.CENTER
        haloText.textAlign = Paint.Align.CENTER

        for (m in r.markers) {
            if (m.linkIdx < startLink) continue
            val lx = (F410sMapTileProvider.lonToWorldX(m.lon, zoom) - refWX) * renderScale
            val ly = (F410sMapTileProvider.latToWorldY(m.lat, zoom) - refWY) * renderScale
            val sx = (anchorX + lx * cosR - ly * sinR).toFloat()
            val sy = (anchorY + lx * sinR + ly * cosR).toFloat()
            if (sx < 28f * dp || sx > w - 28f * dp || sy < minLabelY || sy > h - 12f * dp) continue
            val lbl = if (m.isCamera && m.value1 > 0) "${m.label()} ${m.value1}" else m.label()
            val tw = text.measureText(lbl)
            val box = RectF(sx - tw * 0.5f - 4f * dp, sy - 16f * dp, sx + tw * 0.5f + 4f * dp, sy - 2f * dp)
            if (placedLabels.any { RectF.intersects(it, box) }) continue
            placedLabels.add(box)
            canvas.drawText(lbl, sx, sy - 6f * dp, haloText)
            text.color = if (m.isCamera) 0xFFF87171.toInt() else 0xFF2DD4BF.toInt()
            if (isDay) text.color = if (m.isCamera) 0xFFDC2626.toInt() else 0xFF0F766E.toInt()
            canvas.drawText(lbl, sx, sy - 6f * dp, text)
        }

        // 路名胶囊（优先取当前/前方可视路段，避免因起终点超出视窗或碰撞自车而漏绘）
        val roadPickYs = floatArrayOf(max(h * 0.34f, minLabelY + 12f * dp), h * 0.52f, max(h * 0.20f, minLabelY + 12f * dp))
        for (i in startLink until r.links.size) {
            val lk = r.links[i]
            if (lk.name.isEmpty() || !drawnNames.add(lk.name)) continue
            val ptA = lk.startPtIdx.coerceIn(0, r.pointCount - 1)
            val ptB = (lk.endPtIdx - 1).coerceIn(ptA, r.pointCount - 1)
            var sx = 0f
            var sy = 0f
            var found = false
            // 沿当前 Link 均匀采样 3 点，挑选落在画布中上部的可读位置
            val samples = intArrayOf((ptA + ptB) / 2, ptB, ptA)
            for (idx in samples) {
                val lx = (F410sMapTileProvider.lonToWorldX(r.latLons[idx * 2 + 1], zoom) - refWX) * renderScale
                val ly = (F410sMapTileProvider.latToWorldY(r.latLons[idx * 2], zoom) - refWY) * renderScale
                val px = (anchorX + lx * cosR - ly * sinR).toFloat()
                val py = (anchorY + lx * sinR + ly * cosR).toFloat()
                if (px in (36f * dp)..(w - 36f * dp) && py in minLabelY..(h - 24f * dp)) {
                    sx = px
                    sy = py
                    found = true
                    break
                }
            }
            if (!found) {
                // 若 Link 长跨出视窗，将当前路段名称稳妥贴在前方主路线附近
                if (i == startLink && drawnNames.size == 1) {
                    sx = anchorX
                    sy = roadPickYs[0]
                } else {
                    continue
                }
            }
            text.textSize = 11.2f * dp
            val tw = text.measureText(lk.name)
            val pill = RectF(sx - tw * 0.5f - 6f * dp, sy - 9f * dp, sx + tw * 0.5f + 6f * dp, sy + 9f * dp)
            if (placedLabels.any { RectF.intersects(it, pill) }) continue
            placedLabels.add(pill)
            drawRoadPill(canvas, sx, sy, lk.name, isDay, dp)
            if (drawnNames.size >= 3) break
        }
    }

    private fun drawRoadPill(canvas: Canvas, cx: Float, cy: Float, label: String, isDay: Boolean, dp: Float) {
        text.textSize = 11.2f * dp
        text.textAlign = Paint.Align.CENTER
        val tw = text.measureText(label)
        val l = cx - tw * 0.5f - 7f * dp
        val t = cy - 9.5f * dp
        val r = cx + tw * 0.5f + 7f * dp
        val b = cy + 9.5f * dp
        fill.color = if (isDay) 0xFFFFFFFF.toInt() else 0xFF132030.toInt()
        canvas.drawRoundRect(l, t, r, b, 5f * dp, 5f * dp, fill)
        stroke.strokeWidth = 1.1f * dp
        stroke.color = if (isDay) 0xFFCBD5E1.toInt() else 0xFF38BDF8.toInt()
        canvas.drawRoundRect(l, t, r, b, 5f * dp, 5f * dp, stroke)
        text.color = if (isDay) 0xFF0F172A.toInt() else 0xFFF8FAFC.toInt()
        canvas.drawText(label, cx, cy + 4f * dp, text)
    }

    private fun drawCarArrow(canvas: Canvas, cx: Float, cy: Float, angleDeg: Float, dp: Float) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        arrowPath.reset()
        arrowPath.moveTo(0f, -10.5f * dp)
        arrowPath.lineTo(7.8f * dp, 7.6f * dp)
        arrowPath.lineTo(0f, 3.6f * dp)
        arrowPath.lineTo(-7.8f * dp, 7.6f * dp)
        arrowPath.close()
        fill.color = 0x770F172A.toInt()
        canvas.drawPath(arrowPath, fill)
        arrowPath.reset()
        arrowPath.moveTo(0f, -8.8f * dp)
        arrowPath.lineTo(6.4f * dp, 6.2f * dp)
        arrowPath.lineTo(0f, 2.8f * dp)
        arrowPath.lineTo(-6.4f * dp, 6.2f * dp)
        arrowPath.close()
        fill.color = 0xFF2563EB.toInt()
        canvas.drawPath(arrowPath, fill)
        stroke.strokeWidth = 1.5f * dp
        stroke.color = Color.WHITE
        canvas.drawPath(arrowPath, stroke)
        canvas.restore()
    }

    private fun pickOverviewZoom(r: F410sGlobalRouteData.RouteSnapshot, drawW: Float, drawH: Float): Int {
        for (z in 16 downTo F410sMapTileProvider.MIN_ZOOM) {
            val wx = kotlin.math.abs(F410sMapTileProvider.lonToWorldX(r.maxLon, z) - F410sMapTileProvider.lonToWorldX(r.minLon, z))
            val wy = kotlin.math.abs(F410sMapTileProvider.latToWorldY(r.minLat, z) - F410sMapTileProvider.latToWorldY(r.maxLat, z))
            if (wx <= drawW * 0.92 && wy <= drawH * 0.92) return z
        }
        return F410sMapTileProvider.MIN_ZOOM
    }
}
