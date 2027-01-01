package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.F510sSafetyOverlayRenderer as Bar
import org.wulingcluster.theme.L31AuroraWingPalette.Companion.withAlpha

/** 固定后轮锚点，不随开门或开灯跳动。两车型的原图均留出完整前照灯与底部阴影。 */
internal object InstrumentCarPose {
    val centerX = ClusterComponent.CAR.width / 2f
    const val ground = 252f
    const val bodyHeight = 114f
    const val bodyWidth = bodyHeight * NavCarPose.WIDTH / NavCarPose.HEIGHT
    const val roadOrigin = NavRoadGeometry.DEFAULT_TOP + 1f
}

/** All coordinates are in the component's design space. Live output never synthesizes active lamps. */
internal class InstrumentSafety {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val type = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val icons = DashboardIcons()
    private val targetPainter = NavTargetPainter()
    private val carStyle by lazy { F510sNavVisualStyle() }
    private val carAssets by lazy { F510sNavVectorAssets(carStyle) }
    private val energyFlow by lazy { HybridEnergyFlowArtwork() }
    private val navMap by lazy { NavMapOverlayArtwork() }
    private var navMapInitialized = false
    private val wheels = arrayOf("左前", "右前", "左后", "右后")
    private lateinit var p: M5Tokens

    fun clear() {
        if (navMapInitialized) {
            navMap.clear()
        }
    }

    fun draw(
        canvas: Canvas,
        kind: ClusterComponent,
        widget: ThemeWidget,
        state: StandardVehicleState,
        elapsedMs: Long,
        iconProvider: ClusterIconProvider?,
        isPreview: Boolean = false,
    ) {
        if (kind == ClusterComponent.INDICATOR) {
            val slot = Bar.standaloneSlot(widget.lampKey, state, elapsedMs) ?: return
            Bar.drawStandalone(canvas, slot, state, iconProvider, widget.width, widget.height)
            return
        }
        if (kind == ClusterComponent.NAV_MAP) {
            navMapInitialized = true
            navMap.draw(
                canvas = canvas,
                width = widget.width,
                height = widget.height,
                isDay = !state.themeDark,
                isPreview = isPreview,
                widgetTopY = widget.y,
                paramsRaw = widget.params,
                nowElapsedMs = elapsedMs,
            )
            return
        }
        if (kind == ClusterComponent.ENERGY_FLOW) {
            val code = state.energyFlowCode ?: return
            val engineOn = state.energyFlowEngineActive ?: return
            val day = !state.themeDark
            val m5 = L31AuroraWingPalette.resolve(L31ColorTone.BLUE, day).m5
            val scale = minOf(widget.height / 30f, widget.width / 260f)
            if (scale <= 0f) return
            val saved = canvas.save()
            try {
                canvas.translate(0f, (widget.height - 30f * scale) * 0.5f)
                canvas.scale(scale, scale)
                energyFlow.draw(canvas, day, m5.sub, elapsedMs, widget.width / scale, m5.ink, m5.empty,
                    code, engineOn)
            } finally {
                canvas.restoreToCount(saved)
            }
            return
        }
        // Editable templates keep only OEM glyph selection, flashing and alert arbitration here.
        val part = SafetyPart.of(widget)
        val width = part?.width ?: kind.width
        val height = part?.height ?: kind.height
        val scale = minOf(widget.width.toFloat() / width, widget.height.toFloat() / height)
        val saved = canvas.save()
        try {
            canvas.translate((widget.width - width * scale) / 2, (widget.height - height * scale) / 2)
            canvas.scale(scale, scale)
            val palette = L31AuroraWingPalette.resolve(L31ColorTone.BLUE, !state.themeDark)
            p = palette.m5
            if (part != null) {
                if (state.vehicleFresh == false) return
                when (part) {
                    SafetyPart.CRUISE_LIGHT -> canvas.cruiseLight(state, elapsedMs, 31, 31)
                    SafetyPart.CRUISE_RING -> NavDriverAssist.speedArtwork(NavDriverAssist.forVehicle(state))?.let {
                        icons.assist(canvas, it, 31, 31, p.day)
                    }
                    SafetyPart.FUEL_ICON -> FuelArtwork.resolve(state.fuelIndicator, p.day)?.bitmap?.let {
                        icons.fit(canvas, it, 0, 0, width, height, protect = state.fuelIndicator == 2)
                    }
                    SafetyPart.VEHICLE_ALERT, SafetyPart.ASSIST_ALERT -> canvas.alerts(state, part)
                }
                return
            }
            when (kind) {
                ClusterComponent.CRUISE -> canvas.cruise(state, elapsedMs)
                ClusterComponent.ALERTS -> canvas.alerts(state)
                ClusterComponent.TIRE_STATUS -> canvas.tires(state)
                ClusterComponent.DRIVER_ASSIST -> NavDriverAssist.forVehicle(state)?.let { canvas.assist(state, it) }
                ClusterComponent.CAR -> {
                    if (!NavCarSignals.supports(state.modelId)) return
                    carStyle.prepare(palette, state.driveModeDisplay.paletteKey)
                    carAssets.prepareEgoCar(state)
                    // Use the road's own coordinate origin so its beam limit keeps both full beams.
                    with(InstrumentCarPose) {
                        canvas.translate(0f, -roadOrigin)
                        carAssets.drawCar(canvas, centerX, roadOrigin + ground, bodyWidth, bodyHeight)
                    }
                }
                ClusterComponent.POWER_STATE -> canvas.powerState(state)
                ClusterComponent.ENERGY -> canvas.energy(state)
                ClusterComponent.RANGE -> canvas.range(state)
                ClusterComponent.CHARGING -> canvas.charging(state)
                else -> Unit
            }
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun Canvas.box(x: Float, y: Float, w: Float, h: Float, color: Int, radius: Float = 6f) {
        brush.color = color
        drawRoundRect(x, y, x + w, y + h, radius, radius, brush)
    }

    private fun Canvas.label(
        value: String, x: Float, y: Float, size: Float, width: Float, color: Int = p.ink,
        bold: Boolean = false, align: Paint.Align = Paint.Align.CENTER,
    ) {
        type.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        type.textSize = size
        type.color = color
        type.textAlign = align
        val measured = type.measureText(value)
        if (measured > width) type.textSize *= width / measured
        drawText(value, x, y - (type.ascent() + type.descent()) * .5f, type)
    }

    private fun Canvas.cruiseLight(s: StandardVehicleState, now: Long, cx: Int, cy: Int) {
        NavDriverAssist.indicatorArtwork(NavDriverAssist.forVehicle(s), now)?.let {
            if (!icons.assist(this, it, cx, cy, p.day)) {
                val half = cx - 2f
                PriorityRegions.mark(this, cx - half, cy - 12f, cx + half, cy + 12f)
                label(InstrumentSignals.text("cruise_indicator", s).orEmpty(), cx.toFloat(), cy.toFloat(), 15f, half * 2)
            }
        }
    }

    private fun Canvas.cruise(s: StandardVehicleState, now: Long) {
        val assist = NavDriverAssist.forVehicle(s) ?: return
        cruiseLight(s, now, 50, 30)
        val style = NavDriverAssist.speedArtwork(assist) ?: return
        val speed = assist.setSpeedKmh ?: return
        icons.assist(this, style, 50, 95, p.day)
        PriorityRegions.mark(this, 28f, 77f, 72f, 113f)
        PriorityRegions.mark(this, 2f, 132f, 98f, 154f)
        label(speed.toString(), 50f, 95f, 25f, 44f, bold = true)
        label("设定 km/h", 50f, 143f, 15f, 96f, p.sub)
    }

    private fun Canvas.alerts(s: StandardVehicleState, part: SafetyPart? = null) {
        val mask = VehicleAlerts.criticalMask(s)
        val critical = mask != 0L
        val warning = critical || VehicleAlerts.tireWarning(s)
        val vehicle = s.faultPopupId > 0 || warning
        val assist = s.adasPopupId > 0
        if (vehicle && part != SafetyPart.ASSIST_ALERT) {
            val message = when {
                s.faultPopupId > 0 -> s.faultPopupText ?: "未收录的车辆提示 #${s.faultPopupId}"
                else -> VehicleAlerts.summary(mask)
            }
            // 弹窗可能是普通状态提示。并发告警仍需有独立的可读标记，不能只依赖颜色。
            val badge = if (s.faultPopupId > 0 && warning) VehicleAlerts.summary(mask) else "车辆提示"
            popup(if (part != null || assist) 30f else 60f, badge, message, if (critical) p.red else p.amber)
        }
        if (assist && part != SafetyPart.VEHICLE_ALERT) {
            val message = s.adasPopupText ?: "未收录的驾驶辅助提示 #${s.adasPopupId}"
            popup(if (part != null) 30f else if (vehicle) 90f else 60f, "驾驶辅助", message, p.ice)
        }
    }

    /** 两路提示同时出现时，分别保留原车文案的两行，未知编号不跨车型查询。 */
    private fun Canvas.popup(cy: Float, title: String, message: String, color: Int) {
        PriorityRegions.mark(this, 0f, cy - 28f, 520f, cy + 28f)
        box(0f, cy - 28f, 520f, 56f, p.chip, 10f)
        box(0f, cy - 22f, 4f, 44f, color, 2f)
        if (title.length <= 5) {
            label(title, 58f, cy, 18f, 94f, color, true)
        } else {
            val cut = when {
                title.startsWith("12V ") -> 4
                title.startsWith("冷却液") -> 3
                else -> 4
            }
            label(title.take(cut).trimEnd(), 58f, cy - 10f, 16f, 94f, color, true)
            label(title.drop(cut), 58f, cy + 10f, 16f, 94f, color, true)
        }
        box(110f, cy - 16f, 1f, 32f, p.div)
        val split = message.indexOf('\n')
        if (split < 0) {
            label(message, 314f, cy, 24f, 378f, bold = true)
        } else {
            label(message.substring(0, split), 314f, cy - 12f, 20f, 378f, bold = true)
            label(message.substring(split + 1), 314f, cy + 12f, 19f, 378f)
        }
    }

    private fun Canvas.tires(s: StandardVehicleState) {
        box(0f, 0f, 352f, 210f, p.body, 14f)
        val warning = VehicleAlerts.tireWarning(s)
        val title = if (warning) "胎压异常" else "轮胎状态"
        if (warning) PriorityRegions.mark(this, 14f, 8f, 153f, 35f)
        label(title, 15f, 21f, 18f, 238f, if (warning) p.amber else p.ink,
            true, Paint.Align.LEFT)
        label("kPa / °C", 337f, 21f, 15f, 84f, p.sub, align = Paint.Align.RIGHT)
        // 俯视轮位示意图。颜色来自与官方主题相同的单轮状态判断。
        box(146f, 49f, 60f, 148f, p.track, 21f)
        box(149f, 52f, 54f, 142f, p.peak, 19f)
        box(153f, 74f, 46f, 26f, p.base, 8f)
        box(154f, 151f, 44f, 18f, p.base)
        for (i in wheels.indices) {
            val left = i % 2 == 0
            val bad = L31AuroraWingLogic.isTireAbnormal(s, i)
            val kpa = s.tirePressureKpa(i)
            val temp = s.tireTemperatureC(i)
            val x = if (left) 10f else 224f
            val y = if (i < 2) 44f else 125f
            if (bad) PriorityRegions.mark(this, if (left) 10f else 203f, y,
                if (left) 149f else 342f, y + 74f)
            box(x, y, 118f, 74f, if (bad) withAlpha(p.amber, .15f) else p.chip, 10f)
            box(if (left) 138f else 203f, y + 19f, 11f, 35f, if (bad) p.amber else p.sub, 5f)
            label(wheels[i], x + 27f, y + 19f, 15f, 40f, if (bad) p.amber else p.sub)
            label(if (temp == null) "—" else "$temp°C", x + 83f, y + 19f, 15f, 56f, p.sub)
            if (bad) {
                // 轮位告警同时保留独立符号，避免仅依赖颜色辨识。
                box(x + 13f, y + 38f, 4f, 13f, p.amber, 2f)
                drawCircle(x + 15f, y + 57f, 2.5f, brush)
            }
            label(kpa?.toString() ?: "—", x + (if (bad) 66f else 59f), y + 49f,
                30f, if (bad) 80f else 88f, if (bad) p.amber else p.ink, true)
        }
    }

    private fun Canvas.assist(s: StandardVehicleState, a: DriverAssistState) {
        box(0f, 0f, 400f, 200f, p.body, 14f)
        val blue = if (p.day) 0xFF1166B5.toInt() else 0xFF65BCFF.toInt()
        fun reading(cx: Float, row: Int, title: String, key: String, tint: Int = p.ink) {
            val y = 14f + row * 48f
            if (tint != p.sub) PriorityRegions.mark(this, cx - 54f, y + 9f, cx + 54f, y + 31f)
            label(title, cx, y, 13f, 108f, p.sub)
            label(InstrumentSignals.text(key, s).orEmpty(), cx, y + 20f, 16f, 108f, tint, true)
        }
        reading(64f, 0, "接管提醒", "takeover", when (a.takeover) {
            1 -> blue
            2, 3 -> p.red
            else -> p.sub
        })
        reading(64f, 1, "前碰撞预警", "front_collision", when (a.frontCollision) {
            1, 2, 3, 4 -> p.amber
            6 -> p.red
            else -> p.sub
        })
        reading(64f, 2, "后碰撞预警", "rear_collision", if (a.rearCollision) p.amber else p.sub)
        reading(64f, 3, "车道偏离", "lane_departure", when (a.laneDeparture) {
            1 -> p.red
            2 -> p.amber
            else -> p.sub
        })
        reading(336f, 0, "仪表限速", "speed_sign", if (InstrumentSignals.speedSignFlashes(a, s.modelId)) p.amber else p.ink)
        reading(336f, 1, "交通信号灯", "traffic_light", when (a.trafficLight) {
            1 -> p.red
            2 -> p.amber
            3 -> p.green
            else -> p.sub
        })
        reading(336f, 2, "变道指示", "lane_change")
        reading(336f, 3, InstrumentSignals.pilotTitle(s.modelId), "memory_driving",
            if (InstrumentSignals.pilotCode(a, s.modelId, s.adasPopupId) == 2) blue else p.sub)

        // 只显示仪表提供的线型、颜色和间距档位，不推算实际距离、角度或轨迹。
        fun lane(x: Float, shape: Int, color: Int) {
            val ink = when (color) {
                0 -> p.mute
                1 -> blue
                2 -> p.amber
                3 -> p.red
                else -> return
            }
            when (shape) {
                1 -> box(x, 20f, 4f, 160f, ink)
                2 -> repeat(5) { box(x, 20f + it * 34f, 4f, 24f, ink) }
            }
        }
        box(126f, 6f, 148f, 188f, p.chip, 12f)
        lane(133f, a.leftLineType, a.leftLineColor)
        lane(263f, a.rightLineType, a.rightLineColor)
        // 与道路和独立前向目标组件共用原车图。下方仍保留文字，缺图或未知码可直接辨认。
        label("前方目标", 200f, 20f, 14f, 110f, p.sub)
        val bitmap = NavFrontTarget.fromCode(a.targetType)?.icon(a.targetColor)?.bitmap
        if (bitmap != null) PriorityRegions.mark(this, 144f, 31f, 256f, 94f)
        targetPainter.draw(this, bitmap, 200f, 49f, 56f, 36f)
        val targetTint = when (a.targetType) {
            1, 2, 3, 4, 6, 7 -> when (a.targetColor) {
                1 -> blue
                2 -> p.amber
                3 -> if (p.day) 0xFFA84A00.toInt() else 0xFFFF9654.toInt()
                4 -> p.red
                else -> p.ink
            }
            else -> p.ink
        }
        label(InstrumentSignals.targetLabel(a), 200f, 82f, 19f, 112f, targetTint, true)
        val gap = a.followingGap
        if (gap != null) {
            PriorityRegions.mark(this, 154f, 105f, 246f, 111f)
            repeat(4) { i -> box(154f + 24f * i, 105f, 20f, 6f, if (i < gap) p.ice else p.track) }
        }
        label("跟车间距", 200f, 139f, 14f, 110f, p.sub)
        label(InstrumentSignals.gapLabel(a), 200f, 164f, 19f, 112f, bold = true)
    }

    private fun Canvas.powerState(s: StandardVehicleState) {
        box(0f, 0f, 264f, 76f, p.body, 12f)
        val ready = s.hasLamp("hv_ready")
        if (ready || s.hasLamp("hv")) PriorityRegions.mark(this, 9f, 10f, 151f, 37f)
        val tint = if (ready) p.green else if (s.hasLamp("hv")) p.ice else p.sub
        label(s.driveStatusText(), 80f, 24f, 19f, 142f, tint, true)
        label(s.driveModeDisplay.label, 80f, 53f, 16f, 142f, s.modeAccent(p.sub))
        box(158f, 12f, 1f, 52f, p.div)
        val mode = HybridIndicator.resolve(s.hybridMode)
        label(s.powertrain, 211f, if (mode != null) 23f else 38f, 18f, 90f, p.sub)
        if (mode != null) label(mode.label, 211f, 52f, 23f, 90f, mode.color(p.day), true)
    }

    private fun Canvas.energy(s: StandardVehicleState) {
        box(0f, 0f, 320f, 132f, p.body, 12f)
        fun row(top: Float, fuel: Boolean) {
            val km = if (fuel) s.fuelRangeKm else s.evRangeKm
            val value = if (fuel) s.fuelBars else s.soc
            val valid = if (fuel) FuelGauge.valid(value) else value in 0..100
            val fraction = if (fuel) FuelGauge.fraction(value) else s.batteryBarPercent / 100f
            val color = when {
                fuel -> if (FuelGauge.low(value)) p.red else p.ice
                valid && s.lowBattery -> p.red
                else -> p.electric
            }
            if (fuel) {
                FuelArtwork.resolve(s.fuelIndicator, p.day)?.bitmap?.let {
                    icons.fit(this, it, 16, top.toInt() + 12, 32, 25, protect = s.fuelIndicator == 2)
                }
            } else {
                box(18f, top + 15f, 26f, 17f, color, 3f)
                box(20f, top + 17f, 22f, 13f, p.body, 2f)
                box(45f, top + 20f, 3f, 7f, color, 1f)
                if (valid && value > 0) box(22f, top + 19f, 18f * fraction, 9f, color, 1f)
            }
            val reading = if (fuel) FuelGauge.reading(value) else if (valid) "$value%" else "—"
            label(if (fuel) "油表" else "纯电", 76f, top + 24f, 16f, 42f, p.sub)
            label(reading, 140f, top + 24f, 20f, 82f, color, true)
            label(if (km < 0) "—" else "$km km", 302f, top + 24f, 22f, 112f, bold = true, align = Paint.Align.RIGHT)
            box(18f, top + 47f, 284f, 6f, p.track)
            if (valid && fraction > 0f) box(18f, top + 47f, 284f * fraction, 6f, color)
        }
        val hybrid = s.powertrain == "PHEV"
        row(if (hybrid) 3f else 36f, false)
        if (hybrid) row(68f, true)
    }

    private fun Canvas.range(s: StandardVehicleState) {
        box(0f, 0f, 220f, 66f, p.body, 12f)
        label(if (s.powertrain == "EV") "纯电续航" else "综合续航", 47f, 33f, 16f, 74f, p.sub)
        label(InstrumentSignals.text("combined_range", s).orEmpty(), 176f, 33f, 31f, 84f,
            bold = true, align = Paint.Align.RIGHT)
        label("km", 196f, 38f, 15f, 28f, p.sub)
    }

    private fun Canvas.charging(s: StandardVehicleState) {
        box(0f, 0f, 260f, 76f, p.body, 12f)
        val page = NavDriverAssist.forVehicle(s)?.chargingPage
        val text = if (page == null || page == 0) "—" else InstrumentSignals.text("charging_page", s).orEmpty()
        label("下电充电画面", 67f, 23f, 16f, 110f, p.sub)
        label(text, 195f, 23f, 19f, 108f, if (page == 4) p.green else p.ink, true)
        // 下电页面码与两路充电灯独立，不用 SOC 推算是否充满。
        fun lamp(x: Float, key: String, name: String) {
            val on = s.hasLamp(key)
            if (on) PriorityRegions.mark(this, x - 6f, 43f, x + 94f, 65f)
            brush.color = if (on) p.green else p.track
            drawCircle(x, 54f, 5f, brush)
            label(name, x + 52f, 54f, 15f, 84f, if (on) p.green else p.sub)
        }
        lamp(19f, "charging_line", "充电枪灯")
        lamp(149f, "charging_status", "充电指示灯")
    }
}
