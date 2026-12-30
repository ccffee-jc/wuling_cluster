package org.wulingcluster.theme

/** 官方导航与流光翼境共用的画布分区。仅编码阶段允许对齐、合并和扩大矩形。 */
object L31Regions {
    const val TOP = 1
    const val LEFT = 1 shl 1
    const val CENTER = 1 shl 2
    const val ENERGY = 1 shl 3
    const val ODO = 1 shl 4
    const val BAY = 1 shl 5
    const val POWER = 1 shl 6
    const val ALL = TOP or LEFT or CENTER or ENERGY or ODO or BAY or POWER

    class Bounds(val bit: Int, val left: Int, val top: Int, val right: Int, val bottom: Int)

    private const val WIDTH = L31AuroraWingLogic.CANVAS_W
    private const val HEIGHT = L31AuroraWingLogic.CANVAS_H
    private const val BODY_Y = L31AuroraWingLogic.BODY_LOCKED_TOP_Y
    private val centerLeft = L31AuroraWingLogic.CENTER_LEFT.toInt()
    private val centerRight = L31AuroraWingLogic.CENTER_RIGHT.toInt()
    internal val topBar = Bounds(TOP, 0, 0, WIDTH, BODY_Y)
    internal val leftWing = Bounds(LEFT, 0, BODY_Y, centerLeft, HEIGHT)
    // 速度单位、巡航图标在 y=338 前结束。保留 kW 负号、十位整数和轨道端点的光晕。
    // x 的两边按 16 对齐，避免编码时与 x=368 起的导航区合并。
    internal val power = Bounds(POWER, 32, 338, 352, 440)
    internal val center = Bounds(CENTER, centerLeft, BODY_Y, centerRight, L31AuroraWingLogic.CENTER_CONTENT_BOTTOM.toInt())
    private val navCenter = Bounds(CENTER, centerLeft, BODY_Y, centerRight, L31AuroraWingLogic.NAV_CENTER_CONTENT_BOTTOM.toInt())
    internal fun centerFor(officialNavigation: Boolean) = if (officialNavigation) navCenter else center
    internal val energy = Bounds(ENERGY, centerRight, BODY_Y, WIDTH, 230)
    internal val odometer = Bounds(ODO, centerLeft, L31AuroraWingLogic.ODO_CLIP_TOP.toInt(), centerRight, 450)
    internal val bay = Bounds(BAY, 936, 230, 1240, 450)
    /**
     * 可选五行歌词音乐页的展开纵向视口：宽度仍为 304，纵向扩展到 340 原生像素。
     * 仅替换 NAV_BAY 音乐页的落点，使内容在不改变节点宽高的前提下使用原控件上下留白；
     * 行程、胎压及其告警页继续使用 [bay] 的原坐标。
     */
    internal val compactMusicBay = Bounds(BAY, 936, 230, 1240, 570)

    /** 开始一帧。整帧还包含分区之间的静态背景、分隔线和检修页脚。 */
    fun addDamage(mask: Int, damage: DirtyRects, officialNavigation: Boolean = false) {
        damage.reset(mask == ALL)
        if (damage.full) return
        val center = centerFor(officialNavigation)
        damage.addArea(mask, topBar)
        damage.addArea(mask, leftWing)
        if (mask and LEFT == 0) damage.addArea(mask, power)
        damage.addArea(mask, center, leftWing)
        damage.addArea(mask, energy, center)
        damage.addArea(mask, odometer, leftWing)
        damage.addArea(mask, bay)
    }

    private fun DirtyRects.addArea(mask: Int, area: Bounds, neighbor: Bounds? = null) {
        if (mask and area.bit == 0) return
        // 相邻两区同时更新时，跨界的 16 像素块只交给覆盖全部相关行的左区。
        // 否则 LEFT + CENTER 会因重叠一个块合并成过大的外接矩形，触发整帧转换。
        val left = if (neighbor != null && mask and neighbor.bit != 0 &&
            neighbor.right == area.left && neighbor.top <= area.top && neighbor.bottom >= area.bottom
        ) (area.left + 15) and -16 else area.left
        add(left, area.top, area.right, area.bottom)
    }
}
