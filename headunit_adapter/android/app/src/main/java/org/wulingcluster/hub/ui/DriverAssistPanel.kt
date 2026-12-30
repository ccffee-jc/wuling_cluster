package org.wulingcluster.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.wulingcluster.protocol.ClusterLinkSnapshot
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.F510sSafetyOverlayRenderer as Lamps
import org.wulingcluster.theme.InstrumentSignals
import org.wulingcluster.theme.NavCarSignals

/** 与顶栏共用颜色判定，深色卡片上的文字采用同色系的亮色。 */
internal fun lampTint(key: String, vehicle: StandardVehicleState): Color =
    when (Lamps.resolveSemanticColor(key, vehicle)) {
        Lamps.COLOR_M_RED -> Color(0xFFFF908A)
        Lamps.COLOR_SEMANTIC_AMBER -> Color(0xFFFFCA72)
        Lamps.COLOR_M_BLUE -> Color(0xFF8ABDFF)
        Lamps.COLOR_SEMANTIC_GRAY -> BizColors.TextSecondary
        Lamps.COLOR_SEMANTIC_GREEN -> Color(0xFF73E4AF)
        else -> BizColors.TextPrimary
    }

@Composable
internal fun IndicatorPill(label: String, tint: Color?) {
    if (tint == null) BizPill(label)
    else BizPill(label, fg = tint, bg = tint.copy(alpha = .10f), border = tint.copy(alpha = .55f))
}

@Composable
private fun ReadoutGrid(rows: List<Pair<String, String>>, feature: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = when {
            maxWidth >= 460.dp -> 4
            maxWidth >= 218.dp -> 2
            else -> 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { (key, value) ->
                        val style = if (feature) Modifier.background(BizColors.CardSub, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 9.dp) else Modifier
                        Column(Modifier.weight(1f).then(style), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(key, color = BizColors.TextSecondary, fontSize = 13.sp)
                            val tint = when {
                                value == "—" -> BizColors.TextSecondary
                                key == "READY" && value == "已点亮" -> BizColors.Accent
                                value.startsWith("红") || value == "检查雷达 #35" -> Color(0xFFFF908A)
                                value.startsWith("黄") -> Color(0xFFFFCA72)
                                value.startsWith("绿") -> Color(0xFF73E4AF)
                                else -> BizColors.TextPrimary
                            }
                            Text(
                                value, color = tint,
                                fontSize = if (feature) 17.sp else 15.sp,
                                fontWeight = if (feature) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                    repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PopupRow(label: String, id: Int, message: String?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, color = BizColors.TextSecondary, fontSize = 14.sp)
        Text(popupLabel(id, message), modifier = Modifier.weight(1f),
            color = if (id == 0) BizColors.TextSecondary else BizColors.TextPrimary,
            fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 21.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DriverAssistPanel(vehicle: StandardVehicleState, link: ClusterLinkSnapshot) {
    val fresh = link.matches(vehicle)
    val a = vehicle.driverAssist.takeIf { fresh }
    val status = when {
        !fresh -> "等待实时车况"
        a == null -> "${vehicle.modelId} · 未匹配"
        else -> "${vehicle.modelId} · 实时"
    }
    BizCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("定速巡航与仪表状态", modifier = Modifier.weight(1f), color = BizColors.TextPrimary,
                    fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                IndicatorPill(status, if (a != null) BizColors.Accent else null)
            }
            val ready = if (fresh) vehicle.hasLamp("hv_ready") else null
            val readings = remember(a, ready) {
                listOf(
                    "READY" to when (ready) {
                        true -> "已点亮"
                        false -> "未亮"
                        null -> "—"
                    },
                    "巡航工作灯" to (a?.indicatorLabel() ?: "—"),
                    "设定速度" to (a?.speedLabel() ?: "—"),
                    "跟车间距" to (a?.gapLabel() ?: "—"),
                )
            }
            ReadoutGrid(readings, feature = true)
            if (a != null) {
                val speedRing = a.setSpeedStyle.lampCode("无", "蓝色", "灰色", "深蓝色")
                Text("速度环 $speedRing    ACC 码 ${a.accState}    Lv01 ${if (a.level1Speed) 1 else 0}    速度原值 ${a.rawSetSpeed}",
                    color = BizColors.TextSecondary, fontSize = 13.sp)
            }
            if (fresh) {
                Text("仪表 ${vehicle.dispMode.displayModeName()} (${vehicle.dispMode})    显示许可 ${if (vehicle.allowDisp) "开" else "关"}    投屏会话 ${if (link.sessionReady) "已建立" else "未建立"}",
                    color = BizColors.TextSecondary, fontSize = 13.sp)
                PopupRow("车辆提示", vehicle.faultPopupId, vehicle.faultPopupText)
                PopupRow("驾驶辅助", vehicle.adasPopupId, vehicle.adasPopupText)
            } else {
                Text("收到仪表报文后显示巡航、驾驶辅助和车辆提示。", color = BizColors.TextSecondary, fontSize = 14.sp)
            }
        }
    }

    BizCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("驾驶辅助与告警", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            val details = remember(a, vehicle.lampWord1, vehicle.lampWord2, vehicle.modelId,
                vehicle.adasPopupId, vehicle.soundWord, vehicle.powertrainCode, vehicle.autoHighBeamMode) {
                if (a != null) a.assistReadings() + vehicle.instrumentReadings() else null
            }
            ReadoutGrid(details ?: emptyInstrumentReadings)
            Text("泊车雷达仅显示仪表提示，分区距离信号尚未确认。", color = BizColors.TextSecondary, fontSize = 13.sp)
            if (a != null) {
                val sound = vehicle.soundWord?.let { "     0x50  %08X".format(it) }.orEmpty()
                val labels = if (vehicle.modelId == "EQ100") "标准字 A  %08X     B  %08X" else "0x60  %08X     0x64  %08X"
                Text(labels.format(a.word60, a.word64) + sound,
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = BizColors.TextSecondary)
            }
        }
    }

    BizCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("车模门灯信号", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            val body = if (fresh) NavCarSignals.visibleWord(vehicle.modelId, vehicle.carBodyWord) else 0
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentSignals.bodyBitsFor(vehicle.modelId).forEach { (bit, name) ->
                    val on = body and (1 shl bit) != 0
                    IndicatorPill(name, when {
                        !on -> null
                        bit <= 5 || bit == 13 -> Color(0xFFFF908A)
                        bit == 6 -> Color(0xFF73E4AF)
                        bit == 7 -> Color(0xFF8ABDFF)
                        bit == 8 || bit == 9 || bit == 12 -> Color(0xFFFFCA72)
                        else -> BizColors.Accent
                    })
                }
            }
        }
    }
}
