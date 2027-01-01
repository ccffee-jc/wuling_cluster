package org.wulingcluster.renderer

/** Timers use elapsed milliseconds. Carry fractional periods, never replay overdue frames. */
internal class DrawCadence {
    private var rate = 0
    private var dueTicks = 0L

    fun reset() { rate = 0 }

    fun afterDraw(now: Long, fps: Int): Long {
        val ticks = now * fps
        if (rate != fps || ticks < dueTicks || ticks - dueTicks >= 1000L) dueTicks = ticks
        rate = fps
        dueTicks += 1000L
        return (dueTicks + fps - 1) / fps
    }

    companion object {
        fun requested(value: Int): Int = if (value == 30 || value == 60) value else 0

        fun limit(sending: Boolean, activeFixed: Int, automatic: Int, protected: Boolean): Int = when {
            !sending -> 10
            protected -> minOf(30, automatic)
            activeFixed > 0 -> activeFixed
            else -> automatic
        }

        fun fixed(value: Int, projecting: Boolean, thermal: Boolean, memoryPressure: Boolean): Int =
            if (projecting && !thermal && !memoryPressure) requested(value) else 0
    }
}
