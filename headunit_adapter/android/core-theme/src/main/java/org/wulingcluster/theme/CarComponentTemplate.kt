package org.wulingcluster.theme

import java.io.File
import java.util.UUID

/** Materialize a CAR in its design space. The caller applies the original node's placement. */
object CarComponentTemplate {
    private val car = ClusterComponent.CAR
    private val frame = ThemeWidget(
        "body", "车身底图", WidgetType.IMAGE, 0, 0, car.width, car.height,
        zIndex = 0, cornerRadius = 0f, imageFit = "fit",
    )

    /** Only custom skins use normalized, co-registered full-size bitmaps. */
    fun children(directory: File, source: ThemeWidget, modelId: String): List<ThemeWidget> =
        prepare(directory, source, modelId).first

    internal fun prepare(
        directory: File, source: ThemeWidget, modelId: String,
    ): Pair<List<ThemeWidget>, File?> {
        val skin = requireNotNull(source.carSkin) { "请选择车模节点" }
        if (skin.custom) {
            require(!skin.needsBody) { "请先选择自定义车身底图" }
            for (path in skin.paths) {
                require(directory.child(path).isFile) { "车模图片缺失 $path" }
            }
            return layers(skin, frame.copy(width = source.width, height = source.height), builtIn = false) to null
        }
        OriginalCarParts.layout(modelId) // Validate the model before allocating any files.
        require(directory.path.isNotBlank()) { "请先将车模保存到本地工程" }
        val folder = "assets/car/${UUID.randomUUID()}"
        val dir = directory.child(folder)
        require(dir.mkdirs()) { "无法创建车模素材目录" }
        try {
            return OriginalCarParts.create(directory, folder, modelId, source.width, source.height) to dir
        } catch (failure: Throwable) {
            dir.deleteRecursively()
            throw failure
        }
    }

    /** One image per part. A combination replaces just that part, in CarSkin's painter order. */
    internal fun layers(skin: CarSkin, rect: ThemeWidget, builtIn: Boolean): List<ThemeWidget> = buildList {
        val images = skin.images
        val parts = InstrumentSignals.body + InstrumentSignals.ambient
        val doorMasks = parts.filter { it.door }.associate { it.key to it.mask }
        // Prefer the most specific open-door set. Equal specificity follows the lower door mask.
        val variants = images.keys.asSequence().filter { '+' in it }
            .map { compound ->
                val mask = compound.split('+').drop(1).sumOf { doorMasks.getValue(it) }
                mask to compound
            }
            .sortedWith(compareByDescending<Pair<Int, String>> { it.first.countOneBits() }.thenBy { it.first })
            .groupBy({ it.second.substringBefore('+') }, { it.second })
        fun alternatives(key: String, required: List<String>): List<StateStyle> =
            variants[key].orEmpty().map { compound ->
                val conditions = required + compound.split('+').drop(1).map { "body:$it" }
                StateStyle(conditions, assetDark = images.getValue(compound))
            }
        fun addPart(key: String, label: String, fallback: String?, states: List<StateStyle>) {
            if (fallback == null && states.isEmpty()) return
            add(rect.copy(
                id = key, label = label, assetDark = fallback.orEmpty(),
                effects = if (states.isEmpty()) null else WidgetEffects(states = states, hideDefault = fallback == null),
            ))
        }
        addPart(CarSkin.BODY, "车身底图", images.getValue(CarSkin.BODY), alternatives(CarSkin.BODY, emptyList()))
        for (part in parts) {
            val key = part.key
            // The EQ100 light is hidden when the tailgate is open, also after conversion.
            val on = listOf(if (part == InstrumentSignals.ambient) "state:eq100_ambient" else "body:$key")
            if (part.door) {
                val closed = images["${key}_close"]
                val open = images["${key}_open"]
                // OEM rendering uses the neutral closed pose at disconnect. Custom skins show
                // just their body when the signal is missing, distinct from a valid zero frame.
                addPart(key, part.title, closed.takeIf { builtIn }, buildList {
                    if (open != null) add(StateStyle(on, assetDark = open))
                    if (!builtIn && closed != null) add(StateStyle(listOf("body_off:$key"), assetDark = closed))
                })
            } else {
                addPart(key, part.title, null, buildList {
                    addAll(alternatives(key, on))
                    images[key]?.let { add(StateStyle(on, assetDark = it)) }
                })
            }
        }
    }
}
