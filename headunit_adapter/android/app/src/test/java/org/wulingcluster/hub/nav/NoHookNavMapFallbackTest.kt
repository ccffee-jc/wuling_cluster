package org.wulingcluster.hub.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class NoHookNavMapFallbackTest {

    @Test
    fun isLiveSourceFresh_respectsUnsetAndWindow() {
        assertFalse(NoHookNavMapFallbackLogic.isLiveSourceFresh(0L, 10_000L, 8_000L))
        assertTrue(NoHookNavMapFallbackLogic.isLiveSourceFresh(5_000L, 12_999L, 8_000L))
        assertFalse(NoHookNavMapFallbackLogic.isLiveSourceFresh(5_000L, 13_000L, 8_000L))
        assertFalse(NoHookNavMapFallbackLogic.isLiveSourceFresh(15_000L, 10_000L, 8_000L))
    }

    @Test
    fun isOffRoute_rejectsUnmatchedOrFarFix() {
        assertTrue(NoHookNavMapFallbackLogic.isOffRoute(matched = false, distToRouteM = 1.0))
        assertFalse(NoHookNavMapFallbackLogic.isOffRoute(matched = true, distToRouteM = 120.0))
        assertTrue(NoHookNavMapFallbackLogic.isOffRoute(matched = true, distToRouteM = 120.1))
    }

    @Test
    fun mapBreakRuleSubTypeToCameraType_matchesAutoSdkContract() {
        assertEquals(-1, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(0))
        assertEquals(-1, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(-3))
        assertEquals(0, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(7))   // 超速抓拍 -> Speed
        assertEquals(2, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(10))  // 闯红灯 -> Red
        assertEquals(6, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(18))  // 非机动道 -> Bicycle
        assertEquals(4, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(19))  // 公交车道 -> Bus
        assertEquals(5, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(20))  // 应急车道 -> Emergency
        assertEquals(10, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(22)) // 流动测速 -> Mobile
        assertEquals(8, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(25))  // 区间起点 -> Start
        assertEquals(9, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(26))  // 区间终点 -> End
        assertEquals(7, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(27))  // 区间测速 -> Interval
        assertEquals(3, NoHookNavMapFallbackLogic.mapBreakRuleSubTypeToCameraType(17))  // 违停抓拍 -> Violation
    }

    @Test
    fun formatEtaText_handlesSameDayMidnightAndNonPositive() {
        val tz = TimeZone.getTimeZone("GMT+8")
        val base = Calendar.getInstance(tz).apply {
            set(2027, Calendar.JANUARY, 1, 23, 50, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        assertEquals("", NoHookNavMapFallbackLogic.formatEtaText(0, base, tz))
        assertEquals("", NoHookNavMapFallbackLogic.formatEtaText(-10, base, tz))
        assertEquals("23:55", NoHookNavMapFallbackLogic.formatEtaText(300, base, tz))
        assertEquals("次日00:20", NoHookNavMapFallbackLogic.formatEtaText(1800, base, tz))
    }
}
