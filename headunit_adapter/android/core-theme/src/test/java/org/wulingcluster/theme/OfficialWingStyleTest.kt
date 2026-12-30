package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialWingStyleTest {
    @Test
    fun missingOrMalformedParamsKeepLegacyAppearance() {
        assertEquals(OfficialWingStyle.DEFAULT, OfficialWingStyle.from(ThemeVisualParams("")))
        assertEquals(OfficialWingStyle.DEFAULT, OfficialWingStyle.from(ThemeVisualParams("not-json")))
        assertEquals(OfficialWingStyle.DEFAULT, OfficialWingStyle.from(ThemeVisualParams("{}")))
    }

    @Test
    fun topBarOverridesAreIndependentAndOptIn() {
        val style = OfficialWingStyle.from(
            ThemeVisualParams("""{"topBarGearUniform":true,"topBarShowDriveMode":false}""")
        )
        assertTrue(style.topBarGearUniform)
        assertFalse(style.topBarShowDriveMode)
        assertFalse(style.topBarDateLikeClock)
        assertFalse(style.bayFiveLineLyrics)
    }

    @Test
    fun dateAndFiveLineOverridesParseFromThemeParams() {
        val topBar = OfficialWingStyle.from(
            ThemeVisualParams("""{"topBarDateLikeClock":true,"topBarShowDriveMode":false}""")
        )
        assertFalse(topBar.topBarShowDriveMode)
        assertTrue(topBar.topBarDateLikeClock)
        assertFalse(topBar.bayFiveLineLyrics)

        val bay = OfficialWingStyle.from(ThemeVisualParams("""{"bayFiveLineLyrics":true}"""))
        assertTrue(bay.bayFiveLineLyrics)
        assertFalse(bay.topBarGearUniform)

        val odometer = OfficialWingStyle.from(ThemeVisualParams("""{"odoShowEnergyRange":true}"""))
        assertTrue(odometer.odoShowEnergyRange)
        assertFalse(odometer.bayFiveLineLyrics)
    }
}
