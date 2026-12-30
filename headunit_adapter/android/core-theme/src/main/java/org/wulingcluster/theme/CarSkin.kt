package org.wulingcluster.theme

import org.json.JSONObject
import org.wulingcluster.sdk.StandardVehicleState

/**
 * One CAR uses one coordinate space. Keys are also the filenames (without extension)
 * in a skin ZIP. Door positions always come from the same dictionary as Visibility.
 */
class CarSkin private constructor(val custom: Boolean, val images: Map<String, String>) {
    val needsBody get() = custom && BODY !in images
    val paths = images.values.distinct()

    fun withSource(custom: Boolean) = CarSkin(custom, images)

    internal fun checkCanvas(size: (String) -> Pair<Int, Int>) {
        if (paths.size < 2) return
        val canvas = size(images[BODY] ?: paths.first())
        for ((slot, path) in images) {
            require(size(path) == canvas) { "${label(slot)}的画布须为 ${canvas.first} × ${canvas.second}" }
        }
    }

    fun withImage(key: String, path: String?): CarSkin {
        val slot = canonicalKey(key)
        return of(if (path == null) images - slot else images + (slot to path))
    }

    /** Keep other visual parameters when editing a CAR originally authored by another tool. */
    fun params(previous: String = ""): String {
        val json = if (previous.trimStart().startsWith("{")) JSONObject(previous) else JSONObject()
        json.put("source", if (custom) "custom" else "builtin")
        json.remove(BODY)
        images[BODY]?.let { json.put(BODY, it) }
        val doors = JSONObject()
        val lights = JSONObject()
        val combinations = JSONObject()
        for (door in doorNames.keys) {
            val pair = JSONObject()
            for (state in listOf("open", "close")) {
                images["${door}_$state"]?.let { pair.put(state, it) }
            }
            if (pair.length() != 0) doors.put(door, pair)
        }
        for ((key, path) in images) {
            if (key in lightNames) lights.put(key, path)
            if ('+' in key) combinations.put(key, path)
        }
        for ((key, value) in listOf("doors" to doors, "lights" to lights, "combinations" to combinations)) {
            if (value.length() == 0) json.remove(key) else json.put(key, value)
        }
        return json.toString()
    }

    private class Alternative(val doors: Int, val path: String)

    private class Layer(
        val mask: Int, val active: Boolean, val normal: String?, val alternatives: List<Alternative>,
    ) {
        fun select(word: Int?): String? {
            // Only the neutral body can be shown when signals are unavailable.
            if (word == null) return if (mask == 0) normal else null
            if (mask != 0 && (word and mask != 0) != active) return null
            if (mask == NavCarSignals.AMBIENT && word and NavCarSignals.TAIL != 0) return null
            for (i in alternatives.indices) {
                val rule = alternatives[i]
                if (word and rule.doors == rule.doors) return rule.path
            }
            return normal
        }
    }

    // Compile once, in painter's order. A matching combination replaces just one layer.
    private val layers = buildList {
        if (!custom || BODY !in images) return@buildList
        val rules = images.filterKeys { '+' in it }.entries.groupBy { it.key.substringBefore('+') }
        fun addLayer(key: String, mask: Int, active: Boolean = true) {
            val normal = images[key]
            val options = rules[key].orEmpty()
            if (normal == null && options.isEmpty()) return
            val alternatives = options.map { (compound, path) ->
                val bits = compound.split('+').drop(1).fold(0) { bits, name ->
                    bits or doorMasks.getValue(name)
                }
                Alternative(bits, path)
            }.sortedWith(compareByDescending<Alternative> { it.doors.countOneBits() }.thenBy { it.doors })
            add(Layer(mask, active, normal, alternatives))
        }
        addLayer(BODY, 0)
        for (part in InstrumentSignals.body) {
            if (part.door) {
                addLayer(part.key + "_close", part.mask, false)
                addLayer(part.key + "_open", part.mask)
            } else addLayer(part.key, part.mask)
        }
        addLayer(InstrumentSignals.ambient.key, InstrumentSignals.ambient.mask)
    }

    internal val layerCount get() = layers.size

    internal fun imageAt(index: Int, word: Int?) = layers[index].select(word)

    internal inline fun forEachImage(state: StandardVehicleState, visit: (String) -> Unit) {
        val word = state.validBodyWord()
        for (i in 0 until layerCount) imageAt(i, word)?.let(visit)
    }

    internal fun changed(a: StandardVehicleState, b: StandardVehicleState): Boolean {
        val before = a.validBodyWord()
        val after = b.validBodyWord()
        if (before == after) return false
        for (i in layers.indices) {
            val layer = layers[i]
            if (layer.select(before) != layer.select(after)) return true
        }
        return false
    }

    companion object {
        const val BODY = "body"
        private val builtIn = CarSkin(false, emptyMap())
        private val doors = InstrumentSignals.body.filter { it.door }
        private val doorMasks = doors.associate { it.key to it.mask }
        val doorNames = doors.associate { it.key to it.title }
        private val commonLights = InstrumentSignals.body.filterNot { it.door }.associate { it.key to it.title }
        val lightNames = commonLights + (InstrumentSignals.ambient.key to InstrumentSignals.ambient.title)
        val baseNames = buildMap {
            put(BODY, "车身底图")
            for ((key, name) in doorNames) {
                put(key + "_close", name + "关闭")
                put(key + "_open", name + "打开")
            }
            putAll(commonLights)
        }

        fun label(key: String): String = baseNames[key] ?: lightNames[key] ?: key.split('+').mapIndexed { i, part ->
            if (i == 0) lightNames[part] ?: baseNames.getValue(part) else doorNames.getValue(part) + "打开"
        }.joinToString(" + ")

        /** A combination may specify any nonempty subset of the five open doors. */
        internal fun canonicalKey(key: String): String {
            if (key in baseNames || key in lightNames) return key
            val parts = key.split('+')
            val open = parts.drop(1)
            require((parts.first() == BODY || parts.first() in lightNames) &&
                open.isNotEmpty() && open.size <= doors.size && open.all { it in doorNames } &&
                open.distinct().size == open.size) { "无法识别车模图层 $key" }
            return parts.first() + "+" + doorNames.keys.filter { it in open }.joinToString("+")
        }

        internal fun of(images: Map<String, String>, custom: Boolean = true): CarSkin {
            val paths = linkedMapOf<String, String>()
            for ((key, path) in images) {
                require(path.startsWith("assets/") && path.length <= 256 && '\\' !in path &&
                    path.split('/').none { it.isBlank() || it == "." || it == ".." } &&
                    path.substringAfterLast('.').lowercase() in themeImageExtensions
                ) { "车模图片路径无效 $key" }
                require(paths.put(canonicalKey(key), path) == null) { "车模图层重复 $key" }
            }
            return CarSkin(custom, paths)
        }

        internal fun parse(raw: String): CarSkin {
            if (!raw.trimStart().startsWith("{")) return builtIn
            val json = JSONObject(raw)
            if (!json.has("source")) return builtIn
            val source = json.getString("source")
            require(source == "custom" || source == "builtin") { "未知车模来源 $source" }
            val paths = linkedMapOf<String, String>()
            fun read(obj: JSONObject, key: String, slot: String = key) {
                val path = obj.get(key)
                require(path is String) { "车模图片应为路径 $slot" }
                paths[slot] = path
            }
            if (json.has(BODY)) read(json, BODY)
            if (json.has("doors")) {
                val doors = json.getJSONObject("doors")
                for (key in doors.keys()) {
                    require(key in doorNames) { "未知车门 $key" }
                    val pair = doors.getJSONObject(key)
                    for (state in pair.keys()) {
                        require(state == "open" || state == "close") { "未知车门状态 $state" }
                        read(pair, state, "${key}_$state")
                    }
                }
            }
            if (json.has("lights")) {
                val lights = json.getJSONObject("lights")
                for (key in lights.keys()) {
                    require(key in lightNames) { "未知车灯 $key" }
                    read(lights, key)
                }
            }
            if (json.has("combinations")) {
                val combos = json.getJSONObject("combinations")
                for (key in combos.keys()) {
                    require('+' in key) { "组合图缺少开门条件 $key" }
                    read(combos, key)
                }
            }
            return of(paths, source == "custom")
        }
    }
}
