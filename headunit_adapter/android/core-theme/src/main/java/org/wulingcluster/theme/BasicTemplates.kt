package org.wulingcluster.theme

/** Visual contracts retained by the generic renderer and existing shared themes. */
internal object BasicTemplates {
    val kinds get() = ComponentAssets.kinds("basic")
    const val COVER_TONE = "native.music.cover"
    const val PROGRESS_FILL = "native.progress.fill"
    const val NAV_DISTANCE = "native.nav.distance"
    const val NAV_ETA = "native.nav.eta"
    const val BEAT_BAR = "native.music.bar"
    const val SYNCED_LYRIC = "native.music.lyric"
    const val LIMIT_LABEL = "native.nav.limitLabel"
    const val LIMIT_RIM = "native.nav.limitRim"
    const val LIMIT_FACE = "native.nav.limitFace"

    fun variant(node: ThemeWidget): String = when {
        node.isCompactLimit -> "compact"
        node.visual == NavigationPart.FOOTER && (node.component == ClusterComponent.NAV_TRIP ||
            node.component == ClusterComponent.NAV_SERVICE) -> "footer"
        else -> "layout"
    }

    fun children(kind: ClusterComponent, original: ThemeWidget? = null): List<ThemeWidget> {
        val nodes = ComponentAssets.children(kind, original?.let(::variant) ?: "layout")
        val targets = ComponentAssets.accents(kind)
        if (original == null || targets.isEmpty()) return nodes
        return nodes.map { item ->
            if (item.id !in targets) item else item.copy(
                colorDark = original.accentColor, colorLight = original.accentColor,
                modeTint = original.modeTint, accentColor = original.accentColor,
            )
        }
    }
}
