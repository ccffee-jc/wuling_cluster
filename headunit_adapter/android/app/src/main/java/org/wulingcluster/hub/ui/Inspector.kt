package org.wulingcluster.hub.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.theme.*

@Composable
internal fun Choices(
    title: String,
    values: List<String>,
    close: () -> Unit,
    onChoose: (Int) -> Unit,
) {
    StudioDialog(title, close) {
        var filter by remember { mutableStateOf("") }
        if (values.size > 10)
            OutlinedTextField(
                filter,
                { filter = it },
                singleLine = true,
                placeholder = { Text("搜索") },
                modifier = Modifier.fillMaxWidth(),
            )
        LazyColumn(
            Modifier.heightIn(max = 460.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(values) { i, value ->
                if (value.contains(filter, true))
                    Action(value, modifier = Modifier.fillMaxWidth()) {
                        close()
                        onChoose(i)
                    }
            }
        }
    }
}

@Composable
internal fun TextEntry(
    title: String,
    initial: String,
    close: () -> Unit,
    number: Boolean = false,
    change: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    StudioDialog(title, close) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                text,
                { text = it.take(512) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text
                    ),
            )
            if (number)
                Bar {
                    listOf(-10, -1, 1, 10).forEach { step ->
                        Action(if (step > 0) "+$step" else "$step") {
                            text =
                                ((text.toFloatOrNull() ?: 0f) + step).toString().removeSuffix(".0")
                        }
                    }
                    Action("正负") {
                        text = if (text.startsWith("-")) text.removePrefix("-") else "-$text"
                    }
                }
            Action(
                "确定",
                primary = true,
                enabled = !number || text.toFloatOrNull()?.isFinite() == true,
                modifier = Modifier.fillMaxWidth(),
            ) {
                close()
                change(text)
            }
        }
    }
}

@Composable
private fun Field(
    name: String,
    value: String,
    modifier: Modifier = Modifier,
    number: Boolean = false,
    apply: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    if (open) TextEntry(name, value, { open = false }, number, apply)
    Row(
        modifier
            .clip(RoundedCornerShape(9.dp))
            .background(BizColors.CardSub)
            .clickable { open = true }
            .heightIn(min = 50.dp)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(name, color = BizColors.TextSecondary, fontSize = 15.sp)
        Text(
            value.ifEmpty { "填写" },
            Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = BizColors.TextPrimary,
        )
    }
}

@Composable
internal fun Num(
    name: String,
    value: Number,
    modifier: Modifier = Modifier,
    apply: (Float) -> Unit,
) {
    Field(name, value.toString().removeSuffix(".0"), modifier, number = true) {
        it.toFloatOrNull()?.let(apply)
    }
}

@Composable
internal fun Pick(name: String, key: String, values: Map<String, String>, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    if (open)
        Choices(name, if (values.size > 30) values.map { (id, label) ->
            if (id.isEmpty()) label else "$label  ·  " + Signals.wire(id)
        } else values.values.toList(), { open = false }) {
            change(values.keys.elementAt(it))
        }
    Action("$name   ·   ${values[key] ?: key}  ▾", modifier = Modifier.fillMaxWidth()) {
        open = true
    }
}

@Composable
internal fun PaintField(name: String, color: String, change: (String) -> Unit) {
    val notify = rememberNotice()
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(
                    Color(runCatching { android.graphics.Color.parseColor(color) }.getOrDefault(0))
                )
        )
        Field(name, color, Modifier.weight(1f)) {
            val hex = it.trim().removePrefix("#")
            if (hex.matches(Regex("([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})"))) change("#$hex")
            else notify("请输入 RRGGBB 或 AARRGGBB")
        }
    }
}

@Composable
private fun TextProperties(s: StudioState, n: ThemeWidget) {
    Pick("数据源", n.binding, mapOf("" to "固定文字") + Signals.names) { binding ->
        s.edit {
            it.copy(
                binding = binding,
                format = if (binding.isEmpty()) "文字" else "%s",
                topSafety = it.topSafety || binding == "speed_kmh",
            )
        }
    }
    if (
        n.binding !in
            listOf(
                "gear_strip",
                "odo_trip",
                "soc_range",
                "odo_short",
                "powertrain_mode",
                "page_label",
            )
    )
        Field(
            if (n.binding.isBlank()) "内容" else "格式 · %s 为数值",
            n.format,
            Modifier.fillMaxWidth(),
        ) { value ->
            s.edit { it.copy(format = value) }
        }
    if (n.binding in Signals.numeric)
        Pick(
            "小数位",
            n.precision.toString(),
            mapOf("-1" to "默认", "0" to "整数", "1" to "1", "2" to "2", "3" to "3"),
        ) { v ->
            s.edit { it.copy(precision = v.toInt()) }
        }
    Num("字号", n.fontSize, Modifier.fillMaxWidth()) { v ->
        s.edit { it.copy(fontSize = v.coerceIn(1f, 512f)) }
    }
    if (n.binding != "gear_strip") {
        Action(
            "字体  ·  " + n.fontPath.substringAfterLast('/').ifBlank { "系统默认" },
            modifier = Modifier.fillMaxWidth(),
        ) {
            s.popup = "font"
        }
        if (n.fontPath.isNotBlank()) Action("恢复系统字体") { s.edit { it.copy(fontPath = "") } }
        Toggle("粗体", n.bold) { v -> s.edit { it.copy(bold = v) } }
        Pick("文字对齐", n.align, mapOf("left" to "左对齐", "center" to "居中", "right" to "右对齐")) { v ->
            s.edit { it.copy(align = v) }
        }
        Pick("溢出", n.overflow, mapOf("fit" to "缩小适应", "clip" to "裁切", "legacy" to "自然宽度")) { v ->
            s.edit { it.copy(overflow = v) }
        }
    }
}

@Composable
private fun MeterProperties(s: StudioState, n: ThemeWidget) {
    Pick("数值", n.binding, Signals.names.filterKeys { it in Signals.numeric }) { v ->
        s.edit {
            if (v == "fuel_bars" && it.binding != v) it.copy(binding = v, min = 0f, max = 100f)
            else it.copy(binding = v)
        }
    }
    if (n.binding == "fuel_bars") {
        Text("0–100 使用原厂油表刻度，其他量程按原始值线性显示。", fontSize = 12.sp)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Num("最小", n.min, Modifier.weight(1f)) { v -> s.edit { it.copy(min = v) } }
        Num("最大", n.max, Modifier.weight(1f)) { v -> s.edit { it.copy(max = v) } }
    }
    Toggle("反向", n.reverse) { v -> s.edit { it.copy(reverse = v) } }
    if (n.type == WidgetType.ARC_GAUGE || n.component in listOf(ClusterComponent.NEEDLE, ClusterComponent.TRAIL)) {
        Num("起始角度", n.arcStart, Modifier.fillMaxWidth()) { v -> s.edit { it.copy(arcStart = v) } }
        Num("弧长角度", n.arcSweep, Modifier.fillMaxWidth()) { v ->
            s.edit { it.copy(arcSweep = v.coerceIn(-360f, 360f)) }
        }
        Num("线宽", n.stroke, Modifier.fillMaxWidth()) { v ->
            s.edit { it.copy(stroke = v.coerceIn(1f, 512f)) }
        }
    }
}

@Composable
private fun Conditions(s: StudioState, n: ThemeWidget) {
    val profile = Hub.platform.profile
    val pages = profile.pages.associate { it.toString() to "第 $it 页" }
    Pick("分页", n.pageFilter.toString(), mapOf("-1" to "全部") + pages) { v ->
        s.edit { it.copy(pageFilter = v.toInt()) }
    }
    val conditions = remember(profile.lamps, n.condition) {
        val lamps = profile.lamps + ("hv" to "HV 高压指示")
        val op = n.condition.substringBefore(':')
        val fixed = Signals.conditions + lamps.mapKeys { "on:" + it.key }.mapValues { "亮 · " + it.value } +
            lamps.mapKeys { "off:" + it.key }.mapValues { "灭 · " + it.value }
        val numeric = if (op in Signals.comparisons) n.condition.substringAfter(':') else "battery.soc:20"
        val source = if (op in Signals.presence) n.condition.substringAfter(':') else numeric.substringBefore(':')
        fixed + Signals.comparisons.mapKeys { it.key + ":" + numeric }.mapValues { "数值" + it.value + "阈值" } +
            Signals.presence.mapKeys { it.key + ":" + source }
    }
    Pick("条件", n.condition, conditions) { v -> s.edit { it.copy(condition = v) } }
    val c = n.condition.split(":")
    if (c.size == 3 && c[0] in Signals.comparisons) {
        val numbers = remember { Signals.names.filterKeys { it in Signals.numeric } }
        Pick("信号", Signals.legacy(c[1]), numbers) { v ->
            s.edit { it.copy(condition = listOf(c[0], Signals.wire(v), c[2]).joinToString(":")) }
        }
        Num("阈值", c[2].toFloatOrNull() ?: 0f, Modifier.fillMaxWidth()) { v ->
            if (v.isFinite()) s.edit { it.copy(condition = listOf(c[0], c[1], v).joinToString(":")) }
        }
    } else if (c.size == 2 && c[0] in Signals.presence) {
        Pick("信号", Signals.legacy(c[1]), Signals.names) { v ->
            s.edit { it.copy(condition = c[0] + ":" + Signals.wire(v)) }
        }
    }
}

@Composable
internal fun Inspector(s: StudioState, modifier: Modifier) {
    val n = s.current
    Column(modifier.fillMaxHeight().background(BizColors.Rail).padding(16.dp)) {
        if (n == null) {
            Title("属性")
            Spacer(Modifier.height(16.dp))
            Text("在画布或节点树中选择对象，或从预设开始。", color = BizColors.TextSecondary)
            Spacer(Modifier.height(12.dp))
            Action("＋ 新建节点", primary = true) { s.popup = "new" }
        } else
            key(n.id) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) panel@{
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val title = when {
                            n.id in s.doc.componentRoots -> "组合组件"
                            n.isShapeNode -> shapeChoices["shape." + n.effects?.shape?.kind?.name?.lowercase()]
                            else -> n.component?.label ?: typeLabels[n.type]
                        }
                        Title("属性  /  $title", Modifier.weight(1f))
                        if (n.isLampNode)
                            Action("放大定位", selected = true) {
                                s.locateLamp = n.id
                                s.drawer = ""
                            }
                    }
                    if (n.isLampNode) {
                        val world = s.scene.world.getValue(n.id)
                        val note =
                            when {
                                !world.visible -> "节点或上级已隐藏，请先恢复显示"
                                world.opacity == 0 -> "不透明度为零，请检查节点与上级"
                                s.lampView == LampView.SIMULATED -> "跟随模拟 · 轻触可切换灯位显示"
                                n.lampKey == "ALL_STRIP" -> "示例灯带 · 拖动调整整条灯带"
                                else -> "编辑常亮 · 拖中心移动，拖角缩放"
                            }
                        Text(
                            note,
                            color = BizColors.Accent,
                            fontSize = 14.sp,
                            modifier = Modifier.clickable { s.popup = "lampView" },
                        )
                    }
                    Toggle("锁定编辑", n.locked) { v -> s.edit { it.copy(locked = v) } }
                    if (s.scene.world.getValue(n.id).locked) {
                        Text("${n.label} · 已锁定，请先解锁自身或上级节点。", color = BizColors.Warn)
                        return@panel
                    }
                    val scopeRoot = n.id == s.scopeRoot
                    ComponentActions(s, n)
                    if (n.supportsWallpaper) {
                        Action("壁纸 · 裁剪、调色与视频", Modifier.fillMaxWidth(), selected = true) {
                            s.popup = "wallpaper"
                        }
                        n.wallpaper?.let { wall ->
                            Text("已设置 ${wall.rules.size} 条规则，按优先级显示。", color = BizColors.TextSecondary)
                        }
                    }
                    Field("名称", n.label, Modifier.fillMaxWidth()) { v ->
                        if (v.isNotBlank()) s.edit { it.copy(label = v) }
                    }
                    if (!scopeRoot) Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Action("复制") { s.command { s.doc.duplicate(s.ids) } }
                        Action("删除") { s.popup = "delete" }
                        Action("上移") { s.moveOrder(1) }
                        Action("下移") { s.moveOrder(-1) }
                    }
                    if (n.type == WidgetType.GROUP)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action("＋ 子节点") { s.popup = "child" }
                            if (!scopeRoot && n.id !in s.doc.componentRoots) Action("解组") { s.command { s.doc.ungroup(n.id) } }
                        }
                    Title(if (scopeRoot) "画布尺寸" else "位置与尺寸")
                    if (!scopeRoot) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Num("X", n.x, Modifier.weight(1f)) { v ->
                            s.edit { it.copy(x = v.toInt()) }
                        }
                        Num("Y", n.y, Modifier.weight(1f)) { v ->
                            s.edit { it.copy(y = v.toInt()) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Num("宽", n.width, Modifier.weight(1f)) { v ->
                            if (n.id in s.doc.componentRoots) s.resize(n.id, width = v.toInt())
                            else s.edit { it.copy(width = v.toInt().coerceAtLeast(1)) }
                        }
                        Num("高", n.height, Modifier.weight(1f)) { v ->
                            if (n.id in s.doc.componentRoots) s.resize(n.id, height = v.toInt())
                            else s.edit { it.copy(height = v.toInt().coerceAtLeast(1)) }
                        }
                    }
                    if (!scopeRoot) Pick(
                        "锚点",
                        n.anchor.toString(),
                        listOf("左上", "上中", "右上", "左中", "正中", "右中", "左下", "下中", "右下")
                            .mapIndexed { i, label -> i.toString() to label }
                            .toMap(),
                    ) { v ->
                        val w = s.scene.world.getValue(n.id)
                        s.edit { s.scene.place(it.copy(anchor = v.toInt()), w.x, w.y) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Num("层级", n.zIndex, Modifier.weight(1f)) { v ->
                            s.edit { it.copy(zIndex = v.toInt()) }
                        }
                        Num("不透明度", n.opacity, Modifier.weight(1f)) { v ->
                            s.edit { it.copy(opacity = v.toInt().coerceIn(0, 100)) }
                        }
                    }
                    if (n.id !in s.doc.componentRoots) Action(
                        if (n.type == WidgetType.GROUP) "＋ 添加组件" else "更换绘制组件",
                        selected = true,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        s.popup = "component"
                    }
                    if (n.visual == "native.car.shadow") {
                        Text("车身下的地面阴影。可调整位置、尺寸和不透明度。", color = BizColors.TextSecondary)
                    } else BehaviorInspector(s, n)
                    ShapeInspector(s, n)
                    SpecialInspector(s, n)
                    if (n.type == WidgetType.TEXT) TextProperties(s, n)
                    if (n.type == WidgetType.IMAGE)
                        Pick("图片内容", n.dynamic, mapOf("" to "静态图片", "media.cover" to "实时专辑封面")) { v ->
                            s.edit { it.copy(dynamic = v) }
                        }
                    if (n.supportsWallpaper && n.type == WidgetType.BACKGROUND && n.wallpaper == null)
                        Pick("背景内容", n.dynamic, mapOf("" to "常规", "media.cover_ambient" to "专辑封面氛围")) { v ->
                            s.edit { it.copy(dynamic = v) }
                        }
                    if (n.visual != "native.car.shadow" && !n.isShapeNode && n.type in listOf(WidgetType.BACKGROUND, WidgetType.IMAGE)) {
                        val corner = if (n.type == WidgetType.IMAGE && n.dynamic != DYNAMIC_COVER &&
                            n.effects?.clipCorners != true) 0f else n.cornerRadius
                        Num("圆角", corner, Modifier.fillMaxWidth()) { v ->
                            s.edit {
                                val r = v.coerceIn(0f, 4096f)
                                val fx = if (it.type == WidgetType.IMAGE && WidgetEffects.supports(it))
                                    (it.effects ?: WidgetEffects()).copy(clipCorners = r > 0f)
                                        .takeUnless { value -> value.empty }
                                else it.effects
                                it.copy(cornerRadius = r, effects = fx)
                            }
                        }
                        if (n.type == WidgetType.BACKGROUND) {
                            Num("描边宽度", n.borderWidth, Modifier.fillMaxWidth()) { v ->
                                s.edit { it.copy(borderWidth = v.coerceIn(0f, 64f)) }
                            }
                            if (n.borderWidth > 0) {
                                PaintField("夜间描边", n.borderColorDark) { v -> s.edit { it.copy(borderColorDark = v) } }
                                PaintField("日间描边", n.borderColorLight) { v -> s.edit { it.copy(borderColorLight = v) } }
                                Num("描边不透明度", n.borderOpacity, Modifier.fillMaxWidth()) { v ->
                                    s.edit { it.copy(borderOpacity = v.toInt().coerceIn(0, 100)) }
                                }
                            }
                        }
                    }
                    if (n.component == ClusterComponent.CAR) CarSkinProperties(s, n)
                    val example = when (n.component) {
                        ClusterComponent.CRUISE, ClusterComponent.NAV_LEFT_WING -> "巡航与车速"
                        ClusterComponent.DRIVER_ASSIST, ClusterComponent.ASSIST_ROAD,
                        ClusterComponent.NAVIGATION, ClusterComponent.NAV_LANES,
                        ClusterComponent.FRONT_TARGET, ClusterComponent.LANE_CHANGE -> "智驾、前方目标与变道"
                        ClusterComponent.TAKEOVER, ClusterComponent.REAR_WARNING,
                        ClusterComponent.LANE_DEPARTURE -> "接管与预警"
                        ClusterComponent.ROAD_MESSAGES -> "充电、告警与记忆领航"
                        ClusterComponent.SAFETY_BAR, ClusterComponent.NAV_TOP_BAR -> "指示灯与告警"
                        ClusterComponent.NAV_RIGHT_WING -> "动力与电量"
                        ClusterComponent.ALERTS, ClusterComponent.TIRE_STATUS -> "告警"
                        ClusterComponent.CHARGING -> "充电"
                        ClusterComponent.CAR -> "车型、车门和车灯"
                        else -> null
                    }
                    if (example != null) {
                        Action("模拟车况 · $example", modifier = Modifier.fillMaxWidth()) {
                            s.popup = "simulate"
                        }
                    }
                    if (n.component == ClusterComponent.INDICATOR) {
                        Pick("原厂指示灯", n.lampKey, Hub.platform.profile.lamps + ("hv" to "HV 高压上电")) { v ->
                            s.edit { it.copy(lampKey = v) }
                        }
                        Text("按实车状态选择图标和闪烁频率", color = BizColors.TextSecondary)
                    }
                    if (n.type == WidgetType.LAMP) {
                        Pick(
                            "指示灯",
                            n.lampKey,
                            mapOf("ALL_STRIP" to "灯带") + Hub.platform.profile.lamps,
                        ) { v ->
                            s.edit { it.copy(lampKey = v) }
                        }
                        Num("闪烁间隔 ms", n.blinkMs, Modifier.fillMaxWidth()) { v ->
                            s.edit { it.copy(blinkMs = v.toInt().coerceAtLeast(0)) }
                        }
                    }
                    if (
                        n.type in
                            listOf(WidgetType.IMAGE, WidgetType.LAMP, WidgetType.BACKGROUND) &&
                            !n.isShapeNode && n.visual != "native.car.shadow" && n.lampKey != "ALL_STRIP" && n.wallpaper == null
                    ) {
                        for ((label, path) in listOf("夜间图" to n.assetDark, "日间图" to n.assetLight)) {
                            val dark = label == "夜间图"
                            Action(
                                "$label  ·  " + path.substringAfterLast('/').ifBlank { "选择素材" },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                s.popup = if (dark) "dark" else "light"
                            }
                            if (path.isNotBlank())
                                Action("清除$label") {
                                    s.edit {
                                        if (dark) it.copy(assetDark = "")
                                        else it.copy(assetLight = "")
                                    }
                                }
                        }
                        Pick(
                            "图片适配",
                            n.imageFit,
                            mapOf("stretch" to "拉伸", "fit" to "等比适应", "crop" to "裁切填满"),
                        ) { v ->
                            s.edit { it.copy(imageFit = v) }
                        }
                        if (n.type == WidgetType.IMAGE && n.lampKey != "")
                            Pick(
                                "原图灯光联动",
                                n.lampKey,
                                mapOf("" to "关闭") + Hub.platform.profile.lamps,
                            ) { v ->
                                s.edit { it.copy(lampKey = v) }
                            }
                    }
                    val meter = n.type in listOf(WidgetType.ARC_GAUGE, WidgetType.PROGRESS_BAR) ||
                        n.component?.isMeter == true
                    if (meter) MeterProperties(s, n)
                    val tintable = meter || n.component in listOf(ClusterComponent.POWER_RAIL,
                        ClusterComponent.TRIP, ClusterComponent.MUSIC, ClusterComponent.TRACK,
                        ClusterComponent.MUSIC_PROGRESS)
                    if (tintable || n.type == WidgetType.TEXT) {
                        Toggle("配色跟随驾驶模式", n.modeTint) { v -> s.edit { it.copy(modeTint = v) } }
                    }
                    if (n.type == WidgetType.VIDEO_SLOT)
                        Field("槽名", n.slotName, Modifier.fillMaxWidth()) { v ->
                            s.edit { it.copy(slotName = v) }
                        }
                    if (
                        n.type in
                            listOf(
                                WidgetType.VIDEO_SLOT,
                                WidgetType.PAGE_CARD,
                                WidgetType.PROGRESS_BAR,
                            )
                    )
                        Num("圆角", n.cornerRadius, Modifier.fillMaxWidth()) { v ->
                            s.edit { it.copy(cornerRadius = v.coerceAtLeast(0f)) }
                        }
                    if (
                        tintable || n.modeTint ||
                            n.binding in listOf("gear", "gear_strip", "powertrain_mode")
                    )
                        PaintField("强调色", n.accentColor) { v ->
                            s.edit { it.copy(accentColor = v) }
                        }
                    else if (!n.isShapeNode && n.visual != "native.car.shadow" && n.type in listOf(WidgetType.TEXT, WidgetType.BACKGROUND) && n.wallpaper == null) {
                        PaintField("夜间色", n.colorDark) { v -> s.edit { it.copy(colorDark = v) } }
                        PaintField("日间色", n.colorLight) { v -> s.edit { it.copy(colorLight = v) } }
                    }
                    Title("显示条件")
                    Toggle("显示节点", n.visible) { v -> s.edit { it.copy(visible = v) } }
                    Toggle("在普通视频上方显示", n.topSafety) { v -> s.edit { it.copy(topSafety = v) } }
                    if (n.component == ClusterComponent.NAV_LEFT_WING && !n.topSafety) {
                        Text("应用主题时，至少要有一处常显车速在视频上方。", color = BizColors.TextSecondary)
                    }
                    Conditions(s, n)
                }
            }
    }
}
