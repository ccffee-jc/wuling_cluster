package org.wulingcluster.hub

import org.junit.Assert.*
import org.junit.Test

class ThemeAuthorPolicyTest {
    @Test fun vehicleFriendDefaultsMatchKnownModels() {
        assertEquals("星光S车友", ThemeAuthorPolicy.defaultVehicleAuthor("F510S"))
        assertEquals("星光车友", ThemeAuthorPolicy.defaultVehicleAuthor("F510C"))
        assertEquals("宝骏云海车友", ThemeAuthorPolicy.defaultVehicleAuthor("F410S"))
        assertEquals("宝骏云朵车友", ThemeAuthorPolicy.defaultVehicleAuthor("EQ100"))
        assertEquals("五菱车友", ThemeAuthorPolicy.defaultVehicleAuthor("MULTI_XG10"))
        assertEquals("五菱车友", ThemeAuthorPolicy.defaultVehicleAuthor("AUTO"))
        assertEquals("五菱车友", ThemeAuthorPolicy.defaultVehicleAuthor(""))
        assertEquals("五菱车友", ThemeAuthorPolicy.defaultVehicleAuthor(null))
    }

    @Test fun persistedAuthorTakesPrecedenceOverVehicleDefaults() {
        assertEquals("星光S车友", ThemeAuthorPolicy.resolveDefaultAuthor("", "F510S"))
        assertEquals("阿杰", ThemeAuthorPolicy.resolveDefaultAuthor("阿杰", "F510S"))

        // 发布页预填优先级：已持久化作者 > 非默认历史投稿作者 > 非默认本地作者 > 车型车友
        assertEquals(
            "星光S车友",
            ThemeAuthorPolicy.resolvePublishAuthor("", "#ccffee", null, "F510S"),
        )
        assertEquals(
            "本地作者",
            ThemeAuthorPolicy.resolvePublishAuthor("", "本地作者", null, "F510S"),
        )
        assertEquals(
            "投稿作者",
            ThemeAuthorPolicy.resolvePublishAuthor("", "本地作者", "投稿作者", "F510S"),
        )
        assertEquals(
            "持久化昵称",
            ThemeAuthorPolicy.resolvePublishAuthor("持久化昵称", "本地作者", "投稿作者", "F510S"),
        )
    }

    @Test fun persistenceSkipsGenericDefaultsUntilCustomOrForced() {
        assertNull(ThemeAuthorPolicy.shouldPersistAuthor("", ""))
        assertNull(ThemeAuthorPolicy.shouldPersistAuthor("", "#ccffee"))
        assertNull(ThemeAuthorPolicy.shouldPersistAuthor("", "user"))
        assertNull(ThemeAuthorPolicy.shouldPersistAuthor("", "星光S车友"))
        assertEquals("老王", ThemeAuthorPolicy.shouldPersistAuthor("", " 老王 "))
        assertEquals("星光S车友", ThemeAuthorPolicy.shouldPersistAuthor("", "星光S车友", force = true))
        // 一旦用户已有持久化作者，后续修改应同步更新
        assertEquals("新名字", ThemeAuthorPolicy.shouldPersistAuthor("老王", "新名字"))
    }
}
