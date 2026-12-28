package com.example.ecolink.input

/** A piece of a touch, from where the finger was to where it is. Positions are 0 to 1. */
data class TouchStep(
    val fromX: Float, val fromY: Float, val toX: Float, val toY: Float,
    val durationMs: Long, val isFirst: Boolean, val isLast: Boolean,
)

/**
 * Turns the messages about a finger on another device into steps that Android can repeat here,
 * one after the other. Movements that arrive during a step are joined, so it never falls behind.
 */
class LiveTouch {
    private class Point(val x: Float, val y: Float, val ms: Long)

    private var down: Point? = null
    private var last: Point? = null
    private var newest: Point? = null
    private var isLifted = false

    /** Touches that begin before the one before is finished, such as two quick taps. */
    private val later = ArrayDeque<Pair<String, Point>>()

    /** A finger is or will be on the screen. */
    val isActive: Boolean get() = down != null || last != null || later.isNotEmpty()

    /** [action] is touch_down, touch_move, touch_up or touch_cancel; [ms] is the time since it came down. */
    fun add(action: String, x: Float, y: Float, ms: Long) {
        val point = Point(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), ms)
        val isBusy = down != null || last != null
        if (action == "touch_down" && isBusy) isLifted = true // The end was lost.
        if (later.isNotEmpty() || action == "touch_down" && isBusy) {
            if (later.size < MAX_LATER || action != "touch_move") later += action to point
        } else {
            apply(action, point)
        }
    }

    private fun apply(action: String, point: Point) {
        if (action == "touch_down") {
            down = point
            return
        }
        // Without a beginning, for example after the user has touched the screen here.
        if (down == null && last == null || isLifted) return
        if (action != "touch_cancel") newest = point
        if (action != "touch_move") isLifted = true
    }

    /** What to do next, or null while the finger rests. Call again when it is done. */
    fun next(): TouchStep? {
        val start = down
        if (start != null) {
            down = null
            last = start
            // At once, so that a button looks pressed immediately.
            return TouchStep(start.x, start.y, start.x, start.y, 1, isFirst = true, isLast = false)
        }
        val from = last ?: return null
        val to = newest ?: from
        if (newest == null && !isLifted) return null
        val step = TouchStep(from.x, from.y, to.x, to.y, (to.ms - from.ms).coerceIn(1, LONGEST_MS), false, isLifted)
        newest = null
        last = to
        if (isLifted) finish()
        return step
    }

    private fun finish() {
        last = null
        newest = null
        isLifted = false
        while (later.isNotEmpty()) {
            // Up to the beginning of the touch after this one.
            if (later.first().first == "touch_down" && (down != null || last != null)) {
                isLifted = true
                return
            }
            val (action, point) = later.removeFirst()
            apply(action, point)
        }
    }

    /** The other device is gone: the finger must not stay on the screen. */
    fun release() {
        later.clear()
        if (down != null || last != null) isLifted = true
    }

    /** Android has ended the touch, for example because somebody touches the screen here. */
    fun cancelled() {
        later.clear()
        down = null
        last = null
        newest = null
        isLifted = false
    }

    private companion object {
        const val LONGEST_MS = 12L
        const val MAX_LATER = 200
    }
}
