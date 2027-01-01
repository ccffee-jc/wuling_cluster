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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 按渲染器实例隔离的透明叠加导航地图绘制器（`ClusterComponent.NAV_MAP`）：
 * - 每个 `ComponentRenderer` 独占实例，实车合成与编辑器/组件选择器预览互不污染；
 * - `isPreview = true` 恒走离线矢量示例，不触发真实数据/瓦片加载；
 * - 旋转模式下按可视四角精确求交裁剪瓦片（硬上限 <= 25 张，杜绝 LRU 驱逐死循环）；
 * - 先绘底图与路线并做四周羽化，再绘屏幕正向路名胶囊与电子眼标签，避免边缘文字被淡出。
 */
internal class NavMapOverlayArtwork {
    private var cachedBitmap: Bitmap? = null
    private var cachedW = 0
    private var cachedH = 0
    private var cachedSafeTopLocal = -1f
    private var cachedEdgeFade = true
    private var cachedIsDay = true
    private var cachedVersion = -1L
    private var cachedPreview = false
    private var cachedHasFreshFix = false

    private var cachedFadeW = -1
    private var cachedFadeH = -1
    private var cachedFadeSafeTop = -1f
    private var topFadeShader: LinearGradient? = null
    private var leftFadeShader: LinearGradient? = null
    private var rightFadeShader: LinearGradient? = null
    private var bottomFadeShader: LinearGradient? = null

    private var lastRouteRef: NavMapRoute? = null
    private var lastMatchedSegIdx = -1
    private var hasSmoothedBearing = false
    private var smoothedBearingDeg = 0f

    private val fadePaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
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

    fun clear() {
        cachedBitmap = null
        cachedW = 0
        cachedH = 0
        cachedVersion = -1L
        cachedFadeW = -1
        cachedFadeH = -1
        cachedFadeSafeTop = -1f
        topFadeShader = null
        leftFadeShader = null
        rightFadeShader = null
        bottomFadeShader = null
        lastRouteRef = null
        lastMatchedSegIdx = -1
        hasSmoothedBearing = false
        smoothedBearingDeg = 0f
    }

    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        isDay: Boolean,
        isPreview: Boolean = false,
        widgetTopY: Int = DEFAULT_SAFE_TOP_BAR_Y,
        paramsRaw: String = "",
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ) {
        if (width < 40 || height < 40) return
        if (isPreview) {
            drawPreviewCached(canvas, width, height, isDay)
            return
        }

        val route = NavMapOverlayHub.route
        if (route == null || route.pointCount < 2) return

        val params = if (paramsRaw.isBlank()) ThemeVisualParams.EMPTY else ThemeVisualParams(paramsRaw)
        val safeTopBarY = params.int("safeTopY", DEFAULT_SAFE_TOP_BAR_Y).coerceAtLeast(0)
        val edgeFade = params.bool("edgeFade", true)
        val safeTopLocal = (safeTopBarY - widgetTopY).coerceAtLeast(0).toFloat()
        val ver = NavMapOverlayHub.version
        val fix = NavMapOverlayHub.fix
        val hasFreshFix = fix != null && fix.isFresh(nowElapsedMs)

        val needRedraw = cachedBitmap == null || cachedBitmap!!.isRecycled ||
            cachedW != width || cachedH != height ||
            cachedSafeTopLocal != safeTopLocal ||
            cachedEdgeFade != edgeFade ||
            cachedIsDay != isDay ||
            cachedVersion != ver ||
            cachedPreview ||
            cachedHasFreshFix != hasFreshFix

        if (needRedraw) {
            val target = ensureBitmap(width, height)
            val off = Canvas(target)
            off.drawColor(0, PorterDuff.Mode.CLEAR)
            renderOverlay(
                canvas = off,
                w = width.toFloat(),
                h = height.toFloat(),
                isDay = isDay,
                route = route,
                fix = if (hasFreshFix) fix else null,
                safeTopLocal = safeTopLocal,
                edgeFade = edgeFade,
            )
            cachedSafeTopLocal = safeTopLocal
            cachedEdgeFade = edgeFade
            cachedIsDay = isDay
            cachedVersion = ver
            cachedPreview = false
            cachedHasFreshFix = hasFreshFix
        }
        cachedBitmap?.takeIf { !it.isRecycled }?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    }

    private fun drawPreviewCached(canvas: Canvas, width: Int, height: Int, isDay: Boolean) {
        val needRedraw = cachedBitmap == null || cachedBitmap!!.isRecycled ||
            cachedW != width || cachedH != height ||
            cachedIsDay != isDay || !cachedPreview
        if (needRedraw) {
            val target = ensureBitmap(width, height)
            val off = Canvas(target)
            off.drawColor(0, PorterDuff.Mode.CLEAR)
            renderEditorPreview(off, width.toFloat(), height.toFloat(), isDay)
            cachedIsDay = isDay
            cachedPreview = true
            cachedVersion = -1L
        }
        cachedBitmap?.takeIf { !it.isRecycled }?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    }

    private fun ensureBitmap(width: Int, height: Int): Bitmap {
        val cur = cachedBitmap
        if (cur != null && !cur.isRecycled && cachedW == width && cachedH == height) return cur
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            cachedBitmap = it
            cachedW = width
            cachedH = height
        }
    }

    private fun renderOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        isDay: Boolean,
        route: NavMapRoute,
        fix: NavMapFix?,
        safeTopLocal: Float,
        edgeFade: Boolean,
    ) {
        val dp = min(w / 420f, h / 260f).coerceIn(0.65f, 1.8f)
        val hasEgo = fix != null
        if (route !== lastRouteRef) {
            lastRouteRef = route
            lastMatchedSegIdx = -1
            hasSmoothedBearing = false
        }
        val match = if (hasEgo) {
            NavMapProjection.matchRoute(
                route = route,
                egoGcjLat = fix!!.gcjLat,
                egoGcjLon = fix.gcjLon,
                curSpeedMps = fix.speedMps,
                gpsBearingDeg = fix.bearingDeg,
                hasGpsBearing = fix.hasBearing,
                prevSegIdx = lastMatchedSegIdx,
            )
        } else null
        val matched = match != null && match.matched
        if (matched && match != null) lastMatchedSegIdx = match.segPtIdx
        val snapToRoute = matched && match != null && match.distToRouteM <= NavMapProjection.SNAP_TO_ROUTE_M
        val egoDrawLat = if (snapToRoute) match!!.projLat else (fix?.gcjLat ?: 0.0)
        val egoDrawLon = if (snapToRoute) match!!.projLon else (fix?.gcjLon ?: 0.0)

        val effectiveMode = if (hasEgo) NavMapOverlayHub.mode else NavMapOverlayHub.MODE_OVERVIEW
        val rotated = effectiveMode == NavMapOverlayHub.MODE_HEADING_UP

        val rawBearing = when {
            snapToRoute && match != null -> {
                val routeBrg = match.lookAheadBearingDeg
                if (fix != null && fix.hasBearing && fix.speedMps >= 3.0f) {
                    val diff = NavMapProjection.bearingDiffDeg(routeBrg, fix.bearingDeg)
                    if (abs(diff) >= 40f) fix.bearingDeg
                    else NavMapProjection.normalizeBearing((routeBrg + 0.35f * diff).toDouble()).toFloat()
                } else {
                    routeBrg
                }
            }
            fix != null && fix.hasBearing && fix.speedMps >= 2.2f -> fix.bearingDeg
            match != null && match.matched -> match.lookAheadBearingDeg
            fix != null && fix.hasBearing -> fix.bearingDeg
            else -> 0f
        }
        val bearing = if (!hasSmoothedBearing) {
            hasSmoothedBearing = true
            smoothedBearingDeg = rawBearing
            rawBearing
        } else {
            val delta = NavMapProjection.bearingDiffDeg(smoothedBearingDeg, rawBearing)
            smoothedBearingDeg = if (abs(delta) >= 75f) {
                rawBearing
            } else {
                NavMapProjection.normalizeBearing((smoothedBearingDeg + 0.45f * delta).toDouble()).toFloat()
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

        if (effectiveMode == NavMapOverlayHub.MODE_HEADING_UP || effectiveMode == NavMapOverlayHub.MODE_NORTH_UP) {
            val kmh = (fix?.speedMps ?: 0f) * 3.6f
            zoom = if (kmh >= 80f) 15 else 16
            refWX = NavMapProjection.lonToWorldX(egoDrawLon, zoom)
            refWY = NavMapProjection.latToWorldY(egoDrawLat, zoom)
            anchorX = w * 0.5f
            anchorY = if (rotated) h * 0.54f else h * 0.48f
            rotateDeg = if (rotated) -bearing else 0f
            renderScale = (0.95f * dp).coerceIn(0.75f, 1.05f)
        } else {
            val padX = 20f * dp
            val padY = 16f * dp
            val drawW = max(24f, w - padX * 2f)
            val drawH = max(24f, h - padY * 2f)
            zoom = pickOverviewZoom(route, drawW, drawH)
            val minWX = NavMapProjection.lonToWorldX(route.minLon, zoom)
            val maxWX = NavMapProjection.lonToWorldX(route.maxLon, zoom)
            val minWY = NavMapProjection.latToWorldY(route.maxLat, zoom)
            val maxWY = NavMapProjection.latToWorldY(route.minLat, zoom)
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

        // 1. 可选透明抠底瓦片层（未配置或关闭联网时静默跳过，纯矢量叠加）
        drawOverlayTiles(canvas, w, h, anchorX, anchorY, rotateDeg, isDay, zoom, refWX, refWY, renderScale)

        // 2. 翡翠绿规划路线与已走灰线
        val splitSeg = if (matched && match != null) match.segPtIdx else -1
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
            val sx = ((NavMapProjection.lonToWorldX(route.latLons[i * 2 + 1], zoom) - refWX) * renderScale).toFloat()
            val sy = ((NavMapProjection.latToWorldY(route.latLons[i * 2], zoom) - refWY) * renderScale).toFloat()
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
                    if (splitSeg >= 0 && match != null) {
                        val px = ((NavMapProjection.lonToWorldX(match.projLon, zoom) - refWX) * renderScale).toFloat()
                        val py = ((NavMapProjection.latToWorldY(match.projLat, zoom) - refWY) * renderScale).toFloat()
                        if (doneStarted) donePath.lineTo(px, py)
                        routePath.moveTo(px, py)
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

        // 3. 电子眼 / 道路设施 / 终点圆点
        for (m in route.markers) {
            val sx = ((NavMapProjection.lonToWorldX(m.lon, zoom) - refWX) * renderScale).toFloat()
            val sy = ((NavMapProjection.latToWorldY(m.lat, zoom) - refWY) * renderScale).toFloat()
            if (abs(sx) > boundX || abs(sy) > boundY) continue
            if (m.isCamera) {
                val rad = (if (m.isSpeedCamera) 4.4f else 3.5f) * dp
                fill.color = if (m.isSpeedCamera) 0xFFDC2626.toInt() else 0xFFF59E0B.toInt()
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

        val endX = ((NavMapProjection.lonToWorldX(route.latLons[lastIdx * 2 + 1], zoom) - refWX) * renderScale).toFloat()
        val endY = ((NavMapProjection.latToWorldY(route.latLons[lastIdx * 2], zoom) - refWY) * renderScale).toFloat()
        fill.color = 0xFFEF4444.toInt()
        canvas.drawCircle(endX, endY, 5.2f * dp, fill)
        stroke.strokeWidth = 1.5f * dp
        stroke.color = Color.WHITE
        canvas.drawCircle(endX, endY, 5.2f * dp, stroke)

        if (hasEgo && effectiveMode == NavMapOverlayHub.MODE_OVERVIEW) {
            val ex = ((NavMapProjection.lonToWorldX(egoDrawLon, zoom) - refWX) * renderScale).toFloat()
            val ey = ((NavMapProjection.latToWorldY(egoDrawLat, zoom) - refWY) * renderScale).toFloat()
            drawCarArrow(canvas, ex, ey, bearing, dp)
        }
        canvas.restore()

        // 4. 在绘制文字与自车箭头之前做四周羽化，确保边角自然过渡且不淡出清晰标签
        if (edgeFade || safeTopLocal > 0f) {
            applyEdgeFade(canvas, w, h, safeTopLocal, edgeFade)
        }

        // 5. 屏幕正向路名胶囊与电子眼/设施标签
        val minLabelY = max(20f * dp, safeTopLocal + 16f * dp)
        drawUprightLabels(canvas, w, h, anchorX, anchorY, rotateDeg, zoom, refWX, refWY, renderScale, route, match, isDay, dp, minLabelY)

        // 6. 自车箭头
        if (hasEgo && (effectiveMode == NavMapOverlayHub.MODE_HEADING_UP || effectiveMode == NavMapOverlayHub.MODE_NORTH_UP)) {
            drawCarArrow(canvas, anchorX, anchorY, if (rotated) 0f else bearing, dp)
        }
        canvas.restoreToCount(clipSaved)
    }

    private fun applyEdgeFade(canvas: Canvas, wf: Float, hf: Float, safeTopLocal: Float, edgeFade: Boolean) {
        val topEnd = if (safeTopLocal > 0f) {
            (safeTopLocal + 22f).coerceAtMost(hf)
        } else {
            24f.coerceAtMost(hf * 0.16f)
        }
        val topStart = if (safeTopLocal > 0f) (safeTopLocal - 12f).coerceAtLeast(0f) else 0f
        val sideFade = 42f.coerceAtMost(wf * 0.14f)
        val bottomFade = 52f.coerceAtMost(hf * 0.22f)
        val wi = wf.toInt()
        val hi = hf.toInt()
        if (cachedFadeW != wi || cachedFadeH != hi || cachedFadeSafeTop != safeTopLocal) {
            topFadeShader = LinearGradient(0f, topStart, 0f, topEnd, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
            leftFadeShader = LinearGradient(0f, 0f, sideFade, 0f, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
            rightFadeShader = LinearGradient(wf - sideFade, 0f, wf, 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            bottomFadeShader = LinearGradient(0f, hf - bottomFade, 0f, hf, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cachedFadeW = wi
            cachedFadeH = hi
            cachedFadeSafeTop = safeTopLocal
        }
        if (edgeFade || safeTopLocal > 0f) {
            fadePaint.shader = topFadeShader
            canvas.drawRect(0f, 0f, wf, topEnd, fadePaint)
        }
        if (edgeFade) {
            fadePaint.shader = leftFadeShader
            canvas.drawRect(0f, 0f, sideFade, hf, fadePaint)
            fadePaint.shader = rightFadeShader
            canvas.drawRect(wf - sideFade, 0f, wf, hf, fadePaint)
            fadePaint.shader = bottomFadeShader
            canvas.drawRect(0f, hf - bottomFade, wf, hf, fadePaint)
        }
    }

    private fun renderEditorPreview(canvas: Canvas, w: Float, h: Float, isDay: Boolean) {
        val dp = min(w / 420f, h / 260f).coerceIn(0.65f, 1.8f)
        val cx = w * 0.5f
        val cy = h * 0.5f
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

        drawRoadPill(canvas, cx - 8f * dp, cy - 10f * dp, "大疆透明叠加路线 (导航时显示)", isDay, dp)
        drawCarArrow(canvas, cx - 8f * dp, h - 46f * dp, 0f, dp)
    }

    /**
     * 按屏幕四角逆旋转到世界坐标计算精确瓦片包围盒，并限制单帧瓦片总数 <= MAX_FRAME_TILES，
     * 避免大尺寸画布超出瓦片内存缓存上限造成无限驱逐重绘。
     */
    private fun drawOverlayTiles(
        canvas: Canvas,
        w: Float,
        h: Float,
        anchorX: Float,
        anchorY: Float,
        rotateDeg: Float,
        isDay: Boolean,
        zoom: Int,
        refWX: Double,
        refWY: Double,
        renderScale: Float,
    ) {
        val lookup = NavMapOverlayHub.tileLookup ?: return
        val invRad = Math.toRadians(-rotateDeg.toDouble())
        val cosI = cos(invRad)
        val sinI = sin(invRad)
        var minWX = Double.POSITIVE_INFINITY
        var maxWX = Double.NEGATIVE_INFINITY
        var minWY = Double.POSITIVE_INFINITY
        var maxWY = Double.NEGATIVE_INFINITY
        val cornersX = floatArrayOf(0f, w, w, 0f)
        val cornersY = floatArrayOf(0f, 0f, h, h)
        for (k in 0..3) {
            val dx = (cornersX[k] - anchorX).toDouble()
            val dy = (cornersY[k] - anchorY).toDouble()
            val wx = refWX + (dx * cosI - dy * sinI) / renderScale
            val wy = refWY + (dx * sinI + dy * cosI) / renderScale
            if (wx < minWX) minWX = wx
            if (wx > maxWX) maxWX = wx
            if (wy < minWY) minWY = wy
            if (wy > maxWY) maxWY = wy
        }

        val maxIdx = (1 shl zoom) - 1
        var minTx = max(0, floor(minWX / NavMapProjection.TILE_PX).toInt())
        var maxTx = min(maxIdx, floor(maxWX / NavMapProjection.TILE_PX).toInt())
        var minTy = max(0, floor(minWY / NavMapProjection.TILE_PX).toInt())
        var maxTy = min(maxIdx, floor(maxWY / NavMapProjection.TILE_PX).toInt())

        // 若组件被极大拉伸，优先以自车所在瓦片为中心裁剪至单帧预算上限以内
        val centerTx = floor(refWX / NavMapProjection.TILE_PX).toInt().coerceIn(0, maxIdx)
        val centerTy = floor(refWY / NavMapProjection.TILE_PX).toInt().coerceIn(0, maxIdx)
        if ((maxTx - minTx + 1) * (maxTy - minTy + 1) > MAX_FRAME_TILES) {
            minTx = max(minTx, centerTx - 2)
            maxTx = min(maxTx, centerTx + 2)
            minTy = max(minTy, centerTy - 2)
            maxTy = min(maxTy, centerTy + 2)
        }

        var count = 0
        for (ty in minTy..maxTy) {
            for (tx in minTx..maxTx) {
                if (++count > MAX_FRAME_TILES) return
                val tile = lookup.getTile(isDay, zoom, tx, ty) ?: continue
                val l = ((tx * NavMapProjection.TILE_PX.toDouble() - refWX) * renderScale).toFloat()
                val t = ((ty * NavMapProjection.TILE_PX.toDouble() - refWY) * renderScale).toFloat()
                val rr = (((tx + 1) * NavMapProjection.TILE_PX.toDouble() - refWX) * renderScale).toFloat() + 0.6f
                val b = (((ty + 1) * NavMapProjection.TILE_PX.toDouble() - refWY) * renderScale).toFloat() + 0.6f
                srcRect.set(tile.srcLeft, tile.srcTop, tile.srcRight, tile.srcBottom)
                dstRect.set(l, t, rr, b)
                canvas.drawBitmap(tile.bitmap, srcRect, dstRect, tilePaint)
            }
        }
    }

    private fun drawUprightLabels(
        canvas: Canvas,
        w: Float,
        h: Float,
        anchorX: Float,
        anchorY: Float,
        rotateDeg: Float,
        zoom: Int,
        refWX: Double,
        refWY: Double,
        renderScale: Float,
        route: NavMapRoute,
        match: NavMapMatch?,
        isDay: Boolean,
        dp: Float,
        minLabelY: Float,
    ) {
        val rad = Math.toRadians(rotateDeg.toDouble())
        val cosR = cos(rad)
        val sinR = sin(rad)
        placedLabels.clear()
        drawnNames.clear()
        placedLabels.add(RectF(anchorX - 22f * dp, anchorY - 18f * dp, anchorX + 22f * dp, anchorY + 18f * dp))

        val startLink = if (match != null && match.matched) max(0, match.linkIdx) else 0
        text.textSize = 10.5f * dp
        haloText.textSize = 10.5f * dp
        haloText.strokeWidth = 3.0f * dp
        haloText.color = if (isDay) 0xF5FFFFFF.toInt() else 0xF00B1220.toInt()
        text.textAlign = Paint.Align.CENTER
        haloText.textAlign = Paint.Align.CENTER

        for (m in route.markers) {
            if (m.linkIdx < startLink) continue
            val lx = (NavMapProjection.lonToWorldX(m.lon, zoom) - refWX) * renderScale
            val ly = (NavMapProjection.latToWorldY(m.lat, zoom) - refWY) * renderScale
            val rawSx = (anchorX + lx * cosR - ly * sinR).toFloat()
            val sy = (anchorY + lx * sinR + ly * cosR).toFloat()
            if (rawSx < 20f * dp || rawSx > w - 20f * dp || sy < minLabelY || sy > h - 14f * dp) continue
            val lbl = if (m.isCamera && m.value1 > 0) "${m.label} ${m.value1}" else m.label
            val tw = text.measureText(lbl)
            val halfW = tw * 0.5f + 4f * dp
            val sx = rawSx.coerceIn(halfW + 4f * dp, max(halfW + 4f * dp, w - halfW - 4f * dp))
            val box = RectF(sx - halfW, sy - 16f * dp, sx + halfW, sy - 2f * dp)
            if (placedLabels.any { RectF.intersects(it, box) }) continue
            placedLabels.add(box)
            canvas.drawText(lbl, sx, sy - 6f * dp, haloText)
            text.color = if (isDay) {
                if (m.isCamera) 0xFFDC2626.toInt() else 0xFF0F766E.toInt()
            } else {
                if (m.isCamera) 0xFFF87171.toInt() else 0xFF2DD4BF.toInt()
            }
            canvas.drawText(lbl, sx, sy - 6f * dp, text)
        }

        val roadPickYs = floatArrayOf(
            max(h * 0.30f, minLabelY + 12f * dp),
            max(h * 0.42f, minLabelY + 12f * dp),
            max(h * 0.20f, minLabelY + 12f * dp),
        )
        var drawnPillCount = 0
        text.textSize = 11.2f * dp
        for (i in startLink until route.links.size) {
            val lk = route.links[i]
            if (lk.name.isEmpty() || lk.name in drawnNames) continue
            val ptA = lk.startPtIdx.coerceIn(0, route.pointCount - 1)
            val ptB = (lk.endPtIdx - 1).coerceIn(ptA, route.pointCount - 1)
            val tw = text.measureText(lk.name)
            val halfW = tw * 0.5f + 7f * dp
            val minCx = halfW + 6f * dp
            val maxCx = max(minCx, w - halfW - 6f * dp)

            var chosenX = 0f
            var chosenY = 0f
            var found = false
            val samples = intArrayOf((ptA + ptB) / 2, ptB, ptA)
            for (idx in samples) {
                val lx = (NavMapProjection.lonToWorldX(route.latLons[idx * 2 + 1], zoom) - refWX) * renderScale
                val ly = (NavMapProjection.latToWorldY(route.latLons[idx * 2], zoom) - refWY) * renderScale
                val px = (anchorX + lx * cosR - ly * sinR).toFloat()
                val py = (anchorY + lx * sinR + ly * cosR).toFloat()
                if (px in (20f * dp)..(w - 20f * dp) && py in minLabelY..(h - 24f * dp)) {
                    val cx = px.coerceIn(minCx, maxCx)
                    val pill = RectF(cx - halfW, py - 9.5f * dp, cx + halfW, py + 9.5f * dp)
                    if (placedLabels.none { RectF.intersects(it, pill) }) {
                        chosenX = cx
                        chosenY = py
                        found = true
                        break
                    }
                }
            }
            if (!found && i == startLink && drawnPillCount == 0) {
                val cx = anchorX.coerceIn(minCx, maxCx)
                for (candY in roadPickYs) {
                    if (candY > h - 20f * dp) continue
                    val pill = RectF(cx - halfW, candY - 9.5f * dp, cx + halfW, candY + 9.5f * dp)
                    if (placedLabels.none { RectF.intersects(it, pill) }) {
                        chosenX = cx
                        chosenY = candY
                        found = true
                        break
                    }
                }
            }
            if (!found) continue
            drawnNames.add(lk.name)
            placedLabels.add(RectF(chosenX - halfW, chosenY - 9.5f * dp, chosenX + halfW, chosenY + 9.5f * dp))
            drawRoadPill(canvas, chosenX, chosenY, lk.name, isDay, dp)
            if (++drawnPillCount >= 3) break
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

    private fun pickOverviewZoom(route: NavMapRoute, drawW: Float, drawH: Float): Int {
        for (z in 16 downTo NavMapProjection.MIN_ZOOM) {
            val wx = abs(NavMapProjection.lonToWorldX(route.maxLon, z) - NavMapProjection.lonToWorldX(route.minLon, z))
            val wy = abs(NavMapProjection.latToWorldY(route.minLat, z) - NavMapProjection.latToWorldY(route.maxLat, z))
            if (wx <= drawW * 0.92 && wy <= drawH * 0.92) return z
        }
        return NavMapProjection.MIN_ZOOM
    }

    companion object {
        const val DEFAULT_SAFE_TOP_BAR_Y = 104
        const val MAX_FRAME_TILES = NavMapProjection.MAX_FRAME_TILES
    }
}
