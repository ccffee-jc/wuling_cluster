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
import org.wulingcluster.sdk.ParkingRadar
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.F510sSafetyOverlayRenderer as Lamps
import org.wulingcluster.theme.InstrumentSignals
import org.wulingcluster.theme.NavCarSignals

/** 与顶栏共用信号语义，文字颜色按应用背景调整。 */
internal fun BizPalette.lampTint(key: String, vehicle: StandardVehicleState): Color =
    when (Lamps.resolveSemanticColor(key, vehicle)) {
        Lamps.COLOR_M_RED -> Danger
        Lamps.COLOR_SEMANTIC_AMBER -> Warn
        Lamps.COLOR_M_BLUE -> Info
        Lamps.COLOR_SEMANTIC_GRAY -> TextSecondary
        Lamps.COLOR_SEMANTIC_GREEN -> Ok
        else -> TextPrimary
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
                                value.startsWith("红") || value == "检查雷达 #35" -> BizColors.Danger
                                value.startsWith("黄") -> BizColors.Warn
                                value.startsWith("绿") -> BizColors.Ok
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
                vehicle.adasPopupId, vehicle.soundWord, vehicle.soundWordHigh, vehicle.soundWordExtra,
                vehicle.soundProcessingSkipped, vehicle.powertrainCode, vehicle.autoHighBeamMode) {
                if (a != null) InstrumentSignals.assistReadings(a, vehicle.modelId, vehicle.adasPopupId) + vehicle.instrumentReadings()
                else emptyInstrumentReadings(vehicle.modelId)
            }
            ReadoutGrid(details)
            if (!ParkingRadar.supports(vehicle.modelId)) {
                Text("泊车雷达仅显示仪表提示。", color = BizColors.TextSecondary, fontSize = 13.sp)
            }
            if (a != null) {
                val labels = if (vehicle.modelId == "EQ100") "标准字 A  %08X     B  %08X" else "0x60  %08X     0x64  %08X"
                Text(labels.format(a.word60, a.word64),
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = BizColors.TextSecondary)
            }
        }
    }

    if (ParkingRadar.supports(vehicle.modelId)) {
        ParkingRadarPanel(vehicle.parkingRadar.takeIf { fresh }, fresh)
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
                        bit <= 5 || bit == 13 -> BizColors.Danger
                        bit == 6 -> BizColors.Ok
                        bit == 7 -> BizColors.Info
                        bit == 8 || bit == 9 || bit == 12 -> BizColors.Warn
                        else -> BizColors.Accent
                    })
                }
            }
        }
    }
}

@Composable
private fun ParkingRadarPanel(radar: ParkingRadar?, fresh: Boolean) {
    val active = radar?.takeIf { it.pageRequested }
    BizCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("泊车雷达", modifier = Modifier.weight(1f), color = BizColors.TextPrimary,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                IndicatorPill(when {
                    !fresh -> "等待实时车况"
                    radar == null -> "无数据"
                    active == null -> "未请求显示"
                    else -> "${active.pageGear} 挡 · 已请求显示"
                }, if (active != null) BizColors.Accent else null)
            }
            RadarRow("前方", active?.frontCm, active, ParkingRadar.frontIndices)
            RadarRow("后方", active?.rearCm, active, ParkingRadar.rearIndices)
            Text("车头朝上，从左到右显示各区灯色。距离仅分前后，横杠表示无可用读数。",
                color = BizColors.TextSecondary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun RadarRow(label: String, cm: Int?, radar: ParkingRadar?, indices: List<Int>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = BizColors.TextPrimary, fontSize = 15.sp)
        Text(cm?.let { "$it cm" } ?: "—", color = BizColors.TextPrimary, fontWeight = FontWeight.SemiBold)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        for (index in indices) {
            val code = radar?.zone(index)
            val color = when (code) {
                1 -> BizColors.Ok
                2 -> BizColors.Warn
                3 -> BizColors.Danger
                else -> BizColors.TextSecondary
            }
            Box(Modifier.weight(1f).background(color.copy(alpha = .13f), RoundedCornerShape(6.dp))
                .padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
                Text(when (code) { 1 -> "绿"; 2 -> "黄"; 3 -> "红"; 0 -> "灭"; else -> "—" },
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = color)
            }
        }
    }
}
