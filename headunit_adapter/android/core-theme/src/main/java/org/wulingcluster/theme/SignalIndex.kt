package org.wulingcluster.theme

import java.util.BitSet
import org.wulingcluster.sdk.StandardVehicleState

/** 红黄制动、陡坡缓降、碰撞预警等灯名不变时也可能需要重绘徽章。 */
internal fun StandardVehicleState.lampStripChanged(other: StandardVehicleState): Boolean =
    activeLamps != other.activeLamps || brakeRedActive != other.brakeRedActive ||
        hdcState != other.hdcState || adasCollisionState != other.adasCollisionState

/** 同一份原始胎压数据可能因车型、失联或整页无效位发生变化而改变显示。 */
internal fun StandardVehicleState.tireDataChanged(other: StandardVehicleState): Boolean =
    modelId != other.modelId || vehicleFresh != other.vehicleFresh ||
        tirePageUnavailable != other.tirePageUnavailable ||
        !tireKpa.contentEquals(other.tireKpa) || !tireTempC.contentEquals(other.tireTempC) ||
        !tireAlert.contentEquals(other.tireAlert)

/** A binding may depend on several fields. Pages and day/night changes force a fresh projection. */
internal enum class Input {
    SPEED,
    POWER,
    KW,
    SOC,
    RANGE,
    FUEL,
    ODO,
    TRIP,
    MODE,
    GEAR,
    CLOCK,
    TIRES,
    LAMPS,
    CARD,
    RAW_FRAME,
    EXTRA;

    val bit = 1 shl ordinal

    companion object {
        // The extended vehicle fields are independent of speed, instantaneous power and time.
        // Keep those frequent changes out of the text-formatting and condition checks.
        val instrumentFields = EXTRA.bit or CARD.bit or MODE.bit or LAMPS.bit or TIRES.bit or
            RANGE.bit or FUEL.bit

        fun forComponent(kind: ClusterComponent): Int = when (kind) {
            ClusterComponent.NAVIGATION, ClusterComponent.NAV_LANES, ClusterComponent.ASSIST_ROAD,
            ClusterComponent.ROAD_MESSAGES -> EXTRA.bit or MODE.bit or CARD.bit or LAMPS.bit or SPEED.bit or GEAR.bit
            ClusterComponent.NAV_LEFT_WING -> EXTRA.bit or CARD.bit or MODE.bit or SPEED.bit or POWER.bit or KW.bit
            ClusterComponent.NAV_RIGHT_WING -> MODE.bit or EXTRA.bit or CARD.bit or SOC.bit or RANGE.bit or FUEL.bit
            ClusterComponent.NAV_BAY -> instrumentFields or TRIP.bit or ODO.bit
            ClusterComponent.NAV_ODO -> TRIP.bit or ODO.bit or MODE.bit or CARD.bit
            else -> forGroup(kind)
        }

        private fun forGroup(kind: ClusterComponent): Int = when (kind.group) {
            ComponentGroup.SAFETY -> instrumentFields or CLOCK.bit or GEAR.bit
            ComponentGroup.VEHICLE -> instrumentFields or SOC.bit
            ComponentGroup.NAV -> MODE.bit or CARD.bit or
                if (kind.usesRoad) EXTRA.bit or SPEED.bit or GEAR.bit else 0
            ComponentGroup.MEDIA -> 0
            ComponentGroup.INFO -> if (kind == ClusterComponent.TRIP)
                TRIP.bit or ODO.bit or MODE.bit or CARD.bit else 0
            ComponentGroup.GAUGE -> if (kind == ClusterComponent.POWER_RAIL) KW.bit or POWER.bit else 0
        }

        fun forBinding(key: String): Int =
            when (key) {
                "speed_kmh" -> SPEED.bit
                "power_pct" -> POWER.bit
                "power_kw" -> KW.bit
                "soc" -> SOC.bit
                "soc_range" -> SOC.bit or RANGE.bit
                "ev_range" -> RANGE.bit
                "fuel_bars",
                "fuel_range" -> FUEL.bit or MODE.bit
                "odo_short",
                "odo_km" -> ODO.bit
                "trip_km" -> TRIP.bit
                "odo_trip" -> TRIP.bit or ODO.bit
                "gear",
                "gear_strip" -> GEAR.bit
                "powertrain_mode",
                "drive_mode" -> MODE.bit or CARD.bit
                "lamp_primary" -> LAMPS.bit or MODE.bit
                "fault_codes", "fault_active" -> LAMPS.bit or CARD.bit or EXTRA.bit
                "uptime_ms", "frame_sequence", "frame_flags", "power_raw" -> RAW_FRAME.bit
                "clock" -> CLOCK.bit
                else -> when {
                    key.isAlertBinding -> instrumentFields
                    key.startsWith("lamp.") -> LAMPS.bit
                    key in InstrumentSignals.names -> instrumentFields
                    key.startsWith("tire_") -> TIRES.bit
                    else -> 0
                }
            }

        fun changes(a: StandardVehicleState, b: StandardVehicleState): Int {
            if (a.vehicleFresh != b.vehicleFresh) return (1 shl entries.size) - 1
            var bits = 0
            if (a.uptimeMs != b.uptimeMs || a.frameSequence != b.frameSequence ||
                a.frameFlags != b.frameFlags || a.powerRaw != b.powerRaw) bits = bits or RAW_FRAME.bit
            if (a.speedKmh != b.speedKmh) bits = bits or SPEED.bit
            if (a.powerPct != b.powerPct) bits = bits or POWER.bit
            if (a.powerKw != b.powerKw) bits = bits or KW.bit
            if (a.soc != b.soc || a.socStyleChanged(b)) bits = bits or SOC.bit
            if (a.evRangeKm != b.evRangeKm) bits = bits or RANGE.bit
            if (a.fuelBars != b.fuelBars || a.fuelRangeKm != b.fuelRangeKm) bits = bits or FUEL.bit
            if (a.odoKm != b.odoKm) bits = bits or ODO.bit
            if (a.tripKm != b.tripKm) bits = bits or TRIP.bit
            if (a.driveMode != b.driveMode || a.powertrain != b.powertrain) bits = bits or MODE.bit
            if (a.gear != b.gear || a.gearValid != b.gearValid) bits = bits or GEAR.bit
            if (a.clockText != b.clockText) bits = bits or CLOCK.bit
            if (a.tireDataChanged(b)) bits = bits or TIRES.bit
            if (a.lampStripChanged(b)) bits = bits or LAMPS.bit
            if (a.lampWord1 != b.lampWord1 || a.lampWord2 != b.lampWord2) bits = bits or LAMPS.bit
            if (
                a.faultPopupId != b.faultPopupId ||
                    a.adasPopupId != b.adasPopupId ||
                    a.lampWord1 != b.lampWord1 ||
                    a.lampWord2 != b.lampWord2 ||
                    a.modelId != b.modelId ||
                    a.swVersion != b.swVersion ||
                    a.hevOdoKm != b.hevOdoKm
            )
                bits = bits or CARD.bit
            // 挡位、起步也可能结束充电自检。仅掩码变化时通知告警绑定，不订阅每次车速变化。
            if (InstrumentSignals.changed(a, b) ||
                VehicleAlerts.chargingCheckMask(a) != VehicleAlerts.chargingCheckMask(b)
            ) bits = bits or EXTRA.bit
            return bits
        }
    }
}

internal val String.isTimedMediaSignal: Boolean
    get() = when (this) {
        "media_progress", "media_position_ms", "media_position_text", "media_remaining_text",
        "media_lyric_prev", "media_lyric_current", "media_lyric_next", "media.lyric_index",
        "media.lyric_start_ms", "media.lyric_end_ms", "media.lyric_progress", "media.remaining_ms" -> true
        else -> false
    }

internal class VisibilityRule(
    private val condition: String, private val visible: Boolean = true, val page: Int = -1,
) {
    constructor(w: ThemeWidget) : this(w.condition, w.visible, w.pageFilter)

    val op = condition.substringBefore(':')
    val arg = condition.substringAfter(':')
    val key = when (op) {
        in Signals.comparisons, in Signals.presence -> Signals.legacy(arg.substringBefore(':'))
        "nav", "media", "app" -> condition
        else -> ""
    }
    val threshold = if (key.isNotEmpty()) arg.substringAfter(':').toFloatOrNull() else null
    val inputs =
        when (op) {
            "on",
            "off" -> Input.LAMPS.bit
            "gear" -> Input.GEAR.bit
            "powertrain" -> Input.MODE.bit
            else -> if (condition in InstrumentSignals.conditions) Input.instrumentFields else Input.forBinding(key)
        }

    fun matches(s: StandardVehicleState): Boolean {
        if (!visible || page >= 0 && page != s.curPage) return false
        if (s.vehicleFresh == false && (op == "on" || op == "off" || op == "gear" || op == "powertrain")) return false
        return when (op) {
            "" -> true
            "on" -> s.hasLamp(arg)
            "off" -> !s.hasLamp(arg)
            "gear" -> s.gearValid && s.gear == arg
            "powertrain" -> s.powertrain == arg
            "day" -> !s.themeDark
            "night" -> s.themeDark
            "has" -> Signals.present(key, s)
            "missing" -> !Signals.present(key, s)
            "nav", "media", "app" -> BindingFrame.current.matches(condition)
            in Signals.comparisons -> {
                val value = Signals.number(key, s)?.takeIf { it.isFinite() } ?: return false
                val limit = threshold?.takeIf { it.isFinite() } ?: return false
                if (key.startsWith("media_") && !Signals.present(key, s)) return false
                when (op) {
                    "lt" -> value < limit
                    "le" -> value <= limit
                    "gt" -> value > limit
                    "ge" -> value >= limit
                    "eq" -> value == limit
                    else -> value != limit
                }
            }
            else -> InstrumentSignals.matches(condition, s)
        }
    }
}

/** Precomputed reverse index. Parent visibility is part of each child's dependencies. */
internal class SignalIndex(nodes: List<BakedNode>) {
    private val all = BitSet()
    private val subscribers = Array(Input.entries.size) { BitSet() }
    val dial = BitSet()
    val speed = BitSet()
    val power = BitSet()
    // Include inherited conditions even for hidden children. A bridge event can reveal them.
    val media = BitSet()
    val timedMediaRules = BitSet()
    val navigation = BitSet()
    val runtime = BitSet()
    val extraMedia = BitSet()
    val bayRules = BitSet()
    val alerts = BitSet()
    val ambient = BitSet()
    val covers = BitSet()

    init {
        for ((i, node) in nodes.withIndex()) {
            val w = node.widget
            all.set(i)
            if (w.dynamic == DYNAMIC_COVER_AMBIENT) ambient.set(i)
            if (w.dynamic == DYNAMIC_COVER || ambient[i]) covers.set(i)
            if (w.binding.isNavBinding || node.rules.any { it.key.isNavBinding }) navigation.set(i)
            if (w.binding.isRuntimeBinding || node.rules.any { it.key.isRuntimeBinding }) runtime.set(i)
            if (w.binding.isExtraMedia || node.rules.any { it.key.isExtraMedia }) extraMedia.set(i)
            if (w.binding.isMediaBinding || covers[i] || node.rules.any { it.key.isMediaBinding })
                media.set(i)
            if (node.rules.any { it.key.isTimedMediaSignal }) timedMediaRules.set(i)
            if (w.binding.isBayBinding || node.rules.any { it.key.isBayBinding }) bayRules.set(i)
            if (w.binding.isAlertBinding || node.rules.any { it.key.isAlertBinding }) alerts.set(i)
            var bits = node.inputs
            // Conditions inside a state are inputs, never unconditional visibility gates.
            // A currently hidden state must be woken by the next matching signal.
            w.effects?.let { effects ->
                for (rule in effects.rules) bits = bits or rule.inputs
                for (key in effects.sources) {
                    bits = bits or Input.forBinding(key)
                    if (key.isNavBinding) navigation.set(i)
                    if (key.isRuntimeBinding) runtime.set(i)
                    if (key.isMediaBinding) media.set(i)
                    if (key.isExtraMedia) extraMedia.set(i)
                    if (key.isBayBinding) bayRules.set(i)
                    if (key.isAlertBinding) alerts.set(i)
                    if (key.isTimedMediaSignal) timedMediaRules.set(i)
                }
            }
            if (w.isWingLeaf) dial.set(i)
            if (w.visual == OfficialOdometer.TOTAL_UNIT) bits = bits or Input.ODO.bit
            if (w.visual == OfficialOdometer.TRIP_CAPTION) bits = bits or Input.TRIP.bit
            if (w.isDialPower) bits = bits or Input.KW.bit or Input.POWER.bit
            if (w.lampKey.isNotEmpty()) bits = bits or Input.LAMPS.bit
            if (w.modeTint || w.binding == "powertrain_mode") bits = bits or Input.MODE.bit or Input.CARD.bit
            if (w.type == WidgetType.PAGE_CARD) bits = -1
            if (w.component != null) bits = bits or Input.forComponent(w.component)
            // Gauge ticks invalidate only interpolated visuals. Text subscribes to the raw signal.
            when {
                w.binding == "speed_kmh" && w.usesGaugeMotion -> speed.set(i)
                w.binding == "power_pct" && w.usesGaugeMotion -> power.set(i)
                else -> bits = bits or Input.forBinding(w.binding)
            }
            for (input in Input.entries) if (bits and input.bit != 0)
                subscribers[input.ordinal].set(i)
        }
    }

    fun select(
        out: BitSet,
        previous: StandardVehicleState?,
        next: StandardVehicleState,
        reset: Boolean,
    ) {
        out.clear()
        if (reset || previous == null) out.or(all)
        else if (previous !== next) {
            var bits = Input.changes(previous, next)
            while (bits != 0) {
                out.or(subscribers[Integer.numberOfTrailingZeros(bits)])
                bits = bits and (bits - 1)
            }
        }
    }
}
