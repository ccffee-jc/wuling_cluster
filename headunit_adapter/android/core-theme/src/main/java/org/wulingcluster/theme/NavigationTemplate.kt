package org.wulingcluster.theme

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavConnectionState
import org.wulingcluster.theme.ClusterComponent.*

internal val ThemeWidget.isFooterText: Boolean
    get() = type == WidgetType.TEXT && params.isNotEmpty() && paramsValue.bool("navFooter", false)

/** The same named regions are used by the editable children and the original canvas. */
internal object NavigationPart {
    const val STANDBY = "native.nav.standby"
    const val CONNECTION = "native.nav.connection"
    const val COMPACT_TURN = "native.nav.compactTurn"
    const val NEXT_TURN = "native.nav.nextTurn"
    const val CRUISE_LIGHTS = "native.nav.cruiseLights"
    const val CRUISE_LIGHTS_ONLY = "native.nav.cruiseLightsOnly"
    const val FOOTER = "native.nav.footer"
    const val EVENTS = "native.nav.events"
    // Avoid clipping the service icon stroke and event chip's antialiased corners
    // exactly on their outer edges on older Android software canvases.
    const val INSET = 2

    fun connectionHint(snap: ClusterNavSnapshot): String = when (snap.diagnostics.connectionState) {
        NavConnectionState.READY -> ""
        NavConnectionState.BINDING, NavConnectionState.REGISTERING -> "正在连接高德导航"
        NavConnectionState.BACKOFF -> snap.diagnostics.lastError.ifBlank { "导航连接恢复中" }
        NavConnectionState.STOPPED -> "等待高德导航连接"
    }
}

internal fun navigationTemplate() = ComponentAssets.children(NAVIGATION)
