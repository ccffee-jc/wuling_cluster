package org.wulingcluster.hub.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.wulingcluster.hub.store.StoreVersion
import org.wulingcluster.hub.store.toStoreInfo

class StoreModelTextTest {
    private val models = listOf("F510C", "F510S", "F410S", "EQ100")
    private val names = "星光 / 星光 S / 宝骏云海 / 宝骏云朵"
    private val legacy = JSONObject(
        """{"apiVersion":1,"type":"wuling-theme-repository","repositoryId":"old","features":{}}"""
    ).toStoreInfo()
    private val source = legacy.copy(models = models.reversed())
    private val version = StoreVersion(
        "v1", "1.0.0", 1, "", models, 100, "ab".repeat(32), 1, 2, "", "", true, false,
    )

    @Test fun cardsCompareModelSetsWhileDetailsListAllNames() {
        assertEquals("全车型通用", storeModelText(version, compactFor = source))
        assertEquals(names, storeModelText(version))
    }

    @Test fun legacyAndPartialCoverageKeepTheActualNames() {
        val three = version.copy(supportedModels = models.dropLast(1))
        assertEquals("星光 / 星光 S / 宝骏云海", storeModelText(three, legacy))
        assertEquals("星光 / 星光 S / 宝骏云海", storeModelText(three, source))
        assertEquals(names, storeModelText(version, legacy))
        assertEquals("星光", storeModelText(version.copy(supportedModels = listOf("F510C")), source))
    }

    @Test fun missingOrUnknownModelsDoNotImplyUniversalSupport() {
        assertEquals("车型待确认", storeModelText(version.copy(supportedModels = emptyList()), source))
        assertEquals(names, storeModelText(version, source.copy(models = emptyList())))
        val mismatched = models.dropLast(1) + "NEW"
        assertEquals("星光 / 星光 S / 宝骏云海 / NEW", storeModelText(
            version.copy(supportedModels = mismatched), source.copy(models = mismatched),
        ))
        val expanded = models + "NEW"
        assertEquals(names, storeModelText(version, source.copy(models = expanded)))
        assertEquals("$names / NEW", storeModelText(version.copy(supportedModels = expanded), source))
    }
}
