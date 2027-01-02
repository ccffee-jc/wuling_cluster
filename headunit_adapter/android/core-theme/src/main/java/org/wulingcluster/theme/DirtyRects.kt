package org.wulingcluster.theme

/**
 * Disjoint pixel rectangles in screen coordinates, shared by Canvas and the NV21 cache. Bounds
 * expand to chroma pairs vertically and a complete NEON block horizontally.
 */
class DirtyRects(private val width: Int, private val height: Int) {
    val coordinates = IntArray(4 * 8)
    var count = 0
        private set

    var full = true
        private set

    fun reset(all: Boolean) {
        count = 0
        full = all
    }

    internal fun copyFrom(other: DirtyRects) {
        count = other.count
        full = other.full
        other.coordinates.copyInto(coordinates, endIndex = count * 4)
    }

    fun intersects(left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (full) return true
        val a = coordinates
        for (i in 0 until count * 4 step 4) {
            if (left < a[i + 2] && right > a[i] && top < a[i + 3] && bottom > a[i + 1])
                return true
        }
        return false
    }

    internal fun contains(left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (full) return true
        val a = coordinates
        for (i in 0 until count * 4 step 4) {
            if (left >= a[i] && right <= a[i + 2] && top >= a[i + 1] && bottom <= a[i + 3])
                return true
        }
        return false
    }

    fun add(x0: Int, y0: Int, x1: Int, y1: Int) {
        if (full) return
        var left = x0.coerceIn(0, width) and -16
        var top = y0.coerceIn(0, height) and -2
        var right = minOf(width, (x1.coerceIn(0, width) + 15) and -16)
        var bottom = minOf(height, (y1.coerceIn(0, height) + 1) and -2)
        if (right <= left || bottom <= top) return
        val a = coordinates
        var i = 0
        while (i < count * 4) {
            // Touching arms of an L (e.g. the lamp bar and speedometer) are disjoint.
            // Merge them only if the result is itself a rectangle without any extra pixels.
            val touchX = left == a[i + 2] || right == a[i]
            val touchY = top == a[i + 3] || bottom == a[i + 1]
            if (left > a[i + 2] || right < a[i] || top > a[i + 3] || bottom < a[i + 1] ||
                touchX && (top != a[i + 1] || bottom != a[i + 3]) ||
                touchY && (left != a[i] || right != a[i + 2])
            ) {
                i += 4
                continue
            }
            left = minOf(left, a[i])
            top = minOf(top, a[i + 1])
            right = maxOf(right, a[i + 2])
            bottom = maxOf(bottom, a[i + 3])
            count--
            a.copyInto(a, i, count * 4, count * 4 + 4)
            i = 0
        }
        if (count == a.size / 4) return reset(true)
        i = count++ * 4
        a[i] = left
        a[i + 1] = top
        a[i + 2] = right
        a[i + 3] = bottom
        var area = 0
        for (j in 0 until count * 4 step 4) area += (a[j + 2] - a[j]) * (a[j + 3] - a[j + 1])
        if (area * 2 > width * height) reset(true)
    }
}
