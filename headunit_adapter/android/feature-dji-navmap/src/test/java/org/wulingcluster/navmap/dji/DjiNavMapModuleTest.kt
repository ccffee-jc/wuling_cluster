package org.wulingcluster.navmap.dji

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.ClusterNavSnapshot
import org.wulingcluster.sdk.NavDiagnostics
import org.wulingcluster.sdk.NavMode
import org.wulingcluster.theme.NavMapProjection
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class DjiNavMapModuleTest {

    @Test
    fun eligibilityChecksInstalledAppAndSourceIsolationWithoutModelHardcoding() {
        val installed = DjiNavMapEligibility.PackageAvailability { it == DjiNavMapEligibility.DJI_AUTOIVI_PACKAGE }
        val absent = DjiNavMapEligibility.PackageAvailability { false }
        assertTrue(DjiNavMapEligibility.isDjiAppAvailable(installed))
        assertFalse(DjiNavMapEligibility.isDjiAppAvailable(absent))

        val oemNav = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            diagnostics = NavDiagnostics(aidlBound = false, oemAidlBound = true),
        )
        assertTrue(DjiNavMapEligibility.shouldConsumeRouteForSnapshot(oemNav))

        val broadcastNav = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            diagnostics = NavDiagnostics(aidlBound = false, oemAidlBound = false),
        )
        assertTrue(DjiNavMapEligibility.shouldConsumeRouteForSnapshot(broadcastNav))

        // 仅第三方独立高德 AIDL 活跃时，不消费大疆路线文件
        val standaloneAmap = ClusterNavSnapshot(
            mode = NavMode.NAVIGATING,
            diagnostics = NavDiagnostics(aidlBound = true, oemAidlBound = false),
        )
        assertFalse(DjiNavMapEligibility.shouldConsumeRouteForSnapshot(standaloneAmap))

        assertFalse(DjiNavMapEligibility.shouldConsumeRouteForSnapshot(oemNav.copy(mode = NavMode.CRUISE)))
        assertFalse(DjiNavMapEligibility.shouldConsumeRouteForSnapshot(oemNav.copy(isSimulation = true)))
        assertFalse(DjiNavMapEligibility.shouldConsumeRouteForSnapshot(oemNav.copy(isDemo = true)))

        val now = 1_700_000_000_000L
        assertTrue(DjiNavMapEligibility.isRouteFileFresh(now - 60_000L, now))
        assertFalse(DjiNavMapEligibility.isRouteFileFresh(0L, now))
        assertFalse(DjiNavMapEligibility.isRouteFileFresh(now - DjiNavMapEligibility.MAX_ROUTE_FILE_AGE_MS - 1L, now))
    }

    @Test
    fun parserParsesValidProtoAndClampsMarkerDistance() {
        val bytes = buildSampleRouteProto(
            protoId = DjiGlobalRouteParser.EXPECTED_PROTO_ID,
            checkCode = DjiGlobalRouteParser.EXPECTED_CHECK_CODE,
            pathId = 42L,
            linkLen = 200,
            linkName = "234县道",
            markerDistInLink = 999, // 超出 linkLen 时应被截断到 linkLen=200
        )
        val route = DjiGlobalRouteParser.parse(bytes, modifiedMs = 12345L, fileLen = bytes.size.toLong())
        assertNotNull(route)
        assertEquals(42L, route!!.pathId)
        assertEquals(2, route.pointCount)
        assertEquals(1, route.links.size)
        assertEquals("234县道", route.links[0].name)
        assertEquals(1, route.markers.size)
        assertEquals(200.0, route.markers[0].routeDistM, 1e-6)
        assertEquals("超速抓拍", route.markers[0].label)
        assertTrue(route.markers[0].isSpeedCamera)
    }

    @Test
    fun parserRejectsMissingHeaderAndMalformedLengthOverflow() {
        // 缺少 protoId / checkCode 的截断报文必须拒绝
        val missingHeader = buildSampleRouteProto(
            protoId = 0L,
            checkCode = 0L,
            pathId = 1L,
            linkLen = 100,
            linkName = "测试路",
            markerDistInLink = 10,
        )
        assertNull(DjiGlobalRouteParser.parse(missingHeader))

        // 构造超大 varint 长度（0x7FFFFFFF）的恶意截断报文，不应抛异常或整型溢出
        val malformed = ByteArrayOutputStream().apply {
            writeVarint((6L shl 3) or 2L) // step field, wire type 2
            writeVarint(0x7FFFFFFFL)
            write(byteArrayOf(1, 2, 3))
        }.toByteArray()
        assertNull(DjiGlobalRouteParser.parse(malformed))
    }

    @Test
    fun routeFileReaderHandlesAbsentStaleUpdatedAndUnchanged() {
        val tmp = File.createTempFile("dji_route_test_", ".bin")
        try {
            assertTrue(tmp.delete())
            val reader = DjiGlobalRouteParser.RouteFileReader(tmp)
            assertEquals(DjiGlobalRouteParser.PollStatus.ABSENT, reader.poll().status)

            val payload = buildSampleRouteProto(
                protoId = DjiGlobalRouteParser.EXPECTED_PROTO_ID,
                checkCode = DjiGlobalRouteParser.EXPECTED_CHECK_CODE,
                pathId = 7L,
                linkLen = 150,
                linkName = "云海大道",
                markerDistInLink = 50,
            )
            tmp.writeBytes(payload)
            val now = System.currentTimeMillis()
            tmp.setLastModified(now - DjiNavMapEligibility.MAX_ROUTE_FILE_AGE_MS - 10_000L)
            assertEquals(DjiGlobalRouteParser.PollStatus.STALE, reader.poll(now).status)

            tmp.setLastModified(now - 5_000L)
            val first = reader.poll(now)
            assertEquals(DjiGlobalRouteParser.PollStatus.UPDATED, first.status)
            assertNotNull(first.route)

            val second = reader.poll(now + 2_000L)
            assertEquals(DjiGlobalRouteParser.PollStatus.UNCHANGED, second.status)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun tileMemCacheStrictlyExceedsMaxFrameTileBudget() {
        assertTrue(
            "MAX_MEM_TILES must exceed MAX_FRAME_TILES to prevent LRU redraw thrashing",
            AmapKeyedTileProvider.MAX_MEM_TILES > NavMapProjection.MAX_FRAME_TILES,
        )
    }

    private fun buildSampleRouteProto(
        protoId: Long,
        checkCode: Long,
        pathId: Long,
        linkLen: Int,
        linkName: String,
        markerDistInLink: Int,
    ): ByteArray {
        val pt1 = encodeGps(31.2300, 121.4700)
        val pt2 = encodeGps(31.2310, 121.4710)
        val cam = ByteArrayOutputStream().apply {
            writeVarint((1L shl 3) or 0L); writeVarint(markerDistInLink.toLong())
            writeVarint((2L shl 3) or 0L); writeVarint(7L) // 超速抓拍
            writeVarint((3L shl 3) or 0L); writeVarint(80L)
            val gp = encodeGps(31.2305, 121.4705)
            writeVarint((5L shl 3) or 2L); writeVarint(gp.size.toLong()); write(gp)
        }.toByteArray()

        val link = ByteArrayOutputStream().apply {
            writeVarint((2L shl 3) or 0L); writeVarint(linkLen.toLong())
            val nameBytes = linkName.toByteArray(StandardCharsets.UTF_8)
            writeVarint((6L shl 3) or 2L); writeVarint(nameBytes.size.toLong()); write(nameBytes)
            writeVarint((17L shl 3) or 2L); writeVarint(pt1.size.toLong()); write(pt1)
            writeVarint((17L shl 3) or 2L); writeVarint(pt2.size.toLong()); write(pt2)
            writeVarint((19L shl 3) or 2L); writeVarint(cam.size.toLong()); write(cam)
        }.toByteArray()

        val step = ByteArrayOutputStream().apply {
            writeVarint((2L shl 3) or 0L); writeVarint(linkLen.toLong())
            writeVarint((8L shl 3) or 2L); writeVarint(link.size.toLong()); write(link)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            if (protoId != 0L) {
                writeVarint((1L shl 3) or 0L); writeVarint(protoId)
            }
            writeVarint((2L shl 3) or 0L); writeVarint(pathId)
            writeVarint((6L shl 3) or 2L); writeVarint(step.size.toLong()); write(step)
            if (checkCode != 0L) {
                writeVarint((9L shl 3) or 0L); writeVarint(checkCode)
            }
        }.toByteArray()
    }

    private fun encodeGps(lat: Double, lon: Double): ByteArray = ByteArrayOutputStream().apply {
        writeVarint((1L shl 3) or 1L); writeDoubleLe(lat)
        writeVarint((2L shl 3) or 1L); writeDoubleLe(lon)
    }.toByteArray()

    private fun ByteArrayOutputStream.writeVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                write(v.toInt())
                return
            }
            write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
    }

    private fun ByteArrayOutputStream.writeDoubleLe(value: Double) {
        val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array()
        write(buf)
    }
}
