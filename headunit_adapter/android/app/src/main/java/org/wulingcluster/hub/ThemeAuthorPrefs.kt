package org.wulingcluster.hub

/**
 * 主题作者名称解析与持久化策略：
 * 1. 用户首次手输作者昵称（发布到市场成功，或在主题工作室手动修改作者）后持久化保存；
 * 2. 新建、克隆与后续发布优先使用已持久化的作者昵称；
 * 3. 尚未设置自定义昵称时，按当前车型默认生成「对应车型车友」（如 星光S车友 / 五菱车友）。
 */
internal object ThemeAuthorPolicy {
    private val vehicleFriendNames = mapOf(
        "F510S" to "星光S车友",
        "F510C" to "星光车友",
        "F410S" to "宝骏云海车友",
        "EQ100" to "宝骏云朵车友",
    )
    private const val FALLBACK_FRIEND_NAME = "五菱车友"

    private val genericAuthors = setOf(
        "",
        "#ccffee",
        "user",
        FALLBACK_FRIEND_NAME,
    ) + vehicleFriendNames.values

    fun defaultVehicleAuthor(modelId: String?): String =
        vehicleFriendNames[modelId?.trim().orEmpty()] ?: FALLBACK_FRIEND_NAME

    fun isGenericDefaultAuthor(author: String?): Boolean =
        author?.trim().orEmpty() in genericAuthors

    fun resolveDefaultAuthor(savedAuthor: String?, modelId: String?): String =
        savedAuthor?.trim()?.takeIf { it.isNotEmpty() } ?: defaultVehicleAuthor(modelId)

    fun resolvePublishAuthor(
        savedAuthor: String?,
        localAuthor: String?,
        originAuthor: String?,
        modelId: String?,
    ): String {
        val saved = savedAuthor?.trim().orEmpty()
        if (saved.isNotEmpty()) return saved
        val origin = originAuthor?.trim().orEmpty()
        if (origin.isNotEmpty() && !isGenericDefaultAuthor(origin)) return origin
        val local = localAuthor?.trim().orEmpty()
        if (local.isNotEmpty() && !isGenericDefaultAuthor(local)) return local
        return defaultVehicleAuthor(modelId)
    }

    /**
     * 判断本次作者是否应写入持久化：
     * - 空串不保存；
     * - 尚未保存过自定义昵称时，默认通用名（#ccffee / user / 车型车友）不固化，除非明确强制；
     * - 一旦保存过自定义昵称，后续任意非空修改均同步更新持久化值。
     */
    fun shouldPersistAuthor(
        currentSaved: String?,
        candidate: String?,
        force: Boolean = false,
    ): String? {
        val clean = candidate?.trim()?.take(64).orEmpty()
        if (clean.isEmpty()) return null
        val saved = currentSaved?.trim().orEmpty()
        if (saved.isEmpty() && !force && isGenericDefaultAuthor(clean)) return null
        return clean
    }
}
