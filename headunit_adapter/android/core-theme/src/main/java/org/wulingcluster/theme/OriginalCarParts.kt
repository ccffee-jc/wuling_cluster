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
                require(a.width == layer.node.width && a.height == layer.node.height) { "车模原图尺寸不符：${layer.name}" }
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
        fun item(left: Float, top: Float, right: Float, bottom: Float,
                 image: Asset? = null, layer: NavCarLayer? = null): ThemeWidget {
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
            val source = layer?.node ?: ThemeWidget("shadow", "地面阴影", WidgetType.BACKGROUND,
                0, 0, w, h, locked = false, cornerRadius = 0f, imageFit = "stretch")
            return source.copy(
                x = x, y = y, width = w, height = h, zIndex = 0, assetDark = image?.path.orEmpty(),
                visual = if (image == null) SHADOW else PART, overflow = "fit",
                params = inset.toString(), colorDark = "#00000000", colorLight = "#00000000",
            )
        }
        return buildList {
            val rx = 31f * InstrumentCarPose.bodyWidth / 44f * factor
            val ry = 6f * InstrumentCarPose.bodyHeight / 49f * factor
            val cy = ground - 2f * InstrumentCarPose.bodyHeight / 49f * factor
            add(item(cx - rx, cy - ry, cx + rx, cy + ry))
            for ((index, layer) in layers.withIndex()) {
                val bitmap = images[index]
                val dx = layer.x - halfWidth
                add(item(cx + dx * scale * factor, nose + layer.topFromNose(scale, beamScale) * factor,
                    cx + (dx + bitmap.width) * scale * factor, nose + (layer.y + bitmap.height) * scale * factor,
                    bitmap, layer))
            }
        }
    }
}
