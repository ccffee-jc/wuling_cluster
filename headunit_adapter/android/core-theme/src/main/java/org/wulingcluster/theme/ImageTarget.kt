package org.wulingcluster.theme

/** Largest use across all pages, modes and widgets sharing a single image. */
internal class ImageTarget {
    private var width = 1
    private var height = 1
    private var carOnly = true

    fun include(w: Int, h: Int, carLayer: Boolean = false) {
        width = maxOf(width, w)
        height = maxOf(height, h)
        carOnly = carOnly && carLayer
    }

    // A 4x source must fit in the archive's decoded image budget to be worth probing.
    val needsBounds
        get() = carOnly || width.toLong() * height * 16 <= 8_388_608L

    fun sample(sourceWidth: Int, sourceHeight: Int): Int {
        if (sourceWidth.toLong() * sourceHeight < 512L * 512) return 1
        var scale = 1
        // Up to 14 aligned layers can be visible together. They always fit inside
        // the widget, so only the limiting axis needs to reach the display size.
        if (carOnly) {
            while (sourceWidth / scale >= width * 2 || sourceHeight / scale >= height * 2) scale *= 2
            return scale
        }
        // Keep at least twice the largest target on both axes, including crop mode.
        while (sourceWidth / scale >= width * 4 && sourceHeight / scale >= height * 4) scale *= 2
        return scale
    }
}

internal fun ThemeWidget.indexImageTargets(targets: MutableMap<String, ImageTarget>) {
    val styles = wallpaper?.styles.orEmpty()
    // State swaps and scale animations may occupy a larger area than the resting node.
    // Resolve this once on activation so the first frame does not decode a blurry fallback.
    val scale = effects?.motions?.firstOrNull { it.kind == EffectKind.SCALE }
        ?.let { maxOf(1f, it.from, it.to) } ?: 1f
    val maxWidth = maxOf(width, effects?.states?.maxOfOrNull { it.width ?: width } ?: width)
    val maxHeight = maxOf(height, effects?.states?.maxOfOrNull { it.height ?: height } ?: height)
    for (path in imagePaths().distinct()) {
        val target = targets.getOrPut(path) { ImageTarget() }
        target.include((maxWidth * scale).toInt(), (maxHeight * scale).toInt(),
            carLayer = carSkin != null && path != assetLight && path != assetDark)
        // Original-size centering must use the same pixels as the editor, even in a small panel.
        for (s in styles) {
            if (s.asset != path && s.poster != path) continue
            if (s.fit == "center") target.include(4096, 4096)
            else target.include((width * s.zoom).toInt(), (height * s.zoom).toInt())
        }
    }
}
