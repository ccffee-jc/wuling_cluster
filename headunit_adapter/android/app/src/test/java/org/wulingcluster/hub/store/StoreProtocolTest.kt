package org.wulingcluster.hub.store

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreProtocolTest {
    private fun release() = JSONObject(
        """{
            "id":"v1", "version":"1.2.3", "models":["F510C","F510S"],
            "schemaVersion":2,"minRuntime":3,"minAppVersionCode":10002,
            "minAppVersionName":"1.0.2","size":30000,"changeLog":"新增导航",
            "hasDay":true,"hasNight":true,"publishedAt":"2026-12-30T05:10:00Z"
        }"""
    ).put("sha256", "ab".repeat(32))

    @Test fun sourceIsCanonicalAndDebugHttpIsRestrictedToReverse() {
        assertEquals("https://theme.example.com/feeds/one", canonicalSource(" HTTPS://Theme.Example.com:443/feeds/one/ ", false))
        assertEquals("http://127.0.0.1:8000", canonicalSource("http://127.0.0.1:8000/", true))
        assertTrue(runCatching { canonicalSource("http://127.0.0.1:8000", false) }.isFailure)
        for (address in listOf("", "ftp://site.com", "http://site.com", "https://site.com?a=1",
                "https://site.com/a#b", "https://user@site.com", "https://site.com/../folder",
                "https://site.com:65536", "https://example.com/hello%20world")) {
            assertTrue(address, runCatching { canonicalSource(address, true) }.isFailure)
        }
        assertEquals("q=%E6%98%9F%E5%85%89+%26+S&page=1", query("q" to "星光 & S", "sort" to "", "page" to 1))
    }

    @Test fun inspectCapabilitiesAndLimitUpload() {
        val doc = JSONObject("""{"apiVersion":1,"type":"wuling-theme-repository","repositoryId":"one",
            "categories":["极简","机械"], "features":{"like":true},"maxUploadBytes":500000000}""")
        val info = doc.toStoreInfo()
        assertEquals(MAX_STORE_BYTES, info.maxUploadBytes)
        assertEquals(listOf("极简", "机械"), info.categories)
        assertTrue(info.like)
        assertFalse(info.upload)
        assertTrue(runCatching { doc.put("apiVersion", 2).toStoreInfo() }.isFailure)
    }

    @Test fun modelRuntimeAppAndFormatCheckedIndependently() {
        val version = release().toStoreVersion()
        assertNull(incompatibilityReason(version, 10002, "F510S"))
        assertNull(incompatibilityReason(version, 10003, ""))
        assertNotNull(incompatibilityReason(version, 10002, "F410S"))
        assertNotNull(incompatibilityReason(version, 10001, "F510C"))
        assertNotNull(incompatibilityReason(version.copy(schemaVersion = 3), 10002, "F510C"))
        assertNull(incompatibilityReason(version.copy(minRuntime = 4), 10004, "F510C"))
        val multiLineLyrics = version.copy(minRuntime = 5, minAppVersionCode = 10004, minAppVersionName = "1.0.4")
        assertNull(incompatibilityReason(multiLineLyrics, 10004, "F510C"))
        assertNotNull(incompatibilityReason(multiLineLyrics, 10003, "F510C"))
        assertNotNull(incompatibilityReason(version.copy(minRuntime = STORE_RUNTIME + 1), 10004, "F510C"))
        assertNotNull(incompatibilityReason(version.copy(size = MAX_STORE_BYTES + 1), 10003, "F510C"))
        assertTrue(runCatching { release().put("id", "a/b").toStoreVersion() }.isFailure)
        assertTrue(runCatching { release().put("sha256", "abc").toStoreVersion() }.isFailure)
        assertTrue(runCatching { release().put("minAppVersionCode", 4_294_967_297L).toStoreVersion() }.isFailure)
    }

    @Test fun themeLabelsArePlainSingleLines() {
        val doc = JSONObject("""{"id":"theme-1","name":"星\n光","author":"Li\u202e","likeCount":3,
            "liked":true,"downloadCount":9,"description":"关于\n作品","tags":["测试"]}""")
            .put("latest", release())
        val theme = doc.toStoreTheme()
        assertEquals("星 光", theme.name)
        assertEquals("Li", theme.author)
        assertEquals("关于\n作品", theme.description)
        assertEquals(3, theme.likes)
        assertEquals("1.2.3", theme.latest.version)
    }

    @Test fun originPreservesSeparateLocalAndRemoteIdentifiers() {
        val record = StoreRecord(
            "theme-1", "1.2.3", "https://example.com", false, "custom_42", "星光",
            "Li", "测试", listOf("F510C"), "机械", listOf("精简"), "v1", "ab".repeat(32),
            123456L, "repo-1",
        )
        assertEquals(record, StoreRecord.decode(record.encode()))
    }
}
