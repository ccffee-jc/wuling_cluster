package org.wulingcluster.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import org.wulingcluster.hub.AssetClusterIconProvider
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlin.math.*
import kotlinx.coroutines.*
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.theme.*

@Composable
fun ThemeStudioScreen(initial: ThemePackage, back: () -> Unit, applied: () -> Unit) {
    val s = remember {
        StudioState(initial).apply {
            val link = Hub.link.value
            val selected = if (link.vehicleFresh) link.deviceInfo.modelId else Hub.targetSelection.value
            if (initial.manifest.modelId !in ComponentSamples.models && selected in ComponentSamples.models) {
                vehicleModel = selected
            }
        }
    }
    StudioContent(s, back, applied)
}

@Composable
internal fun StudioContent(s: StudioState, back: () -> Unit, applied: () -> Unit, done: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val notify = rememberNotice()
    var focus by rememberSaveable { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    if (!s.editingComponent) DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && s.dirty && !s.saving) {
                runCatching { Hub.themeRepo.saveTheme(s.doc) }.onSuccess { s.dirty = false }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(s.doc, s.saving) {
        if (!s.editingComponent && s.dirty && !s.saving) {
            delay(650)
            val snapshot = s.doc
            try {
                withContext(Dispatchers.IO) { Hub.themeRepo.saveTheme(snapshot) }
                if (s.doc == snapshot) s.dirty = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.message = "自动保存失败 · ${e.message}"
            }
        }
    }
    s.session?.let { session ->
        key(session) { ComponentWindow(s, session, applied) }
        return
    }
    fun save(exit: Boolean = false, apply: Boolean = false) {
        if (s.saving) return
        s.saving = true
        val doc = s.doc
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    Hub.themeRepo.saveTheme(doc)
                    if (apply) Hub.selectTheme(doc.manifest.id) else {
                        Hub.themeRepo.prewarm(doc)
                        Hub.refreshThemes()
                    }
                }
                s.dirty = false
                when {
                    apply -> {
                        notify("已应用 · ${doc.manifest.name}")
                        applied()
                    }
                    exit -> back()
                    else -> notify("草稿已保存")
                }
            } catch (e: Exception) {
                s.message = e.message ?: "保存失败"
            } finally {
                s.saving = false
            }
        }
    }
    fun leave() {
        if (s.saving) return
        if (!s.editingComponent) save(exit = true)
        else if (s.dirty) s.popup = "discardComponent" else back()
    }
    BackHandler {
        when {
            s.drawer != "" -> s.drawer = ""
            focus -> focus = false
            else -> leave()
        }
    }
    // Stay inside the same inset-aware host, including OEM overlays not reported as insets.
    if (s.popup == "wallpaper") {
        val target = s.wallpaperTarget ?: s.current
        if (target?.supportsWallpaper == true) {
            WallpaperEditor(s, target, apply = { save(apply = true) }) {
                s.wallpaperTarget = null
                s.popup = ""
            }
            return
        }
    }
    if (s.popup == "preview") {
        BackHandler { s.popup = "" }
        Column(Modifier.fillMaxSize().background(BizColors.Bg)) {
            Bar {
                Action("‹ 继续编辑") { s.popup = "" }
                if (!s.showMusicControls && (s.doc.usesMusicWidgets || s.doc.usesNavBay)) {
                    Action("模拟歌词") { s.openMusicSimulation() }
                }
                Action(if (s.dark) "夜间" else "日间") { s.dark = !s.dark }
                Hub.platform.profile.pages.forEach { page ->
                    Action("第 $page 页", selected = s.page == page) { s.page = page }
                }
            }
            StudioCanvas(s, Modifier.weight(1f).fillMaxWidth(), previewOnly = true)
            if (s.showMusicControls) StudioMusicControls(s)
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth()
                .background(BizColors.Rail)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Action(if (s.editingComponent) "‹ 取消" else "‹ 主题库") { leave() }
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Action(if (s.editingComponent) "组件  ·  " + s.doc.manifest.name else "✎  " + s.doc.manifest.name + "   v" + s.doc.manifest.version, modifier = Modifier.weight(1f, fill = false)) {
                    s.popup = if (s.editingComponent) "renameComponent" else "rename"
                }
                Text(
                    if (s.saving) "处理中" else if (s.editingComponent) "组件编辑" else if (s.dirty) "编辑中" else "已保存",
                    color = BizColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
            Action("撤销", enabled = s.canUndo) { s.history(true) }
            Action("重做", enabled = s.canRedo) { s.history(false) }
            if (done != null) {
                Action("画布尺寸") {
                    s.multiple = false
                    s.select(s.scopeRoot)
                    s.drawer = "props"
                    focus = false
                }
                Action("完成", primary = true, enabled = !s.saving) { done() }
            } else {
                Action("保存草稿") { save() }
                Action("应用", primary = true) { s.popup = "apply" }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // IME resize must not dispose Inspector or its active number/text dialog.
            val compact = maxWidth < 1200.dp || LocalConfiguration.current.screenHeightDp < 598
            val large = maxWidth >= 1500.dp
            Row(Modifier.fillMaxSize()) {
                if (!compact && !focus) Tree(s, Modifier.width(if (large) 290.dp else 236.dp))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Bar {
                        if (compact) {
                            Action("节点") { s.drawer = "tree" }
                            Action("属性") { s.drawer = "props" }
                        } else Action(if (focus) "展开面板" else "收起面板") { focus = !focus }
                        Action(s.lampView.title, selected = s.lampView != LampView.SIMULATED) {
                            s.popup = "lampView"
                        }
                        Action("壁纸") { s.popup = "chooseWallpaper" }
                        Action("模拟车况") { s.popup = "simulate" }
                        Action(if (s.dark) "夜间" else "日间", selected = true) { s.dark = !s.dark }
                        Action("第 ${s.page} 页") { s.popup = "page" }
                        Action("预览") { s.popup = "preview" }
                        if (!s.editingComponent) Action("性能检查") { s.popup = "performance" }
                    }
                    StudioCanvas(s, Modifier.weight(1f).fillMaxWidth())
                    if (s.showMusicControls) StudioMusicControls(s) else Bar {
                        Action("适应") {
                            s.zoom = 1f
                            s.pan = Offset.Zero
                        }
                        Action("−") { s.zoom = (s.zoom / 1.25f).coerceAtLeast(.3f) }
                        Action("＋") { s.zoom = (s.zoom * 1.25f).coerceAtMost(6f) }
                        Action("吸附", selected = s.snap) { s.snap = !s.snap }
                        Action("网格", selected = s.grid) { s.grid = !s.grid }
                        Action("锁比例", selected = s.ratio) { s.ratio = !s.ratio }
                        Action("对齐") { s.popup = "align" }
                        if (s.doc.widgets.any { it.type == WidgetType.VIDEO_SLOT }) {
                            Action("槽位辅助线", selected = s.showAllSlotGuides) {
                                s.showAllSlotGuides = !s.showAllSlotGuides
                            }
                        }
                    }
                }
                if (!compact && !focus) Inspector(s, Modifier.width(if (large) 376.dp else 314.dp))
            }
            if (compact && s.drawer.isNotEmpty()) {
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(.4f)).clickable {
                        s.drawer = ""
                    }
                )
                val left = s.drawer == "tree"
                Column(
                    Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
                        .width(360.dp)
                        .fillMaxHeight()
                        .background(BizColors.Rail)
                        .clickable(enabled = false) {}
                ) {
                    Action("收起面板", modifier = Modifier.fillMaxWidth()) { s.drawer = "" }
                    if (left) Tree(s, Modifier.fillMaxWidth())
                    else Inspector(s, Modifier.fillMaxWidth())
                }
            }
        }
    }
    if (s.message.isNotBlank())
        AlertDialog(
            onDismissRequest = { s.message = "" },
            text = { Text(s.message) },
            confirmButton = { Action("知道了") { s.message = "" } },
        )
    fun close() {
        s.popup = ""
    }
    val pages = Hub.platform.profile.pages
    ComponentDialogs(s)
    when (val key = s.popup) {
        "discardComponent" -> Confirm("放弃这次编辑？", "返回后保留进入组件前的内容。", ::close, back)
        "renameComponent" -> TextEntry("组件名称", s.doc.manifest.name, ::close) { name ->
            if (name.isNotBlank()) s.edit(s.scopeRoot) { it.copy(label = name.trim()) }
        }
        "rename" ->
            ThemeMetadataEditor(s.doc.manifest, ::close) {
                if (it.author != s.doc.manifest.author && it.author.isNotBlank()) {
                    Hub.rememberThemeAuthor(it.author, force = true)
                }
                s.change(s.doc.copy(manifest = it))
                close()
            }
        "lampView" ->
            StudioDialog("灯位显示 · 仅编辑画布", ::close) {
                val explanations =
                    mapOf(
                        LampView.DIM to "熄灭的灯淡显，选中后常亮",
                        LampView.ON to "当前页灯位全部点亮，暂停闪烁",
                        LampView.SIMULATED to "按模拟车况显示，熄灭的灯不补亮",
                    )
                LampView.entries.forEach { view ->
                    Action(
                        view.title + "  ·  " + explanations.getValue(view),
                        selected = view == s.lampView,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        s.lampView = view
                        close()
                    }
                }
                Text("灯位辅助不会改变主题或实际投屏。点“预览”查看模拟效果。", color = BizColors.TextSecondary)
            }
        "chooseWallpaper" -> WallpaperPicker(s, ::close)
        "simulate" -> Simulation(s, ::close)
        "performance" -> BakeDialog(s.doc, s.preview, ::close)
        "apply" -> Confirm("应用到仪表？", "校验通过后立即应用到仪表。", ::close) { save(apply = true) }
        "page" -> Choices("预览分页", pages.map { "第 $it 页" }, ::close) { s.page = pages[it] }
        "new",
        "child",
        "component" -> StudioChooser(s, key, ::close, scope)
        "align" ->
            Choices("对齐与分布", AlignmentOp.entries.map { it.title }, ::close) {
                s.command { s.doc.align(s.ids, AlignmentOp.entries[it]) }
            }
        "hits" ->
            Choices("重叠节点", s.candidates.map { s.scene.nodes.getValue(it).label }, ::close) {
                s.select(s.candidates[it])
            }
        "parent" -> {
            val groups =
                s.scene.ordered.filter {
                    it.type == WidgetType.GROUP && !it.locked && it.id !in s.ids && it.id != s.scopeRoot
                }
            Choices("移动到", listOf(if (s.editingComponent) "组件根节点" else "场景根节点") + groups.map { it.label }, ::close) { i ->
                s.command { s.doc.reparent(s.ids, groups.getOrNull(i - 1)?.id ?: s.scopeRoot) }
            }
        }
        "delete" ->
            Confirm("删除选中节点？", "包含所有下级节点，可以撤销。", ::close) {
                val removed = s.scene.subtree(s.ids)
                s.change(
                    s.doc.copy(widgets = s.doc.widgets.filterNot { it.id in removed }),
                    emptySet(),
                )
            }
        "dark",
        "light",
        "font" -> {
            val target = remember(key) { s.current!!.id }
            fun assign(path: String) {
                s.edit(target) {
                    when (key) {
                        "dark" -> it.copy(assetDark = path)
                        "light" -> it.copy(assetLight = path)
                        else -> it.copy(fontPath = path)
                    }
                }
            }
            AssetPicker(
                if (key == "font") "fonts" else "images",
                s.doc,
                ::close,
                ::assign,
                ::assign,
            ) {
                Hub.themeRepo.addAsset(s.doc.manifest.id, key == "font", it)
            }
        }
    }
}

@Composable
private fun Simulation(s: StudioState, close: () -> Unit) {
    val lamps = Hub.platform.profile.lamps.entries.filterNot {
        it.key == "hv" || !ComponentSamples.supportsLamp(s.vehicleModel, it.key)
    }
    StudioDialog("模拟车况 · 仅供预览", close) {
        LazyColumn(Modifier.heightIn(max = 580.dp)) {
            item {
                Action("音乐与歌词 · 在画布上模拟播放和拖动进度", Modifier.fillMaxWidth()) {
                    s.openMusicSimulation()
                    close()
                }
                VehicleExamples(s)
            }
            item {
                Bar {
                    listOf("行驶", "驻车", "能量回收", "低电量").forEachIndexed { i, name ->
                        Action(name, selected = i == s.sample) {
                            s.sample = i
                            s.scenario = 0
                            s.speed = if (i == 1) 0 else 86
                            s.demoGear = if (i == 1) "P" else "D"
                            s.lamps = if (i == 3) listOf("soc_low") else emptyList()
                        }
                    }
                }
                Bar {
                    listOf("P", "R", "N", "D").forEach { gear ->
                        Action(gear, selected = (if (s.scenario == 3) "P" else s.demoGear) == gear, enabled = s.scenario != 3) { s.demoGear = gear }
                    }
                    Action(if (s.electric) "纯电" else "插混", enabled = s.vehicleModel != "EQ100") {
                        s.electric = !s.electric
                    }
                    Action("模拟视频", selected = s.showSlot) { s.showSlot = !s.showSlot }
                }
                val previewSpeed = if (s.scenario == 3) 0 else s.speed
                Text("车速   $previewSpeed km/h")
                Slider(previewSpeed.toFloat(), { s.speed = it.toInt() },
                    enabled = s.scenario != 3, valueRange = 0f..240f)
                Bar {
                    Action("全部点亮") { s.lamps = (lamps.map { it.key } + "hv").distinct() }
                    Action("清空") {
                        s.lamps = emptyList()
                        s.scenario = 0
                        s.bodyWord = 0
                        s.assistPreview = AssistPreview()
                    }
                    Action("查看效果", primary = true, click = close)
                }
            }
            items(InstrumentSignals.bodyBitsFor(s.vehicleModel)) { (bit, name) ->
                val mask = 1 shl bit
                Toggle("车模 · $name", s.bodyWord and mask != 0) {
                    s.bodyWord = if (it) s.bodyWord or mask else s.bodyWord and mask.inv()
                }
            }
            item { Text("仪表指示灯", color = BizColors.TextSecondary) }
            items(lamps) { (key, name) ->
                Toggle(name, key in s.lamps) { s.lamps = if (it) s.lamps + key else s.lamps - key }
            }
        }
    }
}

@Composable
private fun Tree(s: StudioState, modifier: Modifier) {
    val query = s.treeQuery
    val rows = mutableListOf<Pair<ThemeWidget, Int>>()
    val names = Hub.platform.profile.lamps
    fun visit(parent: String, depth: Int) {
        for (w in s.scene.children[parent].orEmpty().sortedByDescending { it.zIndex }) {
            val matches =
                query.isBlank() ||
                    w.label.contains(query, true) ||
                    w.id.contains(query, true) ||
                    w.lampKey.contains(query, true) ||
                    names[w.lampKey]?.contains(query, true) == true
            if (matches && (!s.lampsOnly || w.isLampNode))
                rows.add(w to if (s.lampsOnly) 0 else depth)
            if (s.lampsOnly || w.id !in s.folds || query.isNotBlank()) visit(w.id, depth + 1)
        }
    }
    visit("", 0)
    val listState = rememberLazyListState()
    var drop by remember { mutableStateOf("") }
    val currentRows by rememberUpdatedState(rows)
    LaunchedEffect(s.reveal) {
        if (s.reveal > 0) {
            val idx = rows.indexOfFirst { it.first.id == s.ids.lastOrNull() }
            if (idx >= 0) listState.scrollToItem(idx)
        }
    }
    LaunchedEffect(s.ids, s.lampsOnly, query) {
        val idx = rows.indexOfFirst { it.first.id == s.ids.lastOrNull() }
        if (idx >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == idx })
            listState.scrollToItem(idx)
    }
    Column(
        modifier.fillMaxHeight().background(BizColors.Rail).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Title(if (s.lampsOnly) "灯位 ${rows.size}" else "节点 ${s.doc.widgets.size}")
            Action("＋ 新建", selected = true) { s.popup = "new" }
        }
        OutlinedTextField(
            query,
            { s.treeQuery = it },
            placeholder = { Text(if (s.lampsOnly) "搜索灯位" else "搜索节点") },
            trailingIcon = { Action("只看灯", selected = s.lampsOnly) { s.lampsOnly = !s.lampsOnly } },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (rows.isEmpty() && s.lampsOnly) {
            Text("没有匹配的灯位，关闭“只看灯”可查看其他节点。", color = BizColors.TextSecondary)
        }
        LazyColumn(Modifier.weight(1f), state = listState) {
            items(rows, key = { it.first.id }) { (w, depth) ->
                val chosen = w.id in s.ids
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (drop == w.id) BizColors.Selected
                            else if (chosen) BizColors.AccentSoft else Color.Transparent
                        )
                        .then(if (drop == w.id) Modifier.border(1.dp, BizColors.Accent, RoundedCornerShape(8.dp)) else Modifier)
                        .pointerInput(w.id) {
                            var y = 0f
                            detectDragGesturesAfterLongPress(
                                onDragStart = { point ->
                                    val item =
                                        listState.layoutInfo.visibleItemsInfo.firstOrNull {
                                            it.key == w.id
                                        }
                                    y = (item?.offset ?: 0) + point.y
                                },
                                onDragCancel = { drop = "" },
                                onDragEnd = {
                                    val target = drop
                                    drop = ""
                                    if (target.isNotBlank()) {
                                        s.command { s.doc.dropNode(w.id, target) }
                                        s.ids = setOf(w.id)
                                        s.folds -= target
                                    }
                                },
                            ) { change, amount ->
                                change.consume()
                                y += amount.y
                                val idx =
                                    listState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { y >= it.offset && y < it.offset + it.size }
                                        ?.index
                                drop = idx?.let { currentRows.getOrNull(it)?.first?.id }.orEmpty()
                            }
                        }
                        .clickable { s.select(w.id) }
                        .padding(start = (depth * 12).coerceAtMost(48).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val expandable = !s.lampsOnly && w.id in s.scene.children
                    Text(
                        if (expandable) (if (w.id in s.folds) "▶" else "▼")
                        else if (w.locked) "◆" else if (w.isLampNode) "灯" else "·",
                        modifier =
                            Modifier.clickable(enabled = expandable) {
                                    s.folds =
                                        if (w.id in s.folds) s.folds - w.id else s.folds + w.id
                                }
                                .padding(horizontal = 9.dp, vertical = 12.dp),
                        color = BizColors.TextSecondary,
                    )
                    Text(
                        w.label,
                        Modifier.weight(1f),
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color =
                            if (chosen) BizColors.Accent
                            else if (w.visible) BizColors.TextPrimary else BizColors.TextSecondary,
                    )
                    Text(
                        if (w.visible) "显" else "隐",
                        color = BizColors.TextSecondary,
                        modifier =
                            Modifier.clickable(
                                    enabled = s.scene.world.getValue(w.id).locked.not()
                                ) {
                                    s.edit(w.id) { it.copy(visible = !it.visible) }
                                }
                                .padding(12.dp),
                    )
                }
            }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Action("多选", selected = s.multiple) {
                s.multiple = !s.multiple
                if (!s.multiple) s.ids = setOfNotNull(s.ids.lastOrNull())
            }
            Action("合成为组件", enabled = s.ids.isNotEmpty() && s.scopeRoot !in s.ids) { s.popup = "combine" }
            Action("成组", enabled = s.ids.isNotEmpty() && s.scopeRoot !in s.ids) { s.group() }
            Action("移动到", enabled = s.ids.isNotEmpty() && s.scopeRoot !in s.ids) { s.popup = "parent" }
        }
    }
}

@Composable
private fun StudioCanvas(s: StudioState, modifier: Modifier, previewOnly: Boolean = false) {
    val m = s.doc.manifest
    val assets = LocalContext.current.applicationContext.assets
    val customPrefs = previewVisualPrefs(s.doc, s.previewBay)
    val music = s.sampleMusic
    val renderer = remember(assets, customPrefs) {
        ThemeCanvasRenderer().apply {
            setIconProvider(AssetClusterIconProvider(assets))
            if (customPrefs != null) setL31VisualPrefs(customPrefs)
        }
    }
    SideEffect { renderer.setL31MusicDataSource(music) }
    val demoNow = ComponentSamples.PREVIEW_TIME_MS
    val clock = rememberEffectClock(s.doc)
    val demoNav = remember(s.doc.usesNavigationWidgets, s.navPreview) {
        if (s.doc.usesNavigationWidgets) ComponentSamples.nav(demoNow, s.navPreview) else null
    }
    DisposableEffect(renderer) { onDispose { renderer.clearCache() } }
    val state =
        remember(s.dark, s.speed, s.page, s.sample, s.lamps, s.electric, s.demoGear,
            s.vehicleModel, s.driving, s.scenario, s.bodyWord, s.assistPreview) { s.preview }
    // Keep gesture detectors alive across selection and drag while always hit-testing the
    // same projection that painted the current frame.
    val editor by
        rememberUpdatedState(
            remember(s.doc, state, s.ids, s.lampView, s.showAllSlotGuides, demoNav, music, customPrefs) {
                EditorScene(
                    s.scene,
                    state,
                    if (previewOnly) emptySet() else s.ids,
                    if (previewOnly) LampView.SIMULATED else s.lampView,
                    Hub.platform.profile.lamps.keys,
                    showAllSlotGuides = !previewOnly && s.showAllSlotGuides,
                    nav = demoNav, music = music?.snapshotMusic(), now = demoNow, prefs = renderer.getL31VisualPrefs(),
                )
            }
        )
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val fit = min((size.width - 34f) / m.width, (size.height - 34f) / m.height).coerceAtLeast(.01f)
    fun origin(scale: Float): Offset {
        val p = Offset((size.width - scale * m.width) / 2, (size.height - scale * m.height) / 2) + if (previewOnly) Offset.Zero else s.pan
        // Share pixel-aligned coordinates between rendering and hit testing at 1:1.
        return if (abs(scale - 1f) < 1e-6f) Offset(round(p.x), round(p.y)) else p
    }
    LaunchedEffect(s.locateLamp, s.ids, size) {
        if (previewOnly || size.width == 0 || size.height == 0) return@LaunchedEffect
        val selected = s.current ?: return@LaunchedEffect
        val w = s.scene.world.getValue(selected.id)
        if (!w.isLampNode) return@LaunchedEffect
        val requested = s.locateLamp == w.id
        val scale = fit * s.zoom
        val corner = origin(scale) + Offset(w.x * scale, w.y * scale)
        val offscreen =
            corner.x < 0 ||
                corner.y < 0 ||
                corner.x + w.width * scale > size.width ||
                corner.y + w.height * scale > size.height
        if (requested || offscreen) {
            if (requested) {
                val target = min(size.width * 0.75f / w.width, size.height * 0.38f / w.height)
                s.zoom = (target / fit).coerceIn(1f, 6f)
                s.locateLamp = null
            }
            s.pan =
                Offset((m.width - w.width) / 2f - w.x, (m.height - w.height) / 2f - w.y) *
                    (fit * s.zoom)
        }
    }
    fun point(touch: Offset): Offset {
        val scale = fit * s.zoom
        return (touch - origin(scale)) / scale
    }
    val previewColors = bizPalette(s.dark)
    Box(modifier.clipToBounds().background(BizColors.Bg)) {
        Canvas(
            Modifier.fillMaxSize()
                .onSizeChanged { size = it }
                .pointerInput(fit, previewOnly) {
                    if (previewOnly) return@pointerInput
                    detectTapGestures(
                        onTap = { touch ->
                            val p = point(touch)
                            val hit = editor.hits(p.x, p.y).firstOrNull()
                            if (hit != null) s.select(s.canvasTarget(hit.id))
                            else if (!s.multiple && s.current?.type == WidgetType.VIDEO_SLOT) {
                                s.ids = emptySet()
                            }
                        },
                        onDoubleTap = { touch ->
                            val p = point(touch)
                            val hit = editor.hits(p.x, p.y).firstOrNull()
                            if (hit != null) {
                                val target = s.canvasTarget(hit.id)
                                val root = (s.scene.ancestors(target).map { it.id } + target).lastOrNull {
                                    it in s.doc.componentRoots && it != s.scopeRoot
                                }
                                if (root != null) s.openComponent(root) else s.select(target)
                            }
                        },
                        onLongPress = { touch ->
                            val p = point(touch)
                            s.candidates = editor.hits(p.x, p.y).map { it.id }
                            if (s.candidates.isNotEmpty()) s.popup = "hits"
                        },
                    )
                }
                .pointerInput(fit, previewOnly) {
                    if (previewOnly) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val anchor = point(down.position)
                        val n = s.current?.takeIf { it.id != s.scopeRoot }?.let { editor.displayBounds(it.id) }
                        val handle = 24.dp.toPx() / (fit * s.zoom)
                        val corner =
                            if (n == null || s.ids.size > 1 || n.locked || !editor.shown(n.id)) -1
                            else
                                (0..3).firstOrNull { c ->
                                    val dx =
                                        (anchor.x - n.x - (c % 2) * n.width) *
                                            (if (c % 2 == 0) 1 else -1)
                                    val dy =
                                        (anchor.y - n.y - (c / 2) * n.height) *
                                            (if (c / 2 == 0) 1 else -1)
                                    dx >= -handle &&
                                        dx < min(handle, n.width / 4f) &&
                                        dy >= -handle &&
                                        dy < min(handle, n.height / 4f)
                                } ?: -1
                        val inside =
                            n != null &&
                                !n.locked &&
                                editor.shown(n.id) &&
                                anchor.x >= n.x &&
                                anchor.x <= n.x + n.width &&
                                anchor.y >= n.y &&
                                anchor.y <= n.y + n.height
                        val hit = editor.hits(anchor.x, anchor.y).firstOrNull { it.id != s.scopeRoot }
                        var multi = false
                        var dragging = false
                        var moving = false
                        do {
                            val event = awaitPointerEvent()
                            val fingers = event.changes.count { it.pressed }
                            if (fingers > 1) {
                                if (moving) s.finishDrag(cancel = true)
                                moving = false
                                multi = true
                                val zoom = (s.zoom * event.calculateZoom()).coerceIn(.25f, 6f)
                                val center = event.calculateCentroid(useCurrent = false)
                                if (center.isSpecified) {
                                    val before = point(center)
                                    s.zoom = zoom
                                    s.pan +=
                                        center + event.calculatePan() -
                                            (origin(fit * zoom) + before * (fit * zoom))
                                }
                                event.changes.forEach { it.consume() }
                            } else if (!multi && fingers == 1) {
                                val pointer = event.changes.first { it.pressed }
                                val dist = pointer.position - down.position
                                if (!dragging && dist.getDistance() > viewConfiguration.touchSlop) {
                                    dragging = true
                                    moving = inside || corner >= 0 || hit != null
                                    if (moving) {
                                        if (
                                            !inside && corner < 0 && hit != null && hit.id !in s.ids
                                        )
                                            s.select(s.canvasTarget(hit.id))
                                        s.beginDrag()
                                    }
                                }
                                if (dragging) {
                                    if (moving)
                                        s.drag(
                                            (dist.x / (fit * s.zoom)).roundToInt(),
                                            (dist.y / (fit * s.zoom)).roundToInt(),
                                            corner,
                                        )
                                    else s.pan += pointer.position - pointer.previousPosition
                                    pointer.consume()
                                }
                            }
                            if (fingers == 0 && moving) {
                                val dist = event.changes.first().position - down.position
                                s.drag(
                                    (dist.x / (fit * s.zoom)).roundToInt(),
                                    (dist.y / (fit * s.zoom)).roundToInt(),
                                    corner,
                                )
                            }
                        } while (event.changes.any { it.pressed })
                        if (moving) s.finishDrag()
                    }
                }
        ) {
            val scale = if (previewOnly) fit else fit * s.zoom
            val pos = origin(scale)
            val c = drawContext.canvas.nativeCanvas
            c.save()
            c.translate(pos.x, pos.y)
            c.scale(scale, scale)
            c.clipRect(0, 0, m.width, m.height)
            c.drawColor(android.graphics.Color.BLACK)
            renderer.renderEditor(c, editor, s.showSlot, demoNav, demoNow, clock.longValue)
            c.restore()
            if (previewOnly) return@Canvas
            drawRect(
                Color(0x665DA9B9),
                pos,
                Size(m.width * scale, m.height * scale),
                style = Stroke(1f),
            )
            if (s.grid) {
                for (x in 0..m.width step 32) drawLine(
                    Color(0x346CCAC8),
                    pos + Offset(x * scale, 0f),
                    pos + Offset(x * scale, m.height * scale),
                )
                for (y in 0..m.height step 32) drawLine(
                    Color(0x346CCAC8),
                    pos + Offset(0f, y * scale),
                    pos + Offset(m.width * scale, y * scale),
                )
            }
            for (id in s.ids) {
                val w = editor.displayBounds(id) ?: continue
                val xy = pos + Offset(w.x * scale, w.y * scale)
                val wh = Size(w.width * scale, w.height * scale)
                val color = if (w.locked || !editor.shown(w.id)) previewColors.Warn else previewColors.Accent
                drawRect(color, xy, wh, style = Stroke(2.dp.toPx()))
                if (id != s.scopeRoot && !w.locked && editor.shown(w.id))
                    for (i in 0..3) drawCircle(
                        color,
                        6.dp.toPx(),
                        xy + Offset(wh.width * (i % 2), wh.height * (i / 2)),
                    )
            }
        }
        if (!previewOnly) Text(
            "${m.width} × ${m.height}   ·   ${(fit*s.zoom*100).roundToInt()}%" +
                if (1f / fit in .25f..6f && abs(fit * s.zoom - 1f) >= 1e-6f) "   ·   点击 1:1" else "",
            color = Color.White,
            fontSize = 13.sp,
            modifier =
                Modifier.align(Alignment.BottomStart)
                    .background(Color.Black.copy(.6f))
                    .clickable {
                        s.zoom = (1f / fit).coerceIn(.25f, 6f)
                        s.pan = Offset.Zero
                    }
                    .padding(6.dp),
        )
    }
}

@Composable
private fun ThemeMetadataEditor(m: ThemeManifest, close: () -> Unit, save: (ThemeManifest) -> Unit) {
    var name by remember { mutableStateOf(m.name) }
    var author by remember { mutableStateOf(m.author) }
    var version by remember { mutableStateOf(m.version) }
    var models by remember { mutableStateOf(m.supportedModels.toSet()) }
    val validVersion = workVersion.matches(version)
    StudioDialog("主题信息", close) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(),
                label = { Text("主题名称") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(author, { author = it.take(64) }, Modifier.weight(1f),
                    label = { Text("作者") }, singleLine = true)
                OutlinedTextField(version, { version = it.trim().take(14) }, Modifier.weight(1f),
                    label = { Text("主题版本（例如 1.2.0）") }, singleLine = true, isError = !validVersion)
            }
            Text("适用车型", color = BizColors.TextSecondary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("未声明", selected = models.isEmpty()) { models = emptySet() }
                Action("全部车型", selected = models == storeModels.keys) { models = storeModels.keys.toSet() }
                for ((id, title) in storeModels) {
                    Action(title, selected = id in models) {
                        models = if (id in models) models - id else models + id
                    }
                }
            }
            Text("请选择验证过的车型。更改适用范围不会删除独立布局。", color = BizColors.TextSecondary)
            Action("保存信息", primary = true, enabled = name.isNotBlank() && validVersion) {
                save(m.copy(name = name.trim(), author = author.trim(), version = version,
                    supportedModels = models.toList()))
            }
        }
    }
}

// Only invalidate the canvas. Synchronized lyric scrolling uses the music sample's
// position and should not start a second animation loop while the sample is paused.
@Composable
private fun rememberEffectClock(doc: ThemePackage): LongState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val clock = remember { mutableLongStateOf(ComponentSamples.PREVIEW_TIME_MS) }
    val timed = remember(doc) {
        doc.widgets.any { w ->
            val fx = w.effects ?: return@any false
            val lyricOnly = w.visual == "native.music.lyric" && w.binding == "media_lyric_current" &&
                fx.motions.all { it.kind == EffectKind.SCROLL } && fx.states.none { it.blinkMs > 0 }
            !lyricOnly && (fx.timed || fx.motions.any { it.smoothingMs > 0 })
        }
    }
    LaunchedEffect(lifecycle, timed) {
        if (timed) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                clock.longValue = android.os.SystemClock.elapsedRealtime()
                delay(66L)
            }
        }
    }
    return clock
}
