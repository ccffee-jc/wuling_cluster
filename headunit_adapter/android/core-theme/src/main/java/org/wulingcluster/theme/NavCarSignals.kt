package org.wulingcluster.theme

import org.wulingcluster.sdk.StandardVehicleState

/** 失联时三个字段都被清空。有效的全零帧与缺失信号必须区分。 */
internal fun StandardVehicleState.validBodyWord(): Int? {
    if (!NavCarSignals.supports(modelId)) return null
    if (carBodyWord == 0 && driverAssist == null && powertrainCode == null) return null
    return NavCarSignals.visibleWord(modelId, carBodyWord)
}

/** 使用解码后的统一车身字。灯位是当前相位，不能从挡位、告警灯或本地时钟推算。 */
object NavCarSignals {
    internal const val LEFT_FRONT = 0x0001
    internal const val RIGHT_FRONT = 0x0002
    internal const val LEFT_REAR = 0x0004
    internal const val RIGHT_REAR = 0x0008
    internal const val TAIL = 0x0020
    internal const val LOW_BEAM = 0x0040
    internal const val HIGH_BEAM = 0x0080
    internal const val TURN_LEFT = 0x0100
    internal const val TURN_RIGHT = 0x0200
    internal const val POSITION = 0x0400
    internal const val REAR_FOG = 0x1000
    internal const val BRAKE = 0x2000
    // EQ100 解码器把独立氛围灯信号映射到车模字，其他车型不解释该位。
    internal const val AMBIENT = 0x4000
    internal const val REVERSE = 0x8000
    const val MASK = LEFT_FRONT or RIGHT_FRONT or LEFT_REAR or RIGHT_REAR or TAIL or
        LOW_BEAM or HIGH_BEAM or TURN_LEFT or TURN_RIGHT or POSITION or REAR_FOG or BRAKE or REVERSE

    private fun mask(modelId: String?): Int = when (modelId) {
        "F510C", "F510S", "F410S" -> MASK
        "EQ100" -> MASK or AMBIENT
        else -> 0
    }

    fun supports(modelId: String?): Boolean = mask(modelId) != 0

    fun visibleWord(modelId: String?, raw: Int): Int = raw and mask(modelId)
}

/**
 * A packaged V2 IMAGE, positioned in the original body bitmap's coordinate space.
 * Compile its single visibility rule once. The drawing loop never parses JSON or
 * allocates signal strings, and splitting reuses the original state definition.
 */
internal class NavCarLayer(val node: ThemeWidget) {
    val name = node.id
    val x = node.x
    val y = node.y
    val isBase = node.paramsValue.bool("carBase", false)
    val beamReach = if (node.paramsValue.bool("beam", false)) -y else 0

    val mask: Int
    val expected: Int

    init {
        var bits = 0
        var active = 0
        node.effects?.let { fx ->
            // A closed part stays visible when no body word is available. It has
            // one hide-on-open rule. Other parts require a matching, valid word.
            val rule = requireNotNull(fx.states.singleOrNull()) { "车模显隐状态数量无效：$name" }
            require(rule.conditions.isNotEmpty() &&
                fx == WidgetEffects(states = listOf(StateStyle(rule.conditions, hidden = !fx.hideDefault)),
                    hideDefault = fx.hideDefault)) { "车模图层只支持一条显隐规则：$name" }
            for (condition in rule.conditions) {
                if (condition == "state:eq100_ambient") {
                    require(rule.conditions.size == 1 && fx.hideDefault)
                    bits = NavCarSignals.AMBIENT or NavCarSignals.TAIL
                    active = NavCarSignals.AMBIENT
                    continue
                }
                val op = condition.substringBefore(':')
                require(op == "body" || op == "body_off") { "车模条件无效：$condition" }
                val bit = requireNotNull(InstrumentSignals.body.firstOrNull {
                    it.key == condition.substringAfter(':')
                }) { "车身信号不存在：$condition" }.mask
                require(bits and bit == 0) { "车模条件重复：$name · $condition" }
                bits = bits or bit
                if (op == "body") active = active or bit
            }
            if (!fx.hideDefault) {
                require(rule.conditions.size == 1 && active != 0) { "关门姿态需要一条开门隐藏条件：$name" }
                active = 0
            } else {
                require(active != 0) { "默认隐藏图层缺少有效的开启信号：$name" }
            }
        }
        mask = bits
        expected = active
    }

    fun topFromNose(scale: Float, beamScale: Float) = y * if (beamReach > 0) beamScale else scale

    // 云朵底图含 18 px 倒影，保留接地点以下 11 px，避免溢出道路和独立组件。
    fun drawHeight(model: String, height: Int): Int =
        if (model == "EQ100" && isBase) minOf(height, 75 + 11)
        else height

    fun visible(word: Int): Boolean = word and mask == expected

    fun resource(modelId: String): String {
        val asset = node.assetDark
        val file = asset.substringAfterLast('/')
        require(file.endsWith(".png") && NavCarLayout.validId.matches(file.removeSuffix(".png")) &&
            (asset == "assets/navcar/$modelId/$file" || asset == "assets/$file")) {
            "车模图片路径无效：$asset"
        }
        return "/org/wulingcluster/theme/" + asset.removePrefix("assets/")
    }
}

internal object NavCarLayout {
    // 原厂 NomCar 里有非对称透明留白和底部倒影，中心线、轮胎接地点按有效车身确定。
    fun centerX(model: String, imageWidth: Int): Float = when (model) {
        "EQ100" -> 40f
        else -> imageWidth * 0.5f
    }

    fun bodyHeight(model: String, imageHeight: Int): Float = when (model) {
        "EQ100" -> 75f
        "F410S" -> 74f
        else -> imageHeight - OriginalCarParts.BOTTOM_MARGIN
    }

    val f510c by lazy { load("F510C") }
    val f510s by lazy { load("F510S") }
    val f410s by lazy { load("F410S") }
    val eq100Dark by lazy { load("EQ100") }
    // 云朵只有前照灯有日夜两份素材，其他部件保持同一实例供位图缓存复用。
    val eq100 by lazy {
        eq100Dark.map { layer ->
            val day = layer.node.assetLight
            if (day.isBlank()) layer else NavCarLayer(layer.node.copy(
                id = day.substringAfterLast('/').removeSuffix(".png"), assetDark = day, assetLight = "",
            )).also { it.resource("EQ100") }
        }.toTypedArray()
    }

    val validId = Regex("[a-zA-Z0-9_]{1,128}")

    private fun load(model: String): Array<NavCarLayer> {
        val path = "/org/wulingcluster/theme/components/car/$model/layout.json"
        val json = requireNotNull(javaClass.getResourceAsStream(path)) { "缺少内置车模 $model" }
            .bufferedReader().use { parseThemeJson(it.readText()) }
        return decode(model, ThemePackage.parseWidgets(json, 2))
    }

    internal fun decode(model: String, nodes: List<ThemeWidget>): Array<NavCarLayer> {
        require(nodes.isNotEmpty() && nodes.map { it.id }.distinct().size == nodes.size) {
            "车模图层为空或标识重复：$model"
        }
        // Only ungrouped co-registered PNGs are supported by the native bitmap pass.
        // Never accept a second rendering behaviour that would be lost on the road.
        val parts = nodes.map { n ->
            require(n.type == WidgetType.IMAGE && validId.matches(n.id) && n.id != "shadow" && n.label.isNotBlank() &&
                n.parentId.isEmpty() && n.anchor == 0 && n.visible && n.opacity == 100 && !n.topSafety &&
                n.pageFilter == -1 && n.condition.isEmpty() && (model == "EQ100" || n.assetLight.isEmpty()) && n.binding.isEmpty() &&
                n.component == null && n.dynamic.isEmpty() && n.wallpaper == null && n.lampKey.isEmpty() &&
                n.imageFit == "stretch" && n.borderWidth == 0f && n.blinkMs == 0 &&
                n.width in 1..4096 && n.height in 1..4096 && n.x in -4096..4096 && n.y in -4096..4096
            ) { "车模图层无效：$model · ${n.id}" }
            NavCarLayer(n).also {
                it.resource(model)
                require(NavCarSignals.visibleWord(model, it.mask) == it.mask) { "车模信号不支持：$model · ${n.id}" }
            }
        }
        // 云海光束、云朵侧门均先于车身绘制。锚点只取默认车身。
        val body = parts.firstOrNull { it.isBase }
        require(body != null && body.x == 0 && body.y == 0 && body.visible(0) &&
            body.node.height > OriginalCarParts.BOTTOM_MARGIN) { "车模缺少默认车身：$model" }
        return parts.toTypedArray()
    }
}
