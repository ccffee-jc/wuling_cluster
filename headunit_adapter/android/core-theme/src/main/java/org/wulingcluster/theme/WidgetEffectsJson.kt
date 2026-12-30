package org.wulingcluster.theme

import org.json.JSONArray
import org.json.JSONObject

internal fun WidgetEffects.toJson() = JSONObject().apply {
    shape?.let { put("shape", it.toJson()) }
    if (states.isNotEmpty()) put("states", JSONArray().apply { states.forEach { put(it.toJson()) } })
    if (motions.isNotEmpty()) put("motions", JSONArray().apply { motions.forEach { put(it.toJson()) } })
    if (pivotX != .5f) put("pivotX", pivotX)
    if (pivotY != .5f) put("pivotY", pivotY)
    if (hideDefault) put("hideDefault", true)
    if (mirrorX) put("mirrorX", true)
    if (mirrorY) put("mirrorY", true)
    if (clipCorners) put("clipCorners", true)
    shadow?.let {
        put("shadow", JSONObject().put("colorDark", it.colorDark).put("colorLight", it.colorLight)
            .put("dx", it.dx).put("dy", it.dy).put("blur", it.blur))
    }
}

private fun ShapeStyle.toJson() = JSONObject().apply {
    if (kind != EffectShape.RECT) put("kind", kind.name)
    if (points.isNotEmpty()) put("points", JSONArray().apply { points.forEach { put(it) } })
    if (!filled) put("filled", false)
    if (count != 11) put("count", count)
    if (majorEvery != 5) put("majorEvery", majorEvery)
    if (length != 10f) put("length", length)
    if (gap != 3f) put("gap", gap)
}

private fun StateStyle.toJson() = JSONObject().apply {
    if (conditions.isNotEmpty()) put("conditions", JSONArray().apply { conditions.forEach { put(it) } })
    if (assetDark.isNotEmpty()) put("assetDark", assetDark)
    if (assetLight.isNotEmpty()) put("assetLight", assetLight)
    if (colorDark.isNotEmpty()) put("colorDark", colorDark)
    if (colorLight.isNotEmpty()) put("colorLight", colorLight)
    if (dx != 0) put("dx", dx)
    if (dy != 0) put("dy", dy)
    width?.let { put("width", it) }
    height?.let { put("height", it) }
    opacity?.let { put("opacity", it) }
    fontSize?.let { put("fontSize", it) }
    if (hidden) put("hidden", true)
    if (blinkMs != 0) put("blinkMs", blinkMs)
    format?.let { put("format", it) }
}

private fun WidgetMotion.toJson() = JSONObject().apply {
    put("kind", kind.name)
    if (source.isNotEmpty()) put("source", Signals.wire(source))
    if (inputMin != 0f) put("inputMin", inputMin)
    if (inputMax != 100f) put("inputMax", inputMax)
    if (from != 0f) put("from", from)
    if (to != 100f) put("to", to)
    if (durationMs != 0) put("durationMs", durationMs)
    if (smoothingMs != 0) put("smoothingMs", smoothingMs)
}

// JSONObject's coercing getters accept strings, nulls and truncated integers on Android.
// Only absent properties get a default. Validate shape/behavior applicability in Scene.
private fun invalid(key: String): Nothing = throw IllegalArgumentException("主题效果字段无效：$key")

private fun JSONObject.checkFields(fields: Set<String>) {
    for (key in keys()) if (key !in fields) invalid(key)
}

private inline fun <reified T> JSONObject.field(key: String): T? =
    if (!has(key)) null else opt(key) as? T ?: invalid(key)

private fun JSONObject.intField(key: String): Int? =
    field<Number>(key)?.let { it.toString().toIntOrNull() ?: invalid(key) }

private fun Number.finiteFloat(key: String) = toFloat().takeIf { it.isFinite() } ?: invalid(key)

private fun JSONObject.floatField(key: String): Float? = field<Number>(key)?.finiteFloat(key)

private inline fun <reified T, R> JSONObject.items(key: String, limit: Int, decode: (T) -> R): List<R> {
    val array = field<JSONArray>(key) ?: return emptyList()
    require(array.length() <= limit) { "主题效果数组过长：$key" }
    return List(array.length()) { decode(array.opt(it) as? T ?: invalid(key)) }
}

private val effectKeys = setOf("shape", "states", "motions", "pivotX", "pivotY", "hideDefault",
    "mirrorX", "mirrorY", "clipCorners", "shadow")
private val shadowKeys = setOf("colorDark", "colorLight", "dx", "dy", "blur")
private val shapeKeys = setOf("kind", "points", "filled", "count", "majorEvery", "length", "gap")
private val stateKeys = setOf(
    "conditions", "assetDark", "assetLight", "colorDark", "colorLight", "dx", "dy", "width",
    "height", "opacity", "fontSize", "hidden", "format", "blinkMs",
)
private val motionKeys = setOf("kind", "source", "inputMin", "inputMax", "from", "to", "durationMs", "smoothingMs")

internal fun parseWidgetEffects(o: JSONObject): WidgetEffects {
    o.checkFields(effectKeys)
    return WidgetEffects(
        shape = o.field<JSONObject>("shape")?.let(::parseShape),
        states = o.items("states", 64, ::parseState),
        motions = o.items("motions", 7, ::parseMotion),
        pivotX = o.floatField("pivotX") ?: .5f,
        pivotY = o.floatField("pivotY") ?: .5f,
        hideDefault = o.field<Boolean>("hideDefault") ?: false,
        mirrorX = o.field<Boolean>("mirrorX") ?: false,
        mirrorY = o.field<Boolean>("mirrorY") ?: false,
        clipCorners = o.field<Boolean>("clipCorners") ?: false,
        shadow = o.field<JSONObject>("shadow")?.let {
            it.checkFields(shadowKeys)
            WidgetShadow(
                colorDark = it.field<String>("colorDark") ?: "#80000000",
                colorLight = it.field<String>("colorLight") ?: "#60000000",
                dx = it.floatField("dx") ?: 2f,
                dy = it.floatField("dy") ?: 3f,
                blur = it.floatField("blur") ?: 4f,
            )
        },
    )
}

private fun parseShape(o: JSONObject): ShapeStyle {
    o.checkFields(shapeKeys)
    return ShapeStyle(
        kind = EffectShape.valueOf(o.field<String>("kind") ?: "RECT"),
        points = o.items("points", 256) { x: Number -> x.finiteFloat("points") },
        filled = o.field<Boolean>("filled") ?: true,
        count = o.intField("count") ?: 11,
        majorEvery = o.intField("majorEvery") ?: 5,
        length = o.floatField("length") ?: 10f,
        gap = o.floatField("gap") ?: 3f,
    )
}

private fun parseState(o: JSONObject): StateStyle {
    o.checkFields(stateKeys)
    return StateStyle(
        conditions = o.items("conditions", 16) { s: String -> s },
        assetDark = o.field<String>("assetDark").orEmpty(),
        assetLight = o.field<String>("assetLight").orEmpty(),
        colorDark = o.field<String>("colorDark").orEmpty(),
        colorLight = o.field<String>("colorLight").orEmpty(),
        dx = o.intField("dx") ?: 0,
        dy = o.intField("dy") ?: 0,
        width = o.intField("width"),
        height = o.intField("height"),
        opacity = o.intField("opacity"),
        fontSize = o.floatField("fontSize"),
        hidden = o.field<Boolean>("hidden") ?: false,
        blinkMs = o.intField("blinkMs") ?: 0,
        format = o.field<String>("format"),
    )
}

private fun parseMotion(o: JSONObject): WidgetMotion {
    o.checkFields(motionKeys)
    return WidgetMotion(
        kind = EffectKind.valueOf(o.field<String>("kind") ?: invalid("kind")),
        source = o.field<String>("source")?.let(Signals::legacy).orEmpty(),
        inputMin = o.floatField("inputMin") ?: 0f,
        inputMax = o.floatField("inputMax") ?: 100f,
        from = o.floatField("from") ?: 0f,
        to = o.floatField("to") ?: 100f,
        durationMs = o.intField("durationMs") ?: 0,
        smoothingMs = o.intField("smoothingMs") ?: 0,
    )
}
