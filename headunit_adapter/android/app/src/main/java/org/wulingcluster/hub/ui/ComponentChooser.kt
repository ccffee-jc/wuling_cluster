package org.wulingcluster.hub.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.wulingcluster.hub.AssetClusterIconProvider
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.ParkingRadar
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent
import org.wulingcluster.theme.ComponentGroup
import org.wulingcluster.theme.ComponentLibrary
import org.wulingcluster.theme.OfficialTemplates
import org.wulingcluster.theme.ThemeCanvasRenderer
import org.wulingcluster.theme.ThemeManifest
import org.wulingcluster.theme.ThemePackage
import org.wulingcluster.theme.WidgetType

private data class ComponentChoice(
    val label: String,
    val type: WidgetType?,
    val kind: ClusterComponent? = null,
    val shelf: Shelf = Shelf.BASIC,
    val shape: String? = null,
    val template: ThemePackage? = null,
    val category: ComponentGroup? = kind?.group,
) {
    val id = if (template != null) "${shelf.name}.layout.${template.manifest.id}"
        else "${shelf.name}.${kind?.name ?: shape ?: type?.name ?: "SPEED_GROUP"}"
    val group = category?.label ?: shelf.title
    private val aliases = when (kind) {
        ClusterComponent.ALERTS -> "故障弹窗 告警 ADAS"
        ClusterComponent.DRIVER_ASSIST -> "智驾 ADAS 车道 前车 跟车 记忆领航 城市领航 云海"
        ClusterComponent.NAV_BACKDROP -> "官方导航 底图 分割线 壁纸 MP4 视频 背景"
        ClusterComponent.NAV_LEFT_WING -> "官方导航 左侧 时速 车速数字 定速 ACC 双向功率条 回收"
        ClusterComponent.NAV_RIGHT_WING -> "官方导航 右侧 油量 燃油 电量 SOC 纯电 综合续航"
        ClusterComponent.NAV_ODO -> "官方导航 ODO TRIP 里程表 小计里程"
        ClusterComponent.NAV_BAY -> "官方导航 翻页 分页 副屏 歌词 胎压 音乐 行程"
        ClusterComponent.SAFETY_BAR, ClusterComponent.NAV_TOP_BAR -> "官方导航 原车 45灯 灯带 指示灯 状态灯栏 状态栏"
        ClusterComponent.NAVIGATION -> "高德 中央 路线 导航全景 车模 智驾 车道"
        ClusterComponent.NAV_LIGHT -> "高德 巡航 多方向 红绿灯 倒计时 红灯 绿灯 黄灯"
        ClusterComponent.NAV_EVENTS -> "电子眼 区间测速 违法抓拍 违章 安全设施"
        ClusterComponent.NAV_ROAD -> "高德 巡航 道路 路名"
        ClusterComponent.NAV_LANES -> "高德 车道 引导"
        ClusterComponent.NAV_SERVICE -> "收费站 服务区"
        ClusterComponent.ASSIST_ROAD -> "官方导航 智驾 ADAS ACC 车道 变道 前方目标 路面 记忆领航 城市领航 云海"
        ClusterComponent.FRONT_TARGET -> "智驾 ADAS 前车 非机动车 骑行者 自行车 行人 锥桶 小车 大车 货车 客车"
        ClusterComponent.ROAD_MESSAGES -> "智驾 ADAS 地面 告警 弹窗 故障 接管 记忆领航 城市领航 云海 充电中"
        ClusterComponent.TAKEOVER -> "智驾 ADAS 接管告警 方向盘图标"
        ClusterComponent.REAR_WARNING -> "智驾 ADAS 后车 后方碰撞 告警"
        ClusterComponent.LANE_DEPARTURE -> "智驾 ADAS 偏离预警"
        ClusterComponent.LANE_CHANGE -> "智驾 ADAS 换道 左变道 右变道"
        ClusterComponent.CAR -> "F510C F510S F410S EQ100 宝骏 云海 云朵 星光 自定义车模 车模换肤 车门 车灯 刹车 转向 远光 近光 雾灯"
        ClusterComponent.POWER_STATE -> "READY HV 经济+ 运动 模式"
        ClusterComponent.ENERGY -> "能源 电池 能源卡片 SOC"
        ClusterComponent.ENERGY_FLOW -> "能量流 混动 PHEV 发动机 车轮 电池 回收 发电 F510C F510S F410S 宝骏 云海 星光"
        ClusterComponent.NAV_MAP -> "大疆版地图导航 大疆 卓驭 DJI NOHD 地图 瓦片 建筑 路线 小地图 导航 0-Hook 车头朝上 F410S 宝骏 云海"
        ClusterComponent.MUSIC -> "音乐卡片 歌词 封面"
        ClusterComponent.TIRE_STATUS -> "胎压卡片 轮胎 胎温"
        ClusterComponent.TRACK -> "歌曲名称 歌名 歌手"
        ClusterComponent.CRUISE -> "定速 ACC"
        ClusterComponent.INDICATOR -> "READY HV 灯光"
        ClusterComponent.POWER_RAIL -> "能量回收"
        else -> when {
            shape == "state.image" -> "多状态图 状态图片 条件图片"
            shape != null -> ""
            type == WidgetType.BACKGROUND -> "壁纸 背景 图片 视频 MP4 渐变 动态 裁剪 调色"
            else -> ""
        }
    }

    fun matches(query: String) = query.isBlank() ||
        "$group $label $aliases $id ${shelf.title}".contains(query.trim(), ignoreCase = true)
}

private enum class Shelf(val title: String) {
    ALL("全部"), BASIC("基础"), SHAPES("图形"), OFFICIAL("官方模板"), NATIVE("原生"), LOCAL("我的组件"),
}

@Composable
internal fun ComponentChooser(
    key: String,
    close: () -> Unit,
    studio: StudioState,
    onChoose: (WidgetType?, ClusterComponent?) -> Unit,
    onShape: (String) -> Unit,
    onTemplate: (ClusterComponent) -> Unit,
    onInsertPackage: (ThemePackage) -> Unit,
    onEditLibrary: (ThemePackage?) -> Unit,
) {
    val replace = key == "component"
    val context = LocalContext.current.applicationContext
    val library = remember(context) { ComponentLibrary(context.filesDir) }
    val thumbnails = remember(studio) { ComponentThumbnails(context, studio.preview) }
    val scope = rememberCoroutineScope()
    val notice = rememberNotice()
    var revision by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<ThemePackage?>(null) }
    val locals by produceState<List<ThemePackage>?>(null, revision, replace) {
        if (!replace) value = withContext(Dispatchers.IO) { library.list() }
    }
    // Bundled layouts have no native instrument ID. They are read-only sources for insertion.
    val bundled by produceState<List<ComponentChoice>?>(null, context, replace) {
        if (!replace) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    OfficialTemplates.bundled(context.cacheDir).map {
                        ComponentChoice(it.manifest.name, null, shelf = Shelf.OFFICIAL,
                            template = it, category = OfficialTemplates.groupOf(it))
                    }
                }
            }.getOrElse {
                notice("读取内置组件失败，请检查模板素材")
                emptyList()
            }
        }
    }
    val choices = remember(key, locals, bundled) {
        buildList {
            typeLabels.forEach { (type, label) -> add(ComponentChoice(label, type)) }
            add(ComponentChoice("多状态图片", WidgetType.IMAGE, shape = "state.image"))
            if (key == "new") add(ComponentChoice("车速组预设", null))
            shapeChoices.forEach { (id, label) ->
                add(ComponentChoice(label, WidgetType.BACKGROUND, shelf = Shelf.SHAPES, shape = id))
            }
            if (!replace) {
                for (item in OfficialTemplates.kinds) {
                    add(ComponentChoice(item.label, WidgetType.INSTRUMENT, item, Shelf.OFFICIAL))
                }
                addAll(bundled.orEmpty())
                locals.orEmpty().forEach {
                    add(ComponentChoice(it.manifest.name, null, shelf = Shelf.LOCAL, template = it))
                }
            }
            ClusterComponent.entries.forEach {
                add(ComponentChoice(it.label, WidgetType.INSTRUMENT, it, Shelf.NATIVE))
            }
        }
    }
    var shelf by remember(key) { mutableStateOf(if (!replace && studio.showMyComponents) Shelf.LOCAL else Shelf.ALL) }
    LaunchedEffect(key) { studio.showMyComponents = false }
    var group by remember(key) { mutableStateOf<ComponentGroup?>(null) }
    var query by remember(key) { mutableStateOf("") }
    val visible = choices.filter {
        (shelf == Shelf.ALL || shelf == it.shelf) &&
            (group == null || group == it.category) && it.matches(query)
    }
    StudioDialog(if (replace) "更换绘制组件" else "新建节点 · 组件库", close) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                modifier = Modifier.weight(1f), placeholder = { Text("搜索名称、分类或组件 ID") },
                trailingIcon = { if (query.isNotEmpty()) CompactChip("清空") { query = "" } },
            )
            if (!replace) Action("＋ 新建组件", primary = true) {
                close()
                onEditLibrary(null)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in Shelf.entries) {
                if (replace && (s == Shelf.OFFICIAL || s == Shelf.LOCAL)) continue
                CompactChip(s.title, selected = s == shelf) {
                    shelf = s
                    group = null
                }
            }
        }
        if (shelf == Shelf.OFFICIAL || shelf == Shelf.NATIVE) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactChip("全部分类", selected = group == null) { group = null }
                ComponentGroup.entries.filter { g -> choices.any { it.shelf == shelf && it.category == g } }
                    .forEach { g -> CompactChip(g.label, selected = group == g) { group = g } }
            }
        }
        if (visible.isEmpty()) {
            val hint = when {
                !replace && (shelf == Shelf.OFFICIAL || shelf == Shelf.ALL) && bundled == null -> "正在读取官方模板…"
                shelf == Shelf.LOCAL && locals == null -> "正在读取本地组件…"
                shelf == Shelf.LOCAL && locals.isNullOrEmpty() ->
                    "还没有保存的组件。可以新建组件，或在节点树选中内容后保存到我的组件。"
                else -> "当前分类没有匹配的组件"
            }
            Text(hint, color = BizColors.TextSecondary)
        } else {
            key(shelf, group, query) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(240.dp),
                    modifier = Modifier.weight(1f, fill = false).heightIn(max = 428.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visible, key = { it.id }) { item ->
                        Column(Modifier.clip(RoundedCornerShape(12.dp)).background(BizColors.CardSub)) {
                            ComponentCard(item, thumbnails) {
                                close()
                                when {
                                    item.template != null -> onInsertPackage(item.template)
                                    item.shape != null -> onShape(item.shape)
                                    item.shelf == Shelf.OFFICIAL -> onTemplate(requireNotNull(item.kind))
                                    else -> onChoose(item.type, item.kind)
                                }
                            }
                            if (item.shelf == Shelf.LOCAL) item.template?.let { pkg ->
                                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Action("编辑", Modifier.weight(1f)) {
                                        close()
                                        onEditLibrary(pkg)
                                    }
                                    Action("删除", Modifier.weight(1f)) { pendingDelete = pkg }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    pendingDelete?.let { pkg ->
        Confirm("删除本地组件", "删除「${pkg.manifest.name}」及其素材。已添加到主题的副本会保留。",
            { pendingDelete = null }) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching { library.delete(pkg.manifest.id) }.getOrDefault(false)
                }
                revision++
                notice(if (ok) "已删除组件" else "删除失败，请检查组件是否存在")
            }
        }
    }
}

@Composable
private fun ComponentCard(item: ComponentChoice, thumbnails: ComponentThumbnails, insert: () -> Unit) {
    val dimensions = item.kind?.let { "${it.width} × ${it.height}" }
        ?: item.template?.manifest?.let { "${it.width} × ${it.height}" }
    Column(Modifier.fillMaxWidth().clickable(onClick = insert).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (item.shelf != Shelf.BASIC) {
            val thumb by produceState<Thumbnail?>(null, item.id, thumbnails) {
                value = thumbnails.get(item)
            }
            val previewColors = bizPalette(thumbnails.dark)
            Box(
                Modifier.fillMaxWidth().height(74.dp).clip(RoundedCornerShape(8.dp))
                    .background(previewColors.Bg),
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = thumb?.image
                if (bitmap != null) {
                    Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize().padding(4.dp),
                        filterQuality = FilterQuality.Medium)
                } else if (thumb != null) {
                    Text(thumb?.hint.orEmpty(), fontSize = 13.sp,
                        color = previewColors.TextSecondary)
                }
            }
        }
        Text(item.label, color = BizColors.TextPrimary, fontSize = 16.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val note = when (item.shelf) {
                Shelf.OFFICIAL -> "官方模板 · 可展开"
                Shelf.LOCAL -> "点击添加副本"
                Shelf.NATIVE -> "原生 · ${item.group}"
                else -> item.shelf.title
            }
            Text(note, Modifier.weight(1f), color = BizColors.Accent, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (dimensions != null) Text(dimensions, color = BizColors.TextSecondary, fontSize = 13.sp)
        }
    }
}

private data class Thumbnail(val image: Bitmap?, val hint: String = "")

/** Static samples only. Bound both raster size and parallel work on slow head units. */
private class ComponentThumbnails(context: android.content.Context, private val sample: StandardVehicleState) {
    val dark = sample.themeDark
    private val icons = AssetClusterIconProvider(context.assets)
    private val cache = android.util.LruCache<String, Thumbnail>(32)
    private val gate = Mutex()

    suspend fun get(item: ComponentChoice): Thumbnail = cache.get(item.id) ?: withContext(Dispatchers.Default) {
        gate.withLock {
            cache.get(item.id) ?: runCatching { render(item) }
                .getOrElse { Thumbnail(null, "暂无预览") }.also { cache.put(item.id, it) }
        }
    }

    private fun render(item: ComponentChoice): Thumbnail {
        val kind = item.kind
        val pkg = when {
            item.template != null -> item.template
            item.shelf == Shelf.OFFICIAL -> OfficialTemplates.create(requireNotNull(kind))
            else -> {
                val w = if (item.shape != null) createShape(item.shape, 1280, 480)
                    else requireNotNull(kind).create("sample", 1280, 480)
                ThemePackage(ThemeManifest("sample", item.label, width = w.width.coerceAtLeast(32),
                    height = w.height.coerceAtLeast(32)), listOf(w.copy(x = 0, y = (32 - w.height).coerceAtLeast(0) / 2)))
            }
        }
        val scenario = when (kind) {
            ClusterComponent.ALERTS, ClusterComponent.ROAD_MESSAGES, ClusterComponent.TIRE_STATUS -> 2
            null -> if (item.category == ComponentGroup.SAFETY) 2 else ComponentSamples.ASSIST
            ClusterComponent.CHARGING -> 3
            ClusterComponent.TAKEOVER, ClusterComponent.REAR_WARNING,
            ClusterComponent.LANE_DEPARTURE -> ComponentSamples.ASSIST_WARNING
            else -> ComponentSamples.ASSIST
        }
        val state = if (item.shelf == Shelf.LOCAL) sample else ComponentSamples.vehicle(
            sample.copy(activeLamps = listOf("hv_ready", "brake_system", "low_beam", "turn_left")),
            sample.modelId, sample.driveMode, scenario, sample.carBodyWord,
        )
        val m = pkg.manifest
        val scale = minOf(360f / m.width, 120f / m.height)
        val bitmap = Bitmap.createBitmap((m.width * scale).roundToInt().coerceAtLeast(1),
            (m.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val renderer = ThemeCanvasRenderer()
        val now = ComponentSamples.PREVIEW_TIME_MS
        try {
            renderer.setIconProvider(icons)
            renderer.setL31MusicDataSource(ComponentSamples.music)
            renderer.showAllIconsPreview = false
            renderer.preview(android.graphics.Canvas(bitmap), pkg, state, sampleVideo = true,
                elapsedMs = now, navSnapshot = if (pkg.usesNavigationWidgets) ComponentSamples.nav(now) else null)
        } finally {
            renderer.clearCache()
        }
        // A lamp or a conditional sub-tree can be fully transparent in this sample.
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            if (row.any { it ushr 24 != 0 }) return Thumbnail(bitmap)
        }
        bitmap.recycle()
        return Thumbnail(null, "当前模拟状态下无内容")
    }
}

@Composable
internal fun VehicleExamples(s: StudioState) {
    Bar {
        for (model in ComponentSamples.models) {
            CompactChip(model, selected = s.vehicleModel == model) {
                s.vehicleModel = model
                if (model != "F510S" && model != "F410S") {
                    if (s.driving == "P") s.driving = "N"
                    s.lamps = s.lamps - "hdc"
                }
            }
        }
    }
    if (s.vehicleModel == "EQ100") {
        Text("宝骏云朵 · 纯电。这里使用模拟车况，实际门灯和告警显示需实车核对。")
    }
    Bar {
        for ((mode, label) in mapOf("N" to "标准", "E" to "经济", "e" to "经济+", "S" to "运动", "P" to "个性化")) {
            if (mode != "P" || s.vehicleModel == "F510S" || s.vehicleModel == "F410S") {
                CompactChip(label, selected = s.driving == mode) { s.driving = mode }
            }
        }
    }
    Bar {
        listOf("自选", "车辆巡航", "告警", "充电", "智驾", "接管与预警").forEachIndexed { i, label ->
            CompactChip(label, selected = s.scenario == i) { s.scenario = i }
        }
        if (ParkingRadar.supports(s.vehicleModel)) {
            CompactChip("模拟倒车雷达", selected = false) {
                s.scenario = 0
                s.demoGear = "R"
                s.speed = 0
                s.navPreview = NavigationPreview.IDLE
            }
        }
        CompactChip("HV 高压上电", selected = "hv" in s.lamps) {
            s.lamps = if ("hv" in s.lamps) s.lamps - "hv" else s.lamps + "hv"
        }
        CompactChip("关闭车门和车灯") { s.bodyWord = 0 }
    }
    Bar {
        NavigationPreview.entries.forEach { scene ->
            CompactChip(scene.label, selected = s.navPreview == scene) { s.navPreview = scene }
        }
        CompactChip(if (s.previewMusic) "有音乐" else "无音乐", selected = s.previewMusic) {
            s.previewMusic = !s.previewMusic
        }
    }
    if (s.doc.usesNavBay) {
        Bar {
            CompactChip("副舱跟随设置", selected = s.previewBay == null) { s.previewBay = null }
            for (panel in listOf(L31SubPanelMode.MUSIC, L31SubPanelMode.TRIP, L31SubPanelMode.TPMS)) {
                CompactChip("副舱 · " + panel.label, selected = s.previewBay == panel) {
                    s.previewBay = panel
                    if (panel == L31SubPanelMode.MUSIC) s.previewMusic = true
                }
            }
        }
        Text("副舱预览仍优先显示告警，缺少音乐时自动切换到可用页。",
            color = BizColors.TextSecondary, fontSize = 14.sp)
    }
    if (s.scenario == ComponentSamples.ASSIST || s.scenario == ComponentSamples.ASSIST_WARNING) {
        val preview = s.assistPreview
        Bar {
            listOf("无目标", "小车", "货车", "骑行者", "行人", "锥桶", "客车", "未分类").forEachIndexed { code, label ->
                CompactChip(label, selected = preview.targetType == code) {
                    s.assistPreview = preview.copy(targetType = code)
                }
            }
        }
        if (preview.targetType !in listOf(0, 5)) {
            Bar {
                listOf("灰色", "蓝色", "黄色", "橙色", "红色").forEachIndexed { code, label ->
                    CompactChip(label, selected = preview.targetColor == code) {
                        s.assistPreview = preview.copy(targetColor = code)
                    }
                }
            }
        }
        Bar {
            if (s.scenario == ComponentSamples.ASSIST) {
                listOf("不变道", "左变道", "右变道").forEachIndexed { code, label ->
                    CompactChip(label, selected = preview.laneChange == code) {
                        s.assistPreview = preview.copy(laneChange = code)
                    }
                }
            } else {
                PreviewWarning.entries.forEach { warning ->
                    CompactChip(warning.label, selected = preview.warning == warning) {
                        s.assistPreview = preview.copy(warning = warning)
                    }
                }
            }
        }
    }
}
