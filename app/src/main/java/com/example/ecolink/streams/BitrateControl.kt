package com.example.ecolink.streams

/** Lowers the bitrate as soon as the network cannot keep up, and slowly tries more again. */
class BitrateControl(private val target: Int, private val now: () -> Long) {
    private val lowest = minOf(MIN_BITRATE, target)
    private var lastChange = now()

    var bitrate = target
        private set

    /** Call when a frame was dropped. Returns true if [bitrate] changed. */
    fun onDropped(): Boolean {
        // One congestion drops many frames in a row.
        if (bitrate < target && now() - lastChange < DOWN_INTERVAL_MS) return false
        lastChange = now()
        return change((bitrate * 0.6).toInt())
    }

    /** Call for every frame that was sent. Returns true if [bitrate] changed. */
    fun onSent(): Boolean {
        if (bitrate == target || now() - lastChange < UP_INTERVAL_MS) return false
        lastChange = now()
        return change((bitrate * 1.15).toInt())
    }

    private fun change(wanted: Int): Boolean {
        val new = wanted.coerceIn(lowest, target)
        return (new != bitrate).also { bitrate = new }
    }

    private companion object {
        const val MIN_BITRATE = 500_000
        const val DOWN_INTERVAL_MS = 500
        const val UP_INTERVAL_MS = 2_000
    }
}

/** Fits a picture into [maxSize] pixels on its longest side, with even sides as codecs demand. */
fun fitSize(width: Int, height: Int, maxSize: Int): Pair<Int, Int> {
    val scale = if (maxSize > 0) minOf(1.0, maxSize.toDouble() / maxOf(width, height)) else 1.0
    fun side(length: Int) = ((length * scale).toInt() / 8 * 8).coerceAtLeast(16)
    return side(width) to side(height)
}
