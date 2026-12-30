package org.wulingcluster.hub.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.wulingcluster.theme.ClusterComponent
import org.wulingcluster.theme.ComponentGroup
import org.wulingcluster.theme.WidgetType

private data class ComponentChoice(
    val label: String,
    val type: WidgetType?,
    val kind: ClusterComponent? = null,
) {
    val group = kind?.group?.label ?: "基础"
    private val aliases = when (kind) {
        ClusterComponent.ALERTS -> "故障弹窗 告警 ADAS"
        ClusterComponent.DRIVER_ASSIST -> "智驾 ADAS 车道 前车 跟车"
        ClusterComponent.NAV_BACKDROP -> "官方导航 底图 分割线 壁纸 MP4 视频 背景"
        ClusterComponent.NAV_LEFT_WING -> "官方导航 左侧 时速 车速数字 定速 ACC 双向功率条 回收"
        ClusterComponent.NAV_RIGHT_WING -> "官方导航 右侧 油量 燃油 电量 SOC 纯电 综合续航"
        ClusterComponent.NAV_ODO -> "官方导航 ODO TRIP 里程表 小计里程"
        ClusterComponent.NAV_BAY -> "官方导航 翻页 分页 副屏 歌词 胎压 音乐 行程"
        ClusterComponent.NAV_TOP_BAR -> "官方导航 原车 45灯 灯带 指示灯 状态栏"
        ClusterComponent.SAFETY_TOP_BAR_CUSTOM -> "三态安全顶栏改 官方导航 原车 45灯 灯带 挡位 驾驶模式 日期"
        ClusterComponent.NAV_BAY_FIVE_LINE -> "官方智能副舱改五行 五行歌词 翻页 分页 副屏 胎压 音乐 行程"
        ClusterComponent.NAV_ODO_FOUR_ITEM -> "里程四项版 ODO TRIP 总里程 小计里程 电量 燃油 续航"
        ClusterComponent.NAVIGATION -> "高德 中央 路线 导航全景 车模 智驾 车道"
        ClusterComponent.NAV_LIGHT -> "高德 巡航 多方向 红绿灯 倒计时 红灯 绿灯 黄灯"
        ClusterComponent.NAV_EVENTS -> "电子眼 区间测速 违法抓拍 违章 安全设施"
        ClusterComponent.NAV_ROAD -> "高德 巡航 道路 路名"
        ClusterComponent.NAV_LANES -> "高德 车道 引导"
        ClusterComponent.NAV_SERVICE -> "收费站 服务区"
        ClusterComponent.ASSIST_ROAD -> "官方导航 智驾 ADAS ACC 车道 变道 前方目标 路面 记忆领航"
        ClusterComponent.FRONT_TARGET -> "智驾 ADAS 前车 非机动车 骑行者 自行车 行人 锥桶 小车 大车 货车 客车"
        ClusterComponent.ROAD_MESSAGES -> "智驾 ADAS 地面 告警 弹窗 故障 接管 记忆领航 充电中"
        ClusterComponent.TAKEOVER -> "智驾 ADAS 接管告警 方向盘图标"
        ClusterComponent.REAR_WARNING -> "智驾 ADAS 后车 后方碰撞 告警"
        ClusterComponent.LANE_DEPARTURE -> "智驾 ADAS 偏离预警"
        ClusterComponent.LANE_CHANGE -> "智驾 ADAS 换道 左变道 右变道"
        ClusterComponent.CAR -> "F510C F510S F410S 宝骏 云海 星光 自定义车模 车模换肤 车门 车灯 刹车 转向 远光 近光 雾灯"
        ClusterComponent.POWER_STATE -> "READY HV 经济+ 运动 模式"
        ClusterComponent.ENERGY -> "能源 SOC"
        ClusterComponent.CRUISE -> "定速 ACC"
        ClusterComponent.INDICATOR -> "READY HV 灯光"
        ClusterComponent.POWER_RAIL -> "能量回收"
        else -> if (type == WidgetType.BACKGROUND) "壁纸 背景 图片 视频 MP4 渐变 动态 裁剪 调色" else ""
    }

    fun matches(query: String) = query.isBlank() ||
        "$group $label $aliases".contains(query.trim(), ignoreCase = true)
}

@Composable
internal fun ComponentChooser(
    key: String, close: () -> Unit, onChoose: (WidgetType?, ClusterComponent?) -> Unit,
) {
    val choices = remember(key) {
        buildList {
            typeLabels.forEach { (type, label) -> add(ComponentChoice(label, type)) }
            if (key == "new") add(ComponentChoice("车速组预设", null))
            ClusterComponent.entries.forEach {
                add(ComponentChoice(it.label, WidgetType.INSTRUMENT, it))
            }
        }
    }
    var group by remember(key) { mutableStateOf("全部") }
    var query by remember(key) { mutableStateOf("") }
    val visible = choices.filter { (group == "全部" || group == it.group) && it.matches(query) }
    StudioDialog(if (key == "component") "更换绘制组件" else "新建节点 · 组件库", close) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), placeholder = { Text("搜索组件，例如巡航、车模、导航") },
            trailingIcon = { if (query.isNotEmpty()) CompactChip("清空") { query = "" } },
        )
        Bar {
            for (label in listOf("全部", "基础") + ComponentGroup.entries.map { it.label }) {
                CompactChip(label, selected = group == label) { group = label }
            }
        }
        if (visible.isEmpty()) {
            Text("当前分类没有匹配的组件", color = BizColors.TextSecondary)
        } else {
            key(group, query) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(232.dp), modifier = Modifier.heightIn(max = 368.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visible) { option ->
                        Action(option.label, modifier = Modifier.fillMaxWidth()) {
                            close()
                            onChoose(option.type, option.kind)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VehicleExamples(s: StudioState) {
    Bar {
        for (model in ComponentSamples.models) {
            CompactChip(model, selected = s.vehicleModel == model) {
                s.vehicleModel = model
                if (model != "F510S") {
                    if (s.driving == "P") s.driving = "N"
                    s.lamps = s.lamps - "hdc"
                }
            }
        }
    }
    if (s.vehicleModel == "F410S") {
        Text("宝骏云海使用通用矢量车模示意，支持 5 个门位和 8 个灯位联动。")
    }
    Bar {
        for ((mode, label) in mapOf("N" to "标准", "E" to "经济", "e" to "经济+", "S" to "运动", "P" to "个性化")) {
            if (mode != "P" || s.vehicleModel == "F510S") {
                CompactChip(label, selected = s.driving == mode) { s.driving = mode }
            }
        }
    }
    Bar {
        listOf("自选", "车辆巡航", "告警", "充电", "智驾", "接管与预警").forEachIndexed { i, label ->
            CompactChip(label, selected = s.scenario == i) { s.scenario = i }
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
