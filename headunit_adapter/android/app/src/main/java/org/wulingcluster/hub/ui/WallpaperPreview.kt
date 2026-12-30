package org.wulingcluster.hub.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import org.wulingcluster.hub.AssetClusterIconProvider
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.*

private data class PreviewJob(
    val theme: ThemePackage, val state: StandardVehicleState, val style: WallpaperStyle, val play: Boolean,
)

@Composable
internal fun WallpaperPreview(
    s: StudioState, node: ThemeWidget, draft: WallpaperDraft, dark: Boolean, instruments: Boolean,
    play: Boolean, modifier: Modifier, stop: () -> Unit,
) {
    val style = draft.style
    val doc = s.doc
    val world = s.scene.world[node.id] ?: node
    val temporary = remember(doc, style, instruments, draft.wall.decorations, draft.previewOriginal) {
        // Force the rule being edited, preserving all other nodes in instrument view.
        val selected = world.copy(
            anchor = 0, parentId = "", visible = true, condition = "", pageFilter = -1,
            wallpaper = if (draft.previewOriginal) null
                else Wallpaper(listOf(WallpaperRule(style = style)), draft.wall.decorations),
        )
        val nodes = when {
            !instruments -> listOf(selected)
            node.id !in doc.scene.nodes -> doc.widgets + selected
            else -> doc.widgets.map { if (it.id == node.id) selected else it }
        }
        doc.copy(widgets = nodes)
    }
    val sample = remember(doc, dark) { s.preview.copy(themeDark = dark) }
    val job by rememberUpdatedState(PreviewJob(temporary, sample, style, play))
    val owner = LocalLifecycleOwner.current
    val assets = LocalContext.current.applicationContext.assets
    val prefs = previewVisualPrefs(doc)
    val notice = rememberNotice()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf(false) }
    var sourceSize by remember { mutableStateOf(IntSize.Zero) }
    val onStop by rememberUpdatedState(stop)
    LaunchedEffect(owner, doc, assets, prefs) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.Default) {
                val player = WallpaperPlayer()
                val renderer = ThemeCanvasRenderer().apply {
                    setIconProvider(AssetClusterIconProvider(assets))
                    setL31MusicDataSource(ComponentSamples.music)
                    if (prefs != null) setL31VisualPrefs(prefs)
                }
                val now = ComponentSamples.PREVIEW_TIME_MS
                val nav = if (doc.usesNavigationWidgets) ComponentSamples.nav(now) else null
                val m = doc.manifest
                val scale = minOf(1f, 960f / m.width, 540f / m.height)
                val w = (m.width * scale).roundToInt().coerceAtLeast(1)
                val h = (m.height * scale).roundToInt().coerceAtLeast(1)
                var still = ""
                var dimensions = IntSize.Zero
                try {
                    snapshotFlow { job }.collectLatest { request ->
                        val p = request.style
                        val asset = if (p.kind == "video") p.poster else p.asset
                        if (asset != still) {
                            still = asset
                            dimensions = if (asset.isEmpty()) IntSize.Zero else {
                                val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeFile(File(doc.rootDirPath, asset).path, opt)
                                IntSize(opt.outWidth.coerceAtLeast(0), opt.outHeight.coerceAtLeast(0))
                            }
                        }
                        if (!request.play) player.close()
                        val file = File(doc.rootDirPath, p.asset)
                        val fps = minOf(p.fps, 15)
                        var last = -1L
                        do {
                            val began = android.os.SystemClock.elapsedRealtime()
                            try {
                                val frame = if (request.play)
                                    player.frame(file, p.startMs, p.endMs, p.speed, p.loop, fps) else null
                                if (last != player.revision) {
                                    last = player.revision
                                    renderer.setWallpaperPreview(p, frame)
                                    val next = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                    renderer.preview(Canvas(next), request.theme, request.state, elapsedMs = now, navSnapshot = nav)
                                    ensureActive()
                                    sourceSize = frame?.let { IntSize(it.width, it.height) } ?: dimensions
                                    bitmap = next
                                    error = false
                                }
                                if (!request.play) break
                                if (player.finished) {
                                    withContext(Dispatchers.Main) {
                                        if (frame == null) notice("播放失败，已使用静态封面")
                                        onStop()
                                    }
                                    break
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = true
                                player.close()
                                break
                            }
                            // Rendering is part of this frame's budget. Never add a full wait on top of it.
                            delay((began + 1000L / fps - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                        } while (isActive)
                    }
                } finally {
                    renderer.setWallpaperPreview(null, null)
                    renderer.clearCache()
                    player.close()
                }
            }
        }
    }

    val m = doc.manifest
    Box(modifier.background(Color.Black).pointerInput(draft, draft.key, style.asset, sourceSize, world.id) {
        if (sourceSize.width < 1 || sourceSize.height < 1) return@pointerInput
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            val scale = minOf(size.width.toFloat() / m.width, size.height.toFloat() / m.height)
            if (scale <= 0f) return@awaitEachGesture
            val left = (size.width / scale - m.width) * .5f + world.x
            val top = (size.height / scale - m.height) * .5f + world.y
            try {
                do {
                    val event = awaitPointerEvent()
                    event.onWallpaperTransform { center, pan, zoom ->
                        val p = draft.style
                        val next = p.copy(zoom = (p.zoom * zoom).coerceIn(1f, 5f))
                        fun geometry(v: WallpaperStyle) =
                            WallpaperGeometry.calculate(v, sourceSize.width, sourceSize.height, world.width, world.height)
                        val from = geometry(p)
                        val to = geometry(next)
                        fun shift(c: Float, d: Float, old: Float, space: Float, half: Float): Float {
                            if (space <= .001f) return 0f
                            return ((c + (old - c) * (next.zoom / p.zoom) + d / scale - half) / space).coerceIn(-1f, 1f)
                        }
                        draft.set(next.copy(
                            offsetX = shift(center.x / scale - left, pan.x, from.centerX, to.travelX, world.width * .5f),
                            offsetY = shift(center.y / scale - top, pan.y, from.centerY, to.travelY, world.height * .5f),
                        ), dragging = true)
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            } finally {
                draft.finish()
            }
        }
    }, contentAlignment = Alignment.Center) {
        val previewColors = bizPalette(dark = true)
        if (error) Text("无法预览，请检查素材和背景尺寸。", color = previewColors.Warn)
        else bitmap?.let { Image(it.asImageBitmap(), "壁纸效果", Modifier.fillMaxSize()) }
            ?: CircularProgressIndicator(color = previewColors.Accent)
    }
}

@Composable
internal fun WallpaperPoster(pkg: ThemePackage, draft: WallpaperDraft, imports: WallpaperImports, close: () -> Unit) {
    val p = draft.style
    val file = remember(pkg.rootDirPath, p.asset) { File(pkg.rootDirPath, p.asset) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val duration by produceState(0L, file) {
        value = withContext(Dispatchers.IO) { runCatching { WallpaperVideo.inspect(file).durationMs }.getOrDefault(-1L) }
    }
    var at by remember { mutableLongStateOf(p.startMs) }
    val poster by produceState<Bitmap?>(null, file, at) {
        value = null
        delay(150)
        value = withContext(Dispatchers.IO) { runCatching { WallpaperVideo.poster(file, at) }.getOrNull() }
    }
    StudioDialog("截取封面", { if (!busy) close() }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (duration < 0L) Text("无法打开视频，请检查文件。", color = BizColors.Warn)
            if (error.isNotBlank()) Text(error, color = BizColors.Warn)
            Box(Modifier.fillMaxWidth().height(142.dp).background(Color.Black), contentAlignment = Alignment.Center) {
                poster?.let { Image(it.asImageBitmap(), "视频帧", Modifier.fillMaxSize()) }
                    ?: Text("读取视频帧…", color = Color.White)
            }
            if (duration > 0L) {
                Num("位置 ms", at, Modifier.fillMaxWidth()) { if (!busy) at = it.roundToLong().coerceIn(0, duration - 1) }
                Slider(at.toFloat(), { at = it.roundToLong().coerceIn(0, duration - 1) },
                    valueRange = 0f..maxOf(1f, duration - 1f), enabled = !busy)
                Action("使用此帧", Modifier.fillMaxWidth(), primary = true, enabled = !busy && poster != null) {
                    busy = true
                    scope.launch {
                        try {
                            val path = withContext(Dispatchers.IO) {
                                imports.added(Hub.themeRepo.addWallpaperPoster(pkg.manifest.id, p.asset, at))
                            }
                            draft.set(p.copy(poster = path))
                            close()
                        } catch (e: Exception) {
                            error = e.message ?: "封面保存失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
    }
}
