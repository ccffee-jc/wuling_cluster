package org.wulingcluster.theme

/** Keep an independent baseline for the original Canvas implementations. A terminal
 * native leaf skips static expansion and uses the original instrument's fallback paint.
 * Only for single, default instruments. Do not override a specialised visual. */
internal fun ThemePackage.originalInstrument(): ThemePackage {
    val item = widgets.single()
    check(item.component != null && item.visual.isBlank())
    return copy(widgets = listOf(item.copy(visual = "native.reference"))).also {
        check(it.renderLayout === it)
    }
}
