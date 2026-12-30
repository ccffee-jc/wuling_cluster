package org.wulingcluster.theme

import java.io.File
import java.io.DataInputStream
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Keep the layout array as the single source of draw order, offsets and bit tests.
 * A combined predicate belongs to one physical layer, never to a flattened car.
 */
internal object OriginalCarParts {
    const val PART = "native.car.part"
    const val SHADOW = "native.car.shadow"
    const val BOTTOM_MARGIN = 12f

    fun layout(model: String) = when (model) {
        "F510S" -> NavCarLayout.f510s
        "F510C" -> NavCarLayout.f510c
        "F410S", "EQ100" -> throw IllegalArgumentException("云海和云朵可保留内置车模，或先在自定义车模中套用内置素材再转换")
        else -> throw IllegalArgumentException("请先选择星光或星光 S 车模")
    }

    private val names = mapOf(
        "f510s_oem_ego_car_rear" to "车身底图 · 尾门关闭",
        "NomCarDoorTailC" to "尾门 · 关闭", "NomCarDoorTailO" to "尾门 · 打开",
        "NomCarDoorLeftFC" to "左前门 · 关闭", "NomCarDoorLeftFO" to "左前门 · 打开",
        "NomCarDoorLeftRC" to "左后门 · 关闭", "NomCarDoorLeftRO" to "左后门 · 打开",
        "NomCarDoorRightFC" to "右前门 · 关闭", "NomCarDoorRightFO" to "右前门 · 打开",
        "NomCarDoorRightRC" to "右后门 · 关闭", "NomCarDoorRightRO" to "右后门 · 打开",
        "NomCarReversingLight" to "倒车灯", "NomCarRearFog" to "后雾灯",
        "NomCarBrakeL" to "左刹车灯", "NomCarBrakeL_RO" to "左刹车灯 · 尾门打开",
        "NomCarBrakeR" to "右刹车灯", "NomCarBrakeR_RO" to "右刹车灯 · 尾门打开",
        "NomCarBrakeH" to "高位刹车灯",
        "NomCarPosition_DoorClose" to "示宽灯 · 尾门关闭",
        "NomCarPositionL_DoorOpen" to "左示宽灯 · 尾门打开",
        "NomCarPositionM_DoorOpen" to "中示宽灯 · 尾门打开",
        "NomCarPositionH_DoorOpen" to "高位示宽灯 · 尾门打开",
        "NomCarPositionR_DoorOpen" to "右示宽灯 · 尾门打开",
        "NomCarLowBeam" to "近光灯", "NomCarHighBeam" to "远光灯",
    )

    private fun label(model: String, part: NavCarLayer): String {
        if (part.name == "NomCar") return if (model == "F510S") "车身底图 · 尾门打开" else "车身底图"
        names[part.name]?.let { return it }
        val side = when {
            part.name.startsWith("NomCarTurnLeft") -> "左"
            part.name.startsWith("NomCarTurnRight") -> "右"
            else -> return part.name
        }
        return side + "转向灯 · " + part.doorStates().joinToString("、")
    }

    private fun NavCarLayer.doorStates(): List<String> = buildList {
        for (part in InstrumentSignals.body) {
            if (part.door && part.mask and mask != 0) {
                val state = if (part.mask and expected != 0) "开" else "关"
                add(part.title + state)
            }
        }
    }

    // The neutral pose must still be available when the first telemetry sample has not arrived.
    private fun NavCarLayer.rule(): WidgetEffects? {
        if (mask == 0) return null
        val bits = InstrumentSignals.body.filter { it.mask and mask != 0 }
        if (expected == 0) return WidgetEffects(states = bits.map {
            StateStyle(conditions = listOf("body:" + it.key), hidden = true)
        })
        val match = bits.map {
            (if (it.mask and expected != 0) "body:" else "body_off:") + it.key
        }
        return WidgetEffects(states = listOf(StateStyle(conditions = match)), hideDefault = true)
    }

    private data class Asset(val path: String, val width: Int, val height: Int)

    /** Copy the original bytes exactly. Reading the PNG header avoids re-encoding and bitmap allocations. */
    private fun writeAsset(directory: File, folder: String, model: String, layer: NavCarLayer): Asset {
        val path = "$folder/${layer.name}.png"
        val output = directory.child(path)
        requireNotNull(javaClass.getResourceAsStream(layer.resource(model))) {
            "车模缺少原始图层 ${layer.name}"
        }.use { input -> output.outputStream().use { input.copyTo(it) } }
        return DataInputStream(output.inputStream().buffered()).use {
            require(it.readLong() == 0x89504E470D0A1A0AuL.toLong() &&
                it.readInt() == 13 && it.readInt() == 0x49484452) { "车模素材格式错误" }
            Asset(path, it.readInt(), it.readInt()).also { a ->
                require(a.width in 1..4096 && a.height in 1..4096)
            }
        }
    }

    fun create(directory: File, folder: String, model: String, width: Int, height: Int): List<ThemeWidget> {
        val car = ClusterComponent.CAR
        val layers = layout(model)
        val images = layers.map { writeAsset(directory, folder, model, it) }
        val scale = InstrumentCarPose.bodyHeight / (images.first().height - BOTTOM_MARGIN)
        val beamScale = NavCarPose.beamScale(InstrumentCarPose.roadOrigin + InstrumentCarPose.ground,
            InstrumentCarPose.bodyHeight, scale, layers.maxOf { it.beamReach })
        val halfWidth = images.first().width / 2f
        val factor = minOf(width / ClusterComponent.CAR.width.toFloat(), height / ClusterComponent.CAR.height.toFloat())
        val cx = width / 2f
        val ground = (height - ClusterComponent.CAR.height * factor) / 2 + InstrumentCarPose.ground * factor
        val nose = ground - InstrumentCarPose.bodyHeight * factor

        // The editor works in integer boxes. Retain the native wheel transform and the
        // source-local floating rect to avoid changing the bitmap filter's sample phase.
        fun item(id: String, name: String, left: Float, top: Float, right: Float, bottom: Float,
                 image: Asset? = null, fx: WidgetEffects? = null, layer: NavCarLayer? = null): ThemeWidget {
            val x = floor(left).toInt().coerceIn(0, width - 1)
            val y = floor(top).toInt().coerceIn(0, height - 1)
            val w = (ceil(right).toInt() - x).coerceIn(1, width - x)
            val h = (ceil(bottom).toInt() - y).coerceIn(1, height - y)
            val inset = JSONObject().put("w", w).put("h", h).put("x", x).put("y", y)
                .put("padX", ((width - car.width * factor) / 2).toDouble())
                .put("padY", ((height - car.height * factor) / 2).toDouble())
                .put("scale", factor.toDouble())
            if (layer != null && image != null) {
                val offset = layer.x - halfWidth
                inset
                    .put("l", (offset * scale).toDouble())
                    .put("t", (layer.topFromNose(scale, beamScale) - InstrumentCarPose.bodyHeight).toDouble())
                    .put("r", ((offset + image.width) * scale).toDouble())
                    .put("b", ((layer.y + image.height) * scale - InstrumentCarPose.bodyHeight).toDouble())
            }
            return ThemeWidget(
                id, name, if (image == null) WidgetType.BACKGROUND else WidgetType.IMAGE, x, y, w, h,
                zIndex = 0, locked = false, cornerRadius = 0f, assetDark = image?.path.orEmpty(),
                imageFit = "stretch", effects = fx, visual = if (image == null) SHADOW else PART,
                params = inset.toString(), colorDark = "#00000000", colorLight = "#00000000",
            )
        }
        return buildList {
            val rx = 31f * InstrumentCarPose.bodyWidth / 44f * factor
            val ry = 6f * InstrumentCarPose.bodyHeight / 49f * factor
            val cy = ground - 2f * InstrumentCarPose.bodyHeight / 49f * factor
            add(item("shadow", "地面阴影", cx - rx, cy - ry, cx + rx, cy + ry))
            for ((index, layer) in layers.withIndex()) {
                val bitmap = images[index]
                val dx = layer.x - halfWidth
                add(item(layer.name, label(model, layer),
                    cx + dx * scale * factor, nose + layer.topFromNose(scale, beamScale) * factor,
                    cx + (dx + bitmap.width) * scale * factor, nose + (layer.y + bitmap.height) * scale * factor,
                    bitmap, layer.rule(), layer))
            }
        }
    }
}
