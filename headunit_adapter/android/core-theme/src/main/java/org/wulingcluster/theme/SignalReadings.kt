package org.wulingcluster.theme

import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

/** One read-only snapshot for the inspector. Never decode a cover or alter the active scene. */
object SignalReadings {
    data class Reading(val id: String, val title: String, val numeric: Boolean, val value: String?)
    private val labels by lazy {
        Signals.names.keys.associateWith { ThemeWidget("sample", "", WidgetType.TEXT, 0, 0, 1, 1, binding = it) }
    }

    fun sample(
        vehicle: StandardVehicleState, nav: ClusterNavSnapshot, music: L31MusicRenderState?,
        now: Long, keys: Collection<String>, prefs: L31VisualPrefs = L31VisualPrefs(),
    ): List<Reading> {
        val frame = BindingFrame.current
        val media = ThemeMediaState.current
        return try {
            val runtime = if (keys.any { it.isRuntimeBinding }) RuntimeBindings.sample() else emptyMap()
            val bay = if (keys.any { it.isBayBinding }) L31AuroraWingLogic.selectedBay(vehicle, prefs, music) else null
            ThemeMediaState.current = ThemeMediaState.empty
            if (music != null && keys.any { it.isMediaBinding }) ThemeMediaState.update(music, now, copyCover = false)
            BindingFrame.current = BindingFrame(nav, now, music, runtime, bay, AlertSnapshot.read(vehicle),
                ThemeMediaState.current.lyrics)
            keys.mapNotNull { id ->
                val key = Signals.legacy(id)
                val label = labels[key] ?: return@mapNotNull null
                Reading(Signals.wire(key), Signals.names.getValue(key), key in Signals.numericKeys,
                    if (Signals.present(key, vehicle)) resolveBindingText(label, vehicle) else null)
            }
        } finally {
            BindingFrame.current = frame
            ThemeMediaState.current = media
        }
    }
}
