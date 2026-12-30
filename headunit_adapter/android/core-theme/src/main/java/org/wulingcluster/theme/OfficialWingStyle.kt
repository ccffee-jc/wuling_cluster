package org.wulingcluster.theme

/**
 * Optional per-widget presentation overrides for the official navigation wing components.
 *
 * Every option is opt-in through the theme widget's `params` JSON object. Missing, unknown, or
 * malformed parameters therefore keep the exact pre-existing appearance for all older themes.
 */
data class OfficialWingStyle(
    /** Draw P/R/N/D at the selected gear's size and weight; colour alone marks the selection. */
    val topBarGearUniform: Boolean = false,
    /** Keep the drive-mode label beside the gear strip. */
    val topBarShowDriveMode: Boolean = true,
    /** Draw the right-hand date with the same baseline, size and ink colour as the clock. */
    val topBarDateLikeClock: Boolean = false,
    /** Use the compact header and five-row lyric layout on the bay's music page only. */
    val bayFiveLineLyrics: Boolean = false,
    /** Render odometer, trip, EV range and fuel range as one evenly spaced row on NAV_ODO. */
    val odoShowEnergyRange: Boolean = false,
) {
    companion object {
        val DEFAULT = OfficialWingStyle()

        fun from(params: ThemeVisualParams): OfficialWingStyle = if (params.isEmpty) {
            DEFAULT
        } else {
            OfficialWingStyle(
                topBarGearUniform = params.bool("topBarGearUniform", false),
                topBarShowDriveMode = params.bool("topBarShowDriveMode", true),
                topBarDateLikeClock = params.bool("topBarDateLikeClock", false),
                bayFiveLineLyrics = params.bool("bayFiveLineLyrics", false),
                odoShowEnergyRange = params.bool("odoShowEnergyRange", false),
            )
        }
    }
}
