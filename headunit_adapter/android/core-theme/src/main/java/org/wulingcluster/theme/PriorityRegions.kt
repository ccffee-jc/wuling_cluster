package org.wulingcluster.theme

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import org.wulingcluster.sdk.StandardVehicleState
import kotlin.math.ceil
import kotlin.math.floor

/** The scene's invalidation test and the painted text must agree on protection. */
internal fun ThemeWidget.protectText(state: StandardVehicleState): Boolean = when (binding) {
    "fault_popup" -> state.faultPopupId > 0
    "adas_popup" -> state.adasPopupId > 0
    "hv_ready", "hv", "power_state" -> state.hasLamp("hv_ready") || state.hasLamp("hv")
    "brake_system", "hdc" -> F510sSafetyOverlayRenderer.isSlotActive(binding, state)
    "auto_high_beam" -> state.autoHighBeamMode == 2 && state.hasLamp("high_beam")
    "fuel_indicator" -> state.fuelIndicator == 2
    "cruise_indicator", "speed_ring", "cruise_speed", "takeover", "front_collision",
    "rear_collision", "lane_change", "lane_departure", "memory_driving" -> true
    else -> binding.startsWith("tire_alert_") || binding.startsWith("alert.")
}

/**
 * One byte per 4:2:0 MCU. Each bit covers a pair of scanlines, so a two-row
 * dirty patch cannot accidentally erase the lamp in the rest of that MCU.
 * DirtyRects already rounds horizontal bounds to 16 and vertical bounds to 2.
 */
internal class PriorityGrid {
    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 480
        const val COLS = WIDTH / 16
    }

    val blocks = ByteArray(COLS * (HEIGHT / 16))
    private val writable = ByteArray(blocks.size)
    var count = 0
        private set

    fun copyFrom(other: PriorityGrid) {
        other.blocks.copyInto(blocks)
        count = other.count
    }

    fun begin(damage: DirtyRects) {
        if (damage.full) {
            blocks.fill(0)
            writable.fill(-1)
            count = 0
            return
        }
        writable.fill(0)
        val r = damage.coordinates
        for (i in 0 until damage.count * 4 step 4) {
            visit(r[i], r[i + 1], r[i + 2], r[i + 3]) { k, bits ->
                writable[k] = (writable[k].toInt() or bits).toByte()
                val old = blocks[k]
                val next = (old.toInt() and bits.inv()).toByte()
                if (old != 0.toByte() && next == 0.toByte()) count--
                blocks[k] = next
            }
        }
    }

    fun mark(left: Int, top: Int, right: Int, bottom: Int) {
        visit(left, top, right, bottom) { k, bits ->
            val old = blocks[k]
            val next = (old.toInt() or (bits and writable[k].toInt())).toByte()
            if (old == 0.toByte() && next != 0.toByte()) count++
            blocks[k] = next
        }
    }

    /** A cached overlay owns only its own markings. Preserve unrelated layers and
     * the untouched scanline pairs in an MCU straddling a partial update. */
    fun mergeFrom(overlay: PriorityGrid) {
        if (overlay.count == 0) return
        for (i in blocks.indices) {
            val bits = overlay.blocks[i].toInt() and writable[i].toInt()
            if (bits == 0) continue
            val old = blocks[i]
            if (old == 0.toByte()) count++
            blocks[i] = (old.toInt() or bits).toByte()
        }
    }

    private inline fun visit(left: Int, top: Int, right: Int, bottom: Int, f: (Int, Int) -> Unit) {
        val l = maxOf(0, left)
        val r = minOf(WIDTH, right)
        val t = maxOf(0, top)
        val b = minOf(HEIGHT, bottom)
        if (l >= r || t >= b) return
        for (y in (t shr 4)..((b - 1) shr 4)) {
            val start = (maxOf(t - y * 16, 0)) shr 1
            val end = (minOf(b - y * 16, 16) + 1) shr 1
            val bits = (1 shl end) - (1 shl start)
            for (x in (l shr 4)..((r - 1) shr 4)) f(y * COLS + x, bits)
        }
    }
}

/** Scoped to a projection draw. Preview, editor and asynchronous asset work cannot mark a frame. */
class PriorityRegions {
    private val grid = PriorityGrid()
    private val matrix = Matrix()
    private val clip = Rect()
    private val bounds = RectF()

    val mask: ByteArray? get() = if (grid.count == 0) null else grid.blocks
    val count: Int get() = grid.count

    /** Snapshot only the completed protection map. No canvas or thread-local state is shared. */
    fun copyFrom(other: PriorityRegions) = grid.copyFrom(other.grid)

    fun begin(damage: DirtyRects) {
        grid.begin(damage)
        active.set(this)
    }

    fun end() {
        active.remove()
    }

    internal fun recordOverlay(damage: DirtyRects, draw: () -> Unit) {
        val parent = active.get()
        begin(damage)
        try {
            draw()
        } finally {
            if (parent == null) end() else active.set(parent)
        }
    }

    internal fun replayOverlay() {
        active.get()?.grid?.mergeFrom(grid)
    }

    companion object {
        private val active = ThreadLocal<PriorityRegions>()

        // The projection renderer uses software bitmap canvases, including its patch surface.
        @Suppress("DEPRECATION")
        internal fun mark(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
            val tracker = active.get() ?: return
            if (left >= right || top >= bottom || !canvas.getClipBounds(tracker.clip)) return
            val r = tracker.bounds
            r.set(tracker.clip)
            if (!r.intersect(left, top, right, bottom)) return
            canvas.getMatrix(tracker.matrix)
            tracker.matrix.mapRect(r)
            tracker.grid.mark(floor(r.left).toInt(), floor(r.top).toInt(),
                ceil(r.right).toInt(), ceil(r.bottom).toInt())
        }
    }
}
