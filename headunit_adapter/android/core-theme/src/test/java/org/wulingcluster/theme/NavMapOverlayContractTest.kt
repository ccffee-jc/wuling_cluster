package org.wulingcluster.theme

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

class NavMapOverlayContractTest {

    @After
    fun tearDown() {
        NavMapOverlayHub.onInvalidate = null
        NavMapOverlayHub.clear()
        NavMapOverlayHub.setMode(NavMapOverlayHub.MODE_HEADING_UP)
    }

    @Test
    fun navMapComponentDefaultsAndRuntimeCompatibility() {
        val widget = ClusterComponent.NAV_MAP.create("nav_map_1", 1280, 480)
        assertEquals(ComponentGroup.NAV, ClusterComponent.NAV_MAP.group)
        assertEquals(420, widget.width)
        assertEquals(260, widget.height)
        assertEquals(104, widget.y)
        assertEquals(5, widget.zIndex)

        val speed = ThemeWidget(
            id = "speed",
            label = "车速",
            type = WidgetType.TEXT,
            x = 20,
            y = 20,
            width = 120,
            height = 60,
            binding = "speed_kmh",
            format = "%s",
            topSafety = true,
        )
        val pkg = ThemePackage(
            manifest = ThemeManifest(id = "dji_test", name = "DJI Test", width = 1280, height = 480),
            widgets = listOf(speed, widget),
        )
        assertTrue(pkg.usesNavigationWidgets)
        assertEquals(5, pkg.portableManifest().minRuntime)
    }

    @Test
    fun projectionWgs84ToGcj02AndMatchRoute() {
        val outside = NavMapProjection.wgs84ToGcj02(37.7749, -122.4194)
        assertEquals(37.7749, outside[0], 1e-6)
        assertEquals(-122.4194, outside[1], 1e-6)

        val inside = NavMapProjection.wgs84ToGcj02(31.2304, 121.4737)
        assertTrue(NavMapProjection.approxDistM(31.2304, 121.4737, inside[0], inside[1]) > 100.0)

        val latLons = doubleArrayOf(
            31.2300, 121.4700,
            31.2305, 121.4700,
            31.2310, 121.4700,
        )
        val dist01 = NavMapProjection.approxDistM(31.2300, 121.4700, 31.2305, 121.4700)
        val dist12 = NavMapProjection.approxDistM(31.2305, 121.4700, 31.2310, 121.4700)
        val route = NavMapRoute(
            pathId = 1L,
            latLons = latLons,
            ptPolyDistM = doubleArrayOf(0.0, dist01, dist01 + dist12),
            ptLinkIdx = intArrayOf(0, 0, 0),
            pointCount = 3,
            minLat = 31.2300,
            maxLat = 31.2310,
            minLon = 121.4700,
            maxLon = 121.4700,
            links = listOf(NavMapLink("测试路", 0, 3)),
            markers = emptyList(),
        )

        // 传入越界的 prevSegIdx 必须安全回退而不抛异常
        val onRoute = NavMapProjection.matchRoute(route, 31.23025, 121.47002, 10f, 0f, true, prevSegIdx = 99)
        assertNotNull(onRoute)
        assertTrue(onRoute!!.matched)
        assertTrue(onRoute.distToRouteM < 10.0)
        assertEquals(0, onRoute.segPtIdx)
        assertTrue(onRoute.lookAheadBearingDeg < 5f || onRoute.lookAheadBearingDeg > 355f)

        val offRoute = NavMapProjection.matchRoute(route, 31.23025, 121.4750, 10f)
        assertNotNull(offRoute)
        assertFalse(offRoute!!.matched)
    }

    @Test
    fun hubVersionAndLiveSceneDirtyTracking() {
        var invalidations = 0
        NavMapOverlayHub.onInvalidate = { invalidations++ }

        val widget = ClusterComponent.NAV_MAP.create("nav_map", 1280, 480)
        val speed = ThemeWidget(
            id = "speed",
            label = "车速",
            type = WidgetType.TEXT,
            x = 20,
            y = 20,
            width = 120,
            height = 60,
            binding = "speed_kmh",
            format = "%s",
            topSafety = true,
        )
        val pkg = ThemePackage(
            manifest = ThemeManifest(id = "scene_test", name = "Scene Test", width = 1280, height = 480),
            widgets = listOf(speed, widget),
        )
        val scene = LiveScene(pkg)
        val state = StandardVehicleState(speedKmh = 30)

        assertTrue(scene.update(state, now = 1_000L, reset = true))
        assertFalse(scene.update(state, now = 1_100L))

        val fix = NavMapFix(true, 31.23, 121.47, 8f, 90f, true, fixElapsedMs = 1_200L)
        assertTrue(fix.isFresh(nowElapsedMs = 16_200L))
        assertFalse(fix.isFresh(nowElapsedMs = 16_201L))

        NavMapOverlayHub.updateFix(fix)
        assertEquals(1, invalidations)
        assertTrue(scene.update(state, now = 1_200L))
        assertFalse(scene.update(state, now = 1_300L))
    }
}
