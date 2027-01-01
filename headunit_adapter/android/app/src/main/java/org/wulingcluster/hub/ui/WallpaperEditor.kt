package org.wulingcluster.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.*
import org.wulingcluster.theme.*

@Composable
internal fun WallpaperPicker(s: StudioState, close: () -> Unit) {
    StudioDialog("编辑壁纸", close) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.doc.manifest.variants.isNotEmpty()) {
                Text("正在编辑主布局。独立车型布局沿用各自壁纸，可在打开主题时单独复制编辑。", color = BizColors.Warn)
            }
            val backgrounds = s.doc.widgets.filter { it.supportsWallpaper }
            for (n in backgrounds) {
                val blocked = s.scene.ancestors(n.id).any { it.locked }
                val note = if (blocked) "请先解锁上级" else if (n.locked) "解锁并编辑" else "编辑"
                Action("${n.label}  ·  ${n.width} × ${n.height}  ·  $note",
                    Modifier.fillMaxWidth(), enabled = !blocked && !s.saving) {
                    s.wallpaperTarget = n
                    s.drawer = ""
                    s.popup = "wallpaper"
                }
            }
            Action("＋ 新建全屏背景", Modifier.fillMaxWidth(), primary = backgrounds.isEmpty(), enabled = !s.saving) {
                val m = s.doc.manifest
                s.wallpaperTarget = component(WidgetType.BACKGROUND, m.width, m.height).copy(parentId = s.scopeRoot)
                s.drawer = ""
                s.popup = "wallpaper"
            }
            Text("可通过背景节点的位置和尺寸设置局部壁纸。官方导航请编辑原有背景，避免底图遮挡。", color = BizColors.TextSecondary)
        }
    }
}

@Composable
internal fun WallpaperEditor(s: StudioState, node: ThemeWidget, apply: () -> Unit, close: () -> Unit) {
    val original = remember(node) { node.wallpaperForEditing() }
    val draft = remember(node) {
        WallpaperDraft(original, s.dark, preserveBackdrop = node.id in s.scene.nodes &&
            node.wallpaper == null && node.assetDark.isEmpty() && node.assetLight.isEmpty())
    }
    val imports = remember(node, s.doc.rootDirPath) { WallpaperImports(File(s.doc.rootDirPath)) }
    DisposableEffect(imports) {
        onDispose { Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { imports.close() } }
    }
    var full by remember { mutableStateOf(false) }
    var instruments by remember { mutableStateOf(true) }
    var playing by remember(draft.key, draft.item, draft.style.asset) { mutableStateOf(false) }
    var cycling by remember(draft.key, draft.rule) { mutableStateOf(false) }
    var tab by remember { mutableStateOf("场景") }
    var popup by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptyList<WallpaperStyle>()) }
    fun library(scene: String, append: Boolean = false) {
        cycling = false
        playing = false
        target = scene
        popup = if (append) "append" else "library"
    }
    fun assigned(groups: Map<String, List<WallpaperStyle>>) {
        draft.assign(groups)
        popup = ""
        picked = emptyList()
        tab = if (groups.size == 1 && draft.rule.styles.size > 1) "画面" else "场景"
    }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    LaunchedEffect(cycling, draft.rule, popup, owner) {
        if (cycling && popup.isEmpty()) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(draft.rule.intervalSeconds * 1000L)
                draft.selectItem((draft.item + 1) % draft.rule.styles.size)
            }
        }
    }
    var dark by remember(draft.key) {
        mutableStateOf(when {
            draft.key.endsWith("day") -> false
            draft.key.endsWith("night") -> true
            else -> s.dark
        })
    }
    fun leave() {
        if (full) full = false
        else if (draft.changed) popup = "cancel"
        else close()
    }
    fun commit(wall: Wallpaper?, activate: Boolean = false) {
        if (s.applyWallpaper(node, wall)) {
            imports.keep(wall)
            close()
            if (activate) apply()
        }
        else s.message = s.message.ifBlank { "未能更新壁纸，请检查参数" }
    }
    fun finish(activate: Boolean) {
        val wall = draft.result()
        if ((draft.changed && wall != node.wallpaper) || node.id !in s.scene.nodes) commit(wall, activate)
        else {
            close()
            if (activate) apply()
        }
    }
    BackHandler { leave() }
    val style = draft.style
    val video = style.kind == "video" && style.asset.isNotEmpty()
    val media = video || style.kind == "image"
    Column(Modifier.fillMaxSize().background(BizColors.Bg)) {
        Row(Modifier.fillMaxWidth().background(BizColors.Rail).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(if (full) "‹ 调节" else "取消") { leave() }
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Action("撤销", enabled = draft.canUndo) { draft.history(true) }
                Action("重做", enabled = draft.canRedo) { draft.history(false) }
                Action(if (dark) "预览 · 夜间仪表" else "预览 · 白天仪表") { dark = !dark }
                Action("叠加仪表", selected = instruments) { instruments = !instruments }
                Action("全屏裁剪", selected = full) { full = !full }
                if (full && media) Action("重置裁剪") { draft.set(style.resetCrop()) }
            }
            Action("完成", enabled = !s.saving) { finish(false) }
            Spacer(Modifier.width(8.dp))
            if (!s.editingComponent) Action("应用到仪表", primary = true, enabled = !s.saving) { popup = "activate" }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val panelWidth = minOf(406.dp, maxWidth * .47f)
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    WallpaperPreview(s, node, draft, dark, instruments, video && (playing || cycling) && popup.isEmpty(),
                        Modifier.fillMaxWidth().weight(1f)) { playing = false }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("正在预览 · " + wallpaperConditions.getValue(draft.key) + " ▾", selected = true) { popup = "switch" }
                        if (draft.rule.styles.size > 1) {
                            Action(if (cycling) "暂停轮播" else "预览轮播", selected = cycling) {
                                playing = false
                                cycling = !cycling
                            }
                            Text("${draft.item + 1} / ${draft.rule.styles.size}")
                        }
                        if (video && !cycling) Action(if (playing) "查看封面" else "播放视频", selected = playing) {
                            playing = !playing
                        }
                        if (media) Text("${(style.zoom * 100).roundToInt()}%  ·  拖动取景，双指缩放", color = BizColors.TextSecondary)
                        if (video && !playing && !cycling) BizPill("静态封面")
                    }
                }
                if (!full) Column(Modifier.width(panelWidth).fillMaxHeight().background(BizColors.Card)) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (name in listOf("场景", "画面", "裁剪", "调色", "遮罩", "预设", "视频", "高级")) {
                            Action(name, selected = tab == name) { cycling = false; tab = name }
                        }
                    }
                    key(tab) {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (tab != "场景") {
                                Title("$tab  /  ${wallpaperConditions.getValue(draft.key)}")
                                if (draft.previewOriginal) Text("保留原背景。选择素材或调节参数后替换。", color = BizColors.TextSecondary)
                            }
                            when (tab) {
                                "场景" -> SceneCards(draft, s.doc.rootDirPath, { library(it) }, {
                                    cycling = false
                                    draft.select(it)
                                    tab = "画面"
                                }) { tab = "高级" }
                                "画面" -> {
                                    PlaylistControls(draft, s.doc.rootDirPath) { library(draft.key, append = true) }
                                    SourceControls(draft, node, { popup = it }) { tab = it }
                                }
                                "裁剪" -> if (media) CropControls(draft) { full = true }
                                    else Text("选取静态图片或 MP4 后可调整取景。")
                                "调色" -> GradingControls(draft)
                                "遮罩" -> MaskControls(draft)
                                "预设" -> wallpaperPresets.forEachIndexed { i, label ->
                                    Action(label, Modifier.fillMaxWidth(), selected = style == style.preset(i)) {
                                        draft.set(style.preset(i))
                                    }
                                }
                                "高级" -> RuleControls(draft) { popup = it }
                                "视频" -> if (video) VideoControls(draft, s.doc) {
                                    playing = false
                                    popup = it
                                } else Action("选择 MP4 视频", Modifier.fillMaxWidth()) { popup = "video" }
                            }
                        }
                    }
                }
            }
        }
    }
    val dismiss = { popup = "" }
    when (popup) {
        "activate" -> Confirm("应用到仪表？", "保存当前主题的所有编辑，并按真实车况切换壁纸。", dismiss) { finish(true) }
        "library", "append" -> WallpaperLibrary(s.doc, imports,
            if (popup == "append") "添加到轮播" else wallpaperConditions[target]?.let { "选择壁纸 · $it" } ?: "选择图片和视频",
            dismiss, draft.wall.rules.flatMap { it.styles },
            maxItems = WallpaperRule.MAX_ITEMS - (if (popup == "append") draft.rule.styles.size else 0)) { mediaItems ->
            when {
                popup == "append" -> assigned(mapOf(draft.key to draft.rule.styles + mediaItems))
                mediaItems.size == 1 && target.isNotEmpty() && (draft.configured(target)?.styles?.size ?: 0) <= 1 ->
                    assigned(mapOf(target to mediaItems))
                else -> {
                    picked = mediaItems
                    popup = "assign"
                }
            }
        }
        "assign" -> AssignMedia(s.doc.rootDirPath, draft, picked, target, dismiss, ::assigned)
        "cancel" -> Confirm("放弃本次壁纸修改？", "原有壁纸保持不变。", dismiss, close)
        "clear" -> Confirm("还原原背景？", "移除本节点的壁纸规则，恢复原主题底图。可在主编辑器撤销。", dismiss) { commit(null) }
        "switch" -> Choices("选择已设置的场景", draft.wall.rules.map { wallpaperConditions.getValue(it.whenKey) },
            dismiss) { draft.select(draft.wall.rules[it].whenKey) }
        "add" -> {
            val options = wallpaperConditions.filterKeys { key -> draft.wall.rules.none { it.whenKey == key } }
            Choices("以当前壁纸创建联动", options.values.toList(), dismiss) { draft.add(options.keys.elementAt(it)) }
        }
        "share" -> Confirm("日夜共用当前画面？", "替换共用、日间及夜间壁纸，保留驾驶模式等联动。", dismiss) {
            draft.shareAcrossDayAndNight()
        }
        "remove" -> Confirm("取消单独设置？", wallpaperConditions.getValue(draft.key), dismiss) {
            draft.remove()
            tab = "场景"
        }
        "frame" -> WallpaperPoster(s.doc, draft, imports, dismiss)
        "replace", "poster", "video" -> WallpaperLibrary(s.doc, imports,
            when (popup) {
                "video" -> "选择 MP4 视频"
                "poster" -> "选择视频封面"
                else -> "更换当前画面 · " + wallpaperConditions.getValue(draft.key)
            }, dismiss, draft.wall.rules.flatMap { it.styles }, maxItems = 1,
            videoOnly = when (popup) { "video" -> true; "poster" -> false; else -> null }) {
            val mediaItem = it.single()
            if (popup == "poster") draft.set(style.copy(poster = mediaItem.asset))
            else {
                if (style.asset != mediaItem.asset) draft.set(style.resetCrop().copy(
                    kind = mediaItem.kind, asset = mediaItem.asset, poster = mediaItem.poster, startMs = 0, endMs = 0,
                    fps = if (mediaItem.kind == "video") mediaItem.fps else style.fps,
                ))
                tab = if (mediaItem.kind == "video") "视频" else "裁剪"
            }
            dismiss()
        }
    }
    if (s.message.isNotBlank()) AlertDialog(onDismissRequest = { s.message = "" },
        text = { Text(s.message) }, confirmButton = { Action("知道了") { s.message = "" } })
}

@Composable
private fun SourceControls(draft: WallpaperDraft, node: ThemeWidget, popup: (String) -> Unit, selectTab: (String) -> Unit) {
    val p = draft.style
    Action(if (draft.rule.styles.size > 1) "更换第 ${draft.item + 1} 项" else "选择图片或 MP4 视频",
        Modifier.fillMaxWidth()) { popup("replace") }
    if (p.kind == "video") Action("视频设置 · 循环、速度和封面", Modifier.fillMaxWidth()) { selectTab("视频") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((kind, title) in mapOf("solid" to "纯色", "gradient" to "渐变")) {
            Action(title, Modifier.weight(1f), selected = p.kind == kind && !draft.previewOriginal) {
                draft.set(p.copy(kind = kind, asset = "", poster = "", startMs = 0L, endMs = 0L))
            }
        }
    }
    if (p.kind == "solid" || p.kind == "gradient") PaintField("底色", p.color) { draft.set(p.copy(color = it)) }
    if (p.kind == "gradient") PaintField("结束色", p.endColor) { draft.set(p.copy(endColor = it)) }
    if (node.component == ClusterComponent.NAV_BACKDROP) Toggle("保留分隔线和环境光", draft.wall.decorations, draft::decorations)
    GradeSlider(draft, "压暗", p.dim) { p.copy(dim = it) }
    Action("返回场景列表", Modifier.fillMaxWidth()) { selectTab("场景") }
    if (draft.wall.rules.size > 1 && !draft.previewOriginal) {
        Action("取消此场景的单独设置", Modifier.fillMaxWidth()) { popup("remove") }
    }
    Action("重置参数，保留素材", Modifier.fillMaxWidth()) {
        draft.set(WallpaperStyle(kind = p.kind, asset = p.asset, poster = p.poster, color = p.color, endColor = p.endColor))
    }
    if (node.wallpaper != null) Action("还原原背景", Modifier.fillMaxWidth()) { popup("clear") }
}

@Composable
private fun RuleControls(draft: WallpaperDraft, popup: (String) -> Unit) {
    Text("同时满足多个条件时，位置靠上的场景先显示。默认壁纸始终排在最后。", color = BizColors.TextSecondary)
    Action("恢复推荐顺序", Modifier.fillMaxWidth()) { draft.automaticOrder() }
    Action("复制当前画面到新场景", Modifier.fillMaxWidth(),
        enabled = draft.wall.rules.size < wallpaperConditions.size) { popup("add") }
    if (draft.wall.rules.any { it.whenKey == "day" || it.whenKey == "night" }) {
        Action("设为日夜共用", Modifier.fillMaxWidth()) { popup("share") }
    }
    for ((i, rule) in draft.wall.rules.withIndex()) {
        Action("${i + 1}   ${wallpaperConditions.getValue(rule.whenKey)}", Modifier.fillMaxWidth(), selected = rule.whenKey == draft.key) {
            draft.select(rule.whenKey)
        }
        if (rule.whenKey == draft.key) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (draft.key != "default") {
                Action("上移", enabled = i > 0) { draft.move(-1) }
                Action("下移", enabled = draft.wall.rules.getOrNull(i + 1)?.let { it.whenKey != "default" } == true) {
                    draft.move(1)
                }
            }
            Action("移除", enabled = draft.wall.rules.size > 1) { popup("remove") }
        }
    }
}

@Composable
private fun GradeSlider(
    draft: WallpaperDraft, title: String, value: Int, min: Int = 0, max: Int = 100,
    next: (Int) -> WallpaperStyle,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, Modifier.width(72.dp), fontSize = 15.sp)
        Slider(value.toFloat(), { draft.set(next(it.roundToInt()), dragging = true) },
            Modifier.weight(1f), valueRange = min.toFloat()..max.toFloat(), onValueChangeFinished = draft::finish)
        var entering by remember { mutableStateOf(false) }
        Action(value.toString(), Modifier.widthIn(min = 60.dp)) { entering = true }
        if (entering) TextEntry("$title  ·  $min ~ $max", value.toString(), { entering = false }, number = true) {
            draft.set(next(it.toFloat().roundToInt().coerceIn(min, max)))
        }
    }
}

@Composable
private fun CropControls(draft: WallpaperDraft, full: () -> Unit) {
    val p = draft.style
    Action("全屏取景 · 可叠加仪表", Modifier.fillMaxWidth(), primary = true, click = full)
    Pick("适配", p.fit, mapOf("crop" to "裁切铺满", "fit" to "等比适应", "center" to "原尺寸居中", "stretch" to "拉伸")) {
        draft.set(p.copy(fit = it))
    }
    GradeSlider(draft, "缩放 %", (p.zoom * 100).roundToInt(), 100, 500) { p.copy(zoom = it / 100f) }
    GradeSlider(draft, "水平", (p.offsetX * 100).roundToInt(), -100) { p.copy(offsetX = it / 100f) }
    GradeSlider(draft, "垂直", (p.offsetY * 100).roundToInt(), -100) { p.copy(offsetY = it / 100f) }
    Action("旋转 90°  ·  当前 ${p.rotation}°", Modifier.fillMaxWidth()) { draft.set(p.copy(rotation = (p.rotation + 90) % 360)) }
    Toggle("水平镜像", p.flipX) { draft.set(p.copy(flipX = it)) }
    Toggle("垂直镜像", p.flipY) { draft.set(p.copy(flipY = it)) }
    Action("重置裁剪", Modifier.fillMaxWidth()) { draft.set(p.resetCrop()) }
}

@Composable
private fun GradingControls(draft: WallpaperDraft) {
    val p = draft.style
    GradeSlider(draft, "压暗", p.dim) { p.copy(dim = it) }
    GradeSlider(draft, "亮度", p.brightness, -100) { p.copy(brightness = it) }
    GradeSlider(draft, "对比度", p.contrast, -100) { p.copy(contrast = it) }
    GradeSlider(draft, "饱和度", p.saturation, -100) { p.copy(saturation = it) }
    GradeSlider(draft, "色温", p.temperature, -100) { p.copy(temperature = it) }
    GradeSlider(draft, "色相", p.hue, max = 360) { p.copy(hue = it) }
    if (p.kind == "image" || p.kind == "video") GradeSlider(draft, "模糊", p.blur, max = 30) { p.copy(blur = it) }
    GradeSlider(draft, "不透明度", p.opacity) { p.copy(opacity = it) }
    GradeSlider(draft, "暗角", p.vignette) { p.copy(vignette = it) }
    Action("清除调色和遮罩", Modifier.fillMaxWidth()) { draft.set(p.preset(0)) }
}

@Composable
private fun MaskControls(draft: WallpaperDraft) {
    val p = draft.style
    PaintField("蒙层颜色", p.overlay) { draft.set(p.copy(overlay = it)) }
    GradeSlider(draft, "不透明度", p.overlayOpacity) { p.copy(overlayOpacity = it) }
    Pick("渐变压暗", p.shade, mapOf(
        "none" to "关闭", "top" to "顶部", "bottom" to "底部", "left" to "左侧", "right" to "右侧",
        "center" to "中央", "edges" to "四周",
    )) { draft.set(p.copy(shade = it, shadeAmount = if (it != "none" && p.shadeAmount == 0) 40 else p.shadeAmount)) }
    if (p.shade != "none") GradeSlider(draft, "渐变强度", p.shadeAmount) { p.copy(shadeAmount = it) }
    GradeSlider(draft, "暗角", p.vignette) { p.copy(vignette = it) }
}

@Composable
private fun VideoControls(draft: WallpaperDraft, pkg: ThemePackage, popup: (String) -> Unit) {
    val p = draft.style
    val file = remember(pkg.rootDirPath, p.asset) { File(pkg.rootDirPath, p.asset) }
    val duration by produceState(0L, file) {
        value = 0L
        value = withContext(Dispatchers.IO) { runCatching { WallpaperVideo.inspect(file).durationMs }.getOrDefault(-1L) }
    }
    Action("更换 MP4", Modifier.fillMaxWidth()) { popup("video") }
    Text("仅播放画面，视频单个不超过 16 MiB。编辑预览最高 15 FPS，仪表播放受片源、投屏帧率和设备负载限制。", color = BizColors.TextSecondary)
    Toggle("循环播放", p.loop) { draft.set(p.copy(loop = it)) }
    Pick("速度", p.speed.toString(), listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).associate { it.toString() to "$it ×" }) {
        draft.set(p.copy(speed = it.toFloat()))
    }
    Pick("帧率上限", p.fps.toString(), WallpaperStyle.FPS_OPTIONS.associate { it.toString() to "$it FPS" }) {
        draft.set(p.copy(fps = it.toInt()))
    }
    if (duration > 0L) {
        val end = p.endMs.takeIf { it in 1..duration } ?: duration
        Text("原片 ${duration} 毫秒  ·  终点填 0 表示片尾", color = BizColors.TextSecondary)
        Num("起点 ms", p.startMs, Modifier.fillMaxWidth()) {
            draft.set(p.copy(startMs = it.roundToLong().coerceIn(0L, end - 1)))
        }
        Num("终点 ms", p.endMs, Modifier.fillMaxWidth()) {
            draft.set(p.copy(endMs = if (it <= 0f || it >= duration) 0L else (it.roundToLong().coerceAtLeast(p.startMs + 1))))
        }
        Action("恢复整段", Modifier.fillMaxWidth()) { draft.set(p.copy(startMs = 0, endMs = 0)) }
        Action("从视频截取封面", Modifier.fillMaxWidth()) { popup("frame") }
    } else if (duration < 0L) Text("未读到视频，请检查文件或更换 MP4。", color = BizColors.Warn)
    Action("用独立图片作封面", Modifier.fillMaxWidth()) { popup("poster") }
    Text("暂停、设备负载高或解码失败时显示封面。", color = BizColors.TextSecondary)
}
