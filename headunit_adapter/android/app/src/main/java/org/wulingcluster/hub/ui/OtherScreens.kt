package org.wulingcluster.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import org.wulingcluster.hub.ClusterHubRuntime
import org.wulingcluster.hub.ProjectionPreferences
import org.wulingcluster.hub.timingDetails
import org.wulingcluster.protocol.ClusterLinkSnapshot
import org.wulingcluster.protocol.TargetRegistry
import org.wulingcluster.protocol.Xg10Protocol
import org.wulingcluster.renderer.ClusterCompositorEngine
import org.wulingcluster.renderer.JpegBudgetController
import org.wulingcluster.sdk.AverageConsumption
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.sdk.VideoChannel
import org.wulingcluster.theme.InstrumentSignals
import org.wulingcluster.theme.RuntimeSignals

@Composable
fun VideoLayersScreen() {
    val layers by ClusterHubRuntime.videoLayers.collectWhileStarted()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BizCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("对外开放视频输入协议（多图层实时合成）", color = BizColors.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Android 应用绑定 org.wulingcluster.action.VIDEO_SERVICE 后，通过 AIDL 申请 Surface。默认使用普通视频，申请顶层视频时调用 openVideoLayerInChannel 并指定 CHANNEL_TOP。同一通道内按 zIndex 排序。\n" +
                        "跨语言应用可连接 TCP 10020 端口，发送含 JSON 元数据和 JPEG 的 WCV1 帧。TCP 仅支持普通视频。",
                    color = BizColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            }
        }

        BizCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("当前已注册外部视频层 (${layers.size})", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (layers.isEmpty()) {
                    Text("当前无外部视频层接入。可启动配套的 Demo 第三方应用（org.wulingcluster.demo）测试 AIDL Surface 实时合成。", color = BizColors.TextSecondary, fontSize = 13.sp)
                } else {
                    layers.forEach { (sp, channel) ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(BizColors.CardSub)
                                .border(1.dp, BizColors.Border, RoundedCornerShape(12.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column {
                                    Text("${sp.title.ifBlank { sp.layerId }} (${sp.layerId})", color = BizColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text("来源: ${sp.clientPackage} · 槽位: ${sp.slotName.ifBlank { "自定义坐标" }}", color = BizColors.TextSecondary, fontSize = 12.sp)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BizOutlineButton(
                                        text = if (sp.visible) "隐藏" else "显示",
                                        active = sp.visible,
                                        onClick = { ClusterHubRuntime.updateExternalLayer(sp.copy(visible = !sp.visible)) },
                                    )
                                    BizPrimaryButton(
                                        text = "断开图层",
                                        containerColor = BizColors.Danger,
                                        onClick = { ClusterHubRuntime.closeExternalLayer(sp.layerId) },
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                BizPill(if (channel == VideoChannel.TOP) "顶层视频" else "普通视频")
                                BizPill("坐标 (${sp.x}, ${sp.y})")
                                BizPill("尺寸 ${sp.width} × ${sp.height}")
                                BizPill("层级 Z=${sp.zIndex}")
                                BizPill("透明度 ${(sp.alpha * 100).toInt()}%")
                                BizPill("圆角 ${sp.cornerRadius.toInt()}px")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DataBusScreen() {
    val vehicle by ClusterHubRuntime.vehicle.collectWhileStarted()
    val link by ClusterHubRuntime.link.collectWhileStarted(::sameVehicleLink)
    val fresh = link.matches(vehicle)
    val subscribers by ClusterHubRuntime.subscriberNames.collectWhileStarted()
    val wsCount by ClusterHubRuntime.wsClientCount.collectWhileStarted()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (fresh && (vehicle.modelId == "EQ100" || vehicle.modelId == "F410S")) {
            Text("部分数据依车型配置提供，缺少读数时显示横杠。安全告警请以原车仪表为准。", color = BizColors.Warn, fontSize = 14.sp)
        }
        SignalBrowser()
        if (fresh && vehicle.hasHybridData) {
            HybridEnergyPanel(vehicle)
        }
        DriverAssistPanel(vehicle, link)
        val lamps = Xg10Protocol.lampsFor(vehicle.modelId)
        BizCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${lamps.size} 项指示灯与异常告警实时映射", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (!fresh) "等待车况" else "W1=0x${vehicle.lampWord1.toString(16).uppercase()}  W2=0x${vehicle.lampWord2.toString(16).uppercase()}",
                        color = BizColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    lamps.forEach { lamp ->
                        val on = fresh && vehicle.hasLamp(lamp.key)
                        IndicatorPill(lamp.label, if (on) BizColors.lampTint(lamp.key, vehicle) else null)
                    }
                }
            }
        }

        if (fresh) {
            BizCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("实时车况", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    KeyVal("车速 / 挡位 / 模式", "${vehicle.speedKmh} km/h · ${vehicle.gear} · ${vehicle.driveModeReading()}")
                    KeyVal("实时功率 / SOC", "${vehicle.powerKw} kW (${vehicle.powerPct}%) · ${vehicle.soc}%")
                    if (AverageConsumption.supports(vehicle.modelId)) {
                        KeyVal("近 50 km 平均电耗", vehicle.last50KmElectricKwhPer100Km?.let { "$it kWh/100 km" } ?: "—")
                    }
                    when (vehicle.modelId) {
                        "EQ100" -> {
                            KeyVal("电机转速", vehicle.motorSpeedRpm?.let { "$it rpm" } ?: "—")
                            KeyVal("动力电池电压", vehicle.batteryVoltageV?.let { "$it V" } ?: "—")
                            KeyVal("动力电池电流", vehicle.batteryCurrentA?.let { "$it A" } ?: "—")
                            KeyVal("独立限速显示", vehicle.separateSpeedLimitKmh?.let { "$it km/h" } ?: "—")
                        }
                        "F410S" -> {
                            if (vehicle.driverAssist?.chargingPage == 3) {
                                KeyVal("充电功率", vehicle.chargingPowerKw?.let { "$it kW" } ?: "—")
                                KeyVal("预计充满还需", vehicle.chargeMinutesRemaining?.let {
                                    if (it < 60) "$it 分钟" else "${it / 60} 小时 ${it % 60} 分钟"
                                } ?: "—")
                            }
                        }
                    }
                    KeyVal("纯电 / 燃油续航", "${vehicle.evRangeKm} km / " + if (vehicle.powertrain == "PHEV") "${vehicle.fuelRangeKm} km" else "—")
                    if (vehicle.powertrain == "PHEV") KeyVal("燃油量原值", vehicle.fuelBars.toString())
                    if (vehicle.powertrain == "PHEV") {
                        KeyVal("ODO / Trip / HEV", "${vehicle.odoKm} / ${"%.1f".format(vehicle.tripKm)} / ${vehicle.hevOdoKm} km")
                    } else {
                        KeyVal("ODO / Trip", "${vehicle.odoKm} / ${"%.1f".format(vehicle.tripKm)} km")
                    }
                    KeyVal("四轮胎压 (kPa)", (0..3).joinToString(" / ") { vehicle.tirePressureKpa(it)?.toString() ?: "—" })
                    KeyVal("四轮轮询胎温 (°C)", (0..3).joinToString(" / ") { vehicle.tireTemperatureC(it)?.toString() ?: "—" })
                    KeyVal("四轮告警码（左前 / 右前 / 左后 / 右后）", vehicle.tireAlert.joinToString(" / "))
                }
            }
            // 诊断字按仪表秒采样，避免帧号、功率原值让整组十六进制文本每帧格式化。
            InstrumentDiagnostics(remember(vehicle.modelId, vehicle.swVersion, vehicle.uptimeMs / 1000L) { vehicle })
        }

        BizCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("开放数据通道状态（只读）", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                KeyVal("AIDL 服务 Action", "org.wulingcluster.action.DATA_SERVICE")
                KeyVal("本地 WebSocket JSON", "ws://127.0.0.1:10021/telemetry ($wsCount 在线)")
                KeyVal("HTTP 快照接口", "http://127.0.0.1:10021/state")
                KeyVal("AIDL 活跃订阅者", "${subscribers.size} 个")
                if (subscribers.isNotEmpty()) {
                    subscribers.forEach { BizPill(it, fg = BizColors.Ok, bg = BizColors.OkSoft, border = BizColors.Ok) }
                }
            }
        }
    }
}

@Composable
private fun HybridEnergyPanel(vehicle: StandardVehicleState) {
    fun fuel(value: Double?) = if (value == null) "—" else "$value L/100 km"
    BizCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("混动能量流", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            KeyVal("原厂工况（EngyFlw）", vehicle.energyFlowCode?.toString() ?: "—")
            KeyVal("能量流图中的发动机", InstrumentSignals.text("energy_flow_engine", vehicle) ?: "—")
            KeyVal("瞬时油耗", vehicle.instantFuelLPer100Km?.let { fuel(it) } ?: "暂无独立读数")
            KeyVal("近 50 km 平均油耗", fuel(vehicle.last50KmFuelLPer100Km))
            KeyVal("综合油耗", fuel(vehicle.combinedFuelLPer100Km))
            if (vehicle.modelId == "F510C") KeyVal("累计平均油耗", fuel(vehicle.cumulativeFuelLPer100Km))
        }
    }
}

@Composable
private fun InstrumentDiagnostics(sample: StandardVehicleState) {
    fun signal(key: String) = InstrumentSignals.text(key, sample) ?: "—"
    BizCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val eq100 = sample.modelId == "EQ100"
            Text(if (eq100) "云朵仪表数据" else "仪表原始数据", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("每秒采样一次。声音请求不代表实际发声。" +
                if (eq100) "灯光、车模和驾驶辅助已转换为通用位序。" else "",
                color = BizColors.TextSecondary, fontSize = 12.sp)
            KeyVal("车型 / 分辨率", "${sample.modelId} · ${sample.screenWidth} × ${sample.screenHeight}")
            KeyVal(if (eq100) "仪表标识 / MCU 版本" else "软件 / MCU 版本", "${signal("sw_version")} / ${signal("mcu_version")}")
            KeyVal("仪表月日 / 时分秒", "${signal("instrument_date")} / ${signal("instrument_clock")}")
            KeyVal("运行毫秒 / 变化计数 / 帧标志", "${sample.uptimeMs} / ${signal("frame_sequence")} / ${signal("frame_flags")}")
            KeyVal("平均油耗 / 平均电耗 / 功率原值", "${signal("avg_fuel_raw")} / ${signal("avg_electric_raw")} / ${signal("power_raw")}")
            KeyVal("投屏许可 / 显示模式码 / 动画完成", "${signal("allow_disp")} / ${sample.dispMode} / ${signal("anim_done")}")
            KeyVal("当前页 / 翻页字页号 / 翻页提示位", "${sample.curPage} / ${signal("page_status_number")} / ${signal("rolling_switch")}")
            KeyVal("翻页状态字 / 车模门灯字", "${signal("page_status_word")} / 0x${sample.carBodyWord.toString(16).uppercase().padStart(4, '0')}")
            if (eq100) {
                KeyVal("声音请求 0x48 / 0x4C / 0x50",
                    "${signal("sound_word")} / ${signal("sound_word_high")} / ${signal("sound_word_extra")}")
            } else {
                KeyVal("声音请求 0x50 / 0x54", "${signal("sound_word")} / ${signal("sound_word_high")}")
            }
            sample.parkingRadar?.let { radar ->
                KeyVal("雷达前 / 后距离原值", "${radar.rawFrontCm} / ${radar.rawRearCm}")
                KeyVal("雷达 1 到 12 区原码", (0..11).joinToString(" ") { radar.rawZone(it).toString() })
            }
            KeyVal(if (eq100) "驾驶辅助标准字 A / B" else "驾驶辅助 0x60 / 0x64", "${signal("adas_word_60")} / ${signal("adas_word_64")}")
            KeyVal("前方目标类型 / 颜色码", "${signal("target_type")} / ${signal("target_color")}")
            KeyVal("车辆 / 驾驶辅助提示编号", "${sample.faultPopupId} / ${sample.adasPopupId}")
            KeyVal("故障告警灯位图（非 DTC）", RuntimeSignals.faultCodes(sample))
        }
    }
}

// Socket writes update link counters on every frame. Recompose only the reader of
// a changed field, leaving the controls and the log list independent of that clock.
internal fun sameVehicleLink(a: ClusterLinkSnapshot, b: ClusterLinkSnapshot) =
    a.vehicleFresh == b.vehicleFresh && a.deviceInfo.modelId == b.deviceInfo.modelId &&
        a.sessionReady == b.sessionReady

internal fun sameConnectionSettings(a: ClusterLinkSnapshot, b: ClusterLinkSnapshot) =
    a.vehicleFresh == b.vehicleFresh && a.deviceInfo == b.deviceInfo &&
        a.port10010Connected == b.port10010Connected && a.port10011Connected == b.port10011Connected &&
        a.remote10010 == b.remote10010 && a.remote10011 == b.remote10011 &&
        a.h264Capable == b.h264Capable && a.h264Loaded == b.h264Loaded &&
        a.activeCodec == b.activeCodec

internal fun sameRenderLink(a: ClusterLinkSnapshot, b: ClusterLinkSnapshot) =
    a.decodedFps == b.decodedFps && a.restartSupport == b.restartSupport &&
        a.activeCodec == b.activeCodec && a.h264Loaded == b.h264Loaded

@Composable
private fun InstrumentCounters() {
    val link by ClusterHubRuntime.link.collectWhileStarted { a, b ->
        a.clusterDecodedFrames == b.clusterDecodedFrames && a.clusterErrFrames == b.clusterErrFrames
    }
    KeyVal("累计解码 / 错误帧", "${link.clusterDecodedFrames} / ${link.clusterErrFrames}")
}

@Composable
private fun InstrumentUsbDiagnostics() {
    val usb by ClusterHubRuntime.usbLink.collectWhileStarted()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("仪表 USB 协商速率", color = BizColors.TextSecondary, fontSize = 15.sp)
            Text(
                usb.summary,
                color = if (usb.slow) BizColors.Warn else BizColors.TextPrimary,
                fontWeight = if (usb.slow) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 15.sp,
            )
        }
        if (usb.detail.isNotBlank()) {
            Text(
                usb.detail,
                color = if (usb.slow) BizColors.Warn else BizColors.TextSecondary,
                fontSize = 12.sp, lineHeight = 17.sp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen() {
    val link by ClusterHubRuntime.link.collectWhileStarted(::sameConnectionSettings)
    val logs by ClusterHubRuntime.logs.collectWhileStarted()
    val whitelist by ClusterHubRuntime.whitelistEnabled.collectWhileStarted()
    val targetSelection by ClusterHubRuntime.targetSelection.collectWhileStarted()
    val auto = ClusterCompositorEngine.AUTO_JPEG_QUALITY
    var quality by remember { mutableIntStateOf(ClusterHubRuntime.compositor.jpegQuality) }
    var fullRange by remember { mutableStateOf(ClusterHubRuntime.compositor.fullRangeJpeg) }
    var manualQuality by remember {
        mutableIntStateOf(if (quality == auto) ClusterHubRuntime.lastManualJpegQuality else quality)
    }
    var targetFps by remember { mutableIntStateOf(ClusterHubRuntime.compositor.targetFps) }
    val fixedDrawFps by ClusterHubRuntime.fixedDrawFps.collectWhileStarted()
    val h264Enabled by ClusterHubRuntime.h264OverlayEnabled.collectWhileStarted()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 在低分辨率横屏上，设置和采样区都可以独立滚动。
        Row(
            modifier = Modifier.fillMaxWidth().weight(2f, fill = false).verticalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BizCard(modifier = Modifier.weight(1f)) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("车型识别与连接诊断", Modifier.weight(1f), color = BizColors.TextPrimary,
                            fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        BootDiagnosticsPanel()
                    }
                    val current = link.deviceInfo.takeIf { link.vehicleFresh }
                    KeyVal("当前车型", current?.displayName ?: "等待仪表车况")
                    KeyVal("识别方式", current?.detectedBy ?: "—")
                    KeyVal(if (current?.modelId == "EQ100") "仪表标识" else "仪表软件号", current?.swVersion?.takeIf { it.isNotBlank() } ?: "—")
                    KeyVal("10010 端口", if (link.port10010Connected) "已连 (${link.remote10010})" else "监听等待中")
                    KeyVal("10011 端口", if (link.port10011Connected) "已连 (${link.remote10011})" else "监听等待中")
                    InstrumentUsbDiagnostics()
                    InstrumentCounters()
                    Spacer(Modifier.height(4.dp))
                    Text("多固件车型档案（一个 App 适配多个仪表固件）", color = BizColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BizOutlineButton(
                            text = "自动识别",
                            active = targetSelection == TargetRegistry.AUTO,
                            onClick = { ClusterHubRuntime.setTargetSelection(TargetRegistry.AUTO) },
                        )
                        TargetRegistry.entries.forEach { t ->
                            BizOutlineButton(
                                text = t.id,
                                active = targetSelection == t.id,
                                onClick = { ClusterHubRuntime.setTargetSelection(t.id) },
                            )
                        }
                    }
                    val activeTarget = TargetRegistry.byId(targetSelection)
                    Text(
                        activeTarget?.let { "${it.displayName} · ${it.notes} · caps ${it.capsHint}" }
                            ?: "优先按仪表软件号识别车型。云朵上报 Q10000600HA0140006 时可自动识别，缺少软件号时参考车机标识。仍显示未知仪表时，请核对车型后手选 EQ100。",
                        color = BizColors.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    val amapMode by ClusterHubRuntime.amapProtocolMode.collectWhileStarted()
                    Text("官方高德 AIDL 版本（标准广播自动识别）", color = BizColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        org.wulingcluster.hub.nav.AmapProtocolVersion.entries.forEach { v ->
                            BizOutlineButton(
                                text = v.label,
                                active = amapMode == v.id,
                                onClick = { ClusterHubRuntime.setAmapProtocolMode(v.id) },
                            )
                        }
                    }
                    val nav by ClusterHubRuntime.navSnapshot.collectWhileStarted { a, b ->
                        a.navChannelLabel == b.navChannelLabel
                    }
                    Text(
                        "${ClusterHubRuntime.amapVersionHint()} · ${nav.navChannelLabel}",
                        color = BizColors.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                }
            }

            BizCard(modifier = Modifier.weight(1f)) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("编码性能与访问安全", color = BizColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("绘制模式", color = BizColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (fps in listOf(0, 30, 60)) {
                            BizOutlineButton(
                                text = if (fps == 0) "自动" else "固定 $fps FPS",
                                active = fixedDrawFps == fps,
                                onClick = { ClusterHubRuntime.setDrawMode(fps) },
                            )
                        }
                    }
                    if (fixedDrawFps == 0) {
                        KeyVal("自动模式帧率上限", "$targetFps fps")
                        Slider(
                            value = targetFps.toFloat(),
                            onValueChange = {
                                targetFps = it.roundToInt()
                                ClusterHubRuntime.compositor.targetFps = targetFps
                            },
                            onValueChangeFinished = ClusterHubRuntime::saveEncodingPreferences,
                            valueRange = ProjectionPreferences.MIN_TARGET_FPS.toFloat()..ClusterCompositorEngine.MAX_DYNAMIC_FPS.toFloat(),
                            colors = SliderDefaults.colors(thumbColor = BizColors.Accent, activeTrackColor = BizColors.Accent),
                        )
                    } else {
                        Text(
                            "适用于所有全屏投屏主题。默认固定 30 FPS，静止画面按需刷新。发送拥堵时保留最新待发画面，过热时仍会降载。仪表实际帧率请看“仪表解码”。",
                            color = BizColors.TextSecondary, fontSize = 12.sp, lineHeight = 17.sp,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (quality == auto) "灯区优先 Q100 · 其余自动"
                            else "灯区优先 Q100 · 其余上限 Q$quality",
                            color = BizColors.TextPrimary, fontSize = 13.sp,
                        )
                        BizOutlineButton(
                            text = if (quality == auto) "手动调节" else "恢复自动",
                            onClick = {
                                quality = if (quality == auto) manualQuality else auto
                                ClusterHubRuntime.compositor.jpegQuality = quality
                                ClusterHubRuntime.saveEncodingPreferences()
                            },
                        )
                    }
                    if (quality != auto) {
                        Slider(
                            value = quality.toFloat(),
                            onValueChange = {
                                manualQuality = it.roundToInt()
                                quality = manualQuality
                                ClusterHubRuntime.compositor.jpegQuality = quality
                            },
                            onValueChangeFinished = ClusterHubRuntime::saveEncodingPreferences,
                            valueRange = ProjectionPreferences.MIN_MANUAL_QUALITY.toFloat()..JpegBudgetController.MAX_QUALITY.toFloat(),
                            colors = SliderDefaults.colors(thumbColor = BizColors.Accent, activeTrackColor = BizColors.Accent),
                        )
                    }
                    Text("全屏投屏色彩", color = BizColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (standard in listOf(true, false)) {
                            BizOutlineButton(
                                text = if (standard) "标准 JPEG" else "旧版兼容",
                                active = fullRange == standard,
                                onClick = {
                                    fullRange = standard
                                    ClusterHubRuntime.setFullRangeJpeg(standard)
                                },
                            )
                        }
                    }
                    Text(
                        "默认使用标准 JPEG。若仪表暗处看不清或亮处丢失细节，可切回旧版兼容。仅影响全屏投屏。",
                        color = BizColors.TextSecondary, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("H.264 硬解投屏（RAM 热加载）", color = BizColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Switch(checked = h264Enabled, onCheckedChange = { ClusterHubRuntime.setH264OverlayEnabled(it) })
                    }
                    val h264Status = when {
                        link.activeCodec == org.wulingcluster.protocol.VideoCodec.H264 ->
                            "当前状态：H.264 硬解运行中（已热加载到仪表 RAM）"
                        h264Enabled && link.h264Capable ->
                            "当前状态：已开启，等待投屏会话热加载（V1.19+ 仪表支持）"
                        h264Enabled && link.port10010Connected ->
                            "当前状态：当前仪表固件不支持 RAM 热加载，已自动回退 MJPEG"
                        link.h264Capable ->
                            "仪表支持 V1.19+ RAM 热加载，开启后按需加载 H.264 硬解，关闭即卸载并切回 MJPEG。"
                        else ->
                            "需仪表运行 V1.19+ 热加载固件，不支持时自动回退 MJPEG。"
                    }
                    Text(
                        h264Status,
                        color = if (link.activeCodec == org.wulingcluster.protocol.VideoCodec.H264) BizColors.Ok else BizColors.TextSecondary,
                        fontSize = 12.sp, lineHeight = 17.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("仅允许白名单 App 接入开放接口", color = BizColors.TextPrimary, fontSize = 13.sp)
                        Switch(checked = whitelist, onCheckedChange = { ClusterHubRuntime.setWhitelistEnabled(it) })
                    }
                }
            }
        }

        BizCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp).fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(BizColors.Bg)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item { RenderDiagnostics() }
                    item {
                        Text("协议与基座运行日志", color = BizColors.TextPrimary,
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                    items(logs.asReversed()) { item ->
                        val col = when (item.level) {
                            "ok" -> BizColors.Ok
                            "warn" -> BizColors.Warn
                            "error" -> BizColors.Danger
                            else -> BizColors.TextSecondary
                        }
                        Text(
                            text = "[${item.time}] ${item.message}",
                            color = col,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderDiagnostics() {
    val history by ClusterHubRuntime.renderStats.collectWhileStarted()
    val stats = history.lastOrNull() ?: return
    val link by ClusterHubRuntime.link.collectWhileStarted(::sameRenderLink)
    val d = stats.delivery
    fun latency(count: Long, p95: Long, p99: Long) = if (count == 0L) "—" else "$p95/$p99 ms"
    val ack = if (d.ackSamples == 0L) "—" else "${d.ackP95Ms} ms"
    val confirmed = stats.confirmation
    val confirming = confirmed.sampled || confirmed.paced
    val ackP75 = if (confirming && d.ackSamples > 0L && stats.ackP75Ms > 0L) "${stats.ackP75Ms} ms" else "—"
    fun Float.oneDecimal() = "%.1f".format(java.util.Locale.ROOT, this)
    val decoded = link.decodedFps?.let { "${it.oneDecimal()} fps" } ?: "—"
    val mode = if (stats.fixedDrawFps == 0) "自动" else "固定 ${stats.fixedDrawFps} FPS"
    val protection = if (stats.thermalLimited) "    系统高温保护" else ""
    Text(
        "绘制模式  $mode    绘制上限 ${stats.frameLimit} fps    传输 ${link.activeCodec.label}$protection\n" +
            "绘制 ${stats.drawFps.oneDecimal()} fps    编码 ${stats.encodeFps.oneDecimal()} fps    " +
            "发送 ${stats.sendFps.oneDecimal()} fps    仪表解码 $decoded    编码前合并 ${stats.drawDrops} 帧",
        color = if (stats.thermalLimited) BizColors.Warn else BizColors.TextPrimary,
        fontSize = 15.sp,
    )
    if (stats.wallpaperLimit >= 0) {
        val limit = if (stats.wallpaperLimit == 0) "静态封面" else "上限 ${stats.wallpaperLimit} fps"
        Text(
            "壁纸取帧  $limit    源视频解码 ${stats.videoDecodeFps.oneDecimal()} fps    " +
                "按目标跳过 ${stats.wallpaperVideo?.cadence ?: 0} 帧",
            color = BizColors.TextPrimary, fontSize = 14.sp,
        )
        stats.wallpaperVideo?.let { video ->
            Text(
                "其他未显示帧    过期 ${video.late}    " +
                    "新帧替换 ${video.replaced}    取消 ${video.cancelled}",
                color = BizColors.TextSecondary, fontSize = 14.sp,
            )
            val stages = video.timingDetails()
            if (stages.isNotEmpty()) {
                Text(
                    "每帧平均耗时（${video.path}）    $stages",
                    color = BizColors.TextSecondary, fontSize = 14.sp,
                )
            }
        }
    }
    val tier = when (stats.loadTier) { 0 -> "正常"; 1 -> "减载"; else -> "保留关键动态" }
    Text(
        "车况变化至写出  P95/P99（最近 128 次）  ·  $tier\n" +
            "转向 ${latency(d.turnSamples, d.turnP95Ms, d.turnP99Ms)}  覆盖 ${d.turnMissed} 次    " +
            "关键车况 ${latency(d.criticalSamples, d.criticalP95Ms, d.criticalP99Ms)}  覆盖 ${d.criticalMissed} 次\n" +
            "视频回执 P75（近 16 次）$ackP75    P95（近 128 次）$ack\n" +
            "发送失败 ${d.sendFailures} 次    输入最大间隔 ${d.inputGapPeakMs} ms",
        color = BizColors.TextPrimary, fontSize = 14.sp,
    )
    if (confirming || confirmed.timeouts > 0 || confirmed.rejects > 0) {
        val policy = when {
            confirmed.sampled -> "逐帧确认关闭 · 抽样回执"
            confirmed.paced -> "逐帧确认开启"
            else -> "确认暂停"
        }
        Text(
            "接收至仪表确认 P95/P99    转向 ${latency(confirmed.turnSamples, confirmed.turnP95Ms, confirmed.turnP99Ms)}    " +
                "关键车况 ${latency(confirmed.criticalSamples, confirmed.criticalP95Ms, confirmed.criticalP99Ms)}\n" +
                "$policy    待回执 ${confirmed.outstanding} 帧    " +
                "最久等待 ${confirmed.waitingMs} ms    上帧 ${confirmed.lastBytes} B    " +
                "超时 ${confirmed.timeouts} 次    拒绝 ${confirmed.rejects} 次\n" +
                "回执 ${stats.confirmedHz.oneDecimal()} Hz    调速档位 ${stats.pacingTier}    质量上限 ${stats.qualityLimit}\n" +
                "已发基础质量 ${stats.sentQuality.takeIf { it > 0 } ?: "—"}    " +
                    when {
                        stats.protectedBlocks > 0 -> "灯区 100（${stats.protectedBlocks} 块）"
                        stats.protectedBlocks < 0 -> "灯区随整帧降级"
                        else -> "灯区 —"
                    } + "    本秒编码 ${stats.encodes} 次",
            color = BizColors.TextPrimary, fontSize = 14.sp,
        )
    }
    val phase = when {
        stats.sentQuality <= 0 -> "—"
        stats.stillRefined -> "静止精修"
        else -> "常规帧"
    }
    Text(
        "编码路径 ${stats.backend}    画质阶段 $phase    " +
            "借用画面 ${stats.borrowedFrames} 帧    缓冲复制 ${stats.canvasCopies} 帧\n" +
            "复用 JPEG ${stats.reusedJpegs} 帧    本秒预编 ${stats.preEncodedFrames} 帧    覆写 ${stats.preEncodeOverwrites} 帧",
        color = BizColors.TextPrimary, fontSize = 14.sp,
    )
    Text(
        "采样 ${stats.windowMs} ms    合成处理 P95/最大 ${stats.frameP95Ms}/${stats.framePeakMs} ms    " +
            "预览峰值 ${stats.previewPeakMs} ms    Java 堆 ${stats.heapMiB} MiB\n" +
            "导航排队/超期峰值 ${stats.navWaitMs}/${stats.navOverdueMs} ms    合并 ${stats.coalesced} 次\n" +
            "队列峰值 ${stats.navPeakQueued} 条    队首已等 ${stats.navOldestMs} ms    " +
            "重编/失败 ${stats.retries}/${stats.encodeFailures}    替换或丢弃 ${stats.replaced} 帧",
        color = BizColors.TextSecondary, fontSize = 14.sp,
    )
    val encoder = if (remember { org.wulingcluster.renderer.NativeYuvConverter.jpegMode() == 3 })
        link.restartSupport.label else "常规编码"
    Text(
        "分段 JPEG · $encoder    最近一秒局部绘制 ${stats.partialFrames} 帧    " +
            "分段编码 ${stats.restartFrames} 帧    复用缓存 ${stats.patchFrames} 帧    " +
            "重编 ${stats.encodedStrips}/${stats.candidateStrips} 段    跳过重复 ${stats.skippedFrames} 帧",
        color = BizColors.TextSecondary, fontSize = 14.sp,
    )
    val peak = history.maxOf { it.cpuPercent }
    val maxWrite = history.maxOf { it.longestWriteMs }
    Text(
        "进程 CPU ${stats.cpuPercent.oneDecimal()}%（单核计，近 60 秒峰值 ${peak.oneDecimal()}%）    " +
            "车况 ${stats.vehicleHz.oneDecimal()} Hz    预览 ${stats.previewFps.oneDecimal()} fps    " +
            "保活 ${stats.pingCount} 次    GC ${stats.gcCount} 次",
        color = BizColors.TextPrimary, fontSize = 15.sp,
    )
    Text(
        "帧均耗时（ms）    绘制 ${stats.drawMs.oneDecimal()}    转换 ${stats.convertMs.oneDecimal()}    " +
            "编码 ${stats.encodeMs.oneDecimal()}    发送 ${stats.writeMs.oneDecimal()}（P95 ${stats.writeP95Ms}，近 60 秒最长 ${maxWrite.oneDecimal()}）",
        color = BizColors.TextSecondary, fontSize = 14.sp,
    )
}
