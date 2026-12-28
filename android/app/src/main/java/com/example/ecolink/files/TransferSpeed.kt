package com.example.ecolink.files

import android.content.Context
import com.example.ecolink.R
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import java.util.Locale

/** How fast files move now. [secondsLeft] is null until the speed is steady enough to tell. */
data class Speed(val bytesPerSecond: Long, val secondsLeft: Long?)

/** Average over the last seconds, for every running transfer. The PC apps count the same way. */
class SpeedMeter(private val now: () -> Long) {
    private class Running(var transfer: Transfer, val since: Long) {
        /** Time and what had arrived by then. */
        val samples = ArrayDeque<Pair<Long, Long>>()
    }

    private val running = mutableMapOf<String, Running>()

    val isEmpty: Boolean get() = running.isEmpty()

    fun update(transfer: Transfer) {
        if (transfer.state != TransferState.RUNNING) {
            running -= transfer.id
            return
        }
        val one = running.getOrPut(transfer.id) { Running(transfer, now()) }
        one.transfer = transfer
        one.samples += now() to transfer.transferred.toLong()
    }

    fun speeds(): Map<String, Speed> = buildMap {
        for ((id, one) in running) put(id, speedOf(one) ?: continue)
    }

    private fun speedOf(one: Running): Speed? {
        val time = now()
        // The last one before the window stays, because it is where the window begins.
        while (one.samples.size > 1 && one.samples[1].first <= time - WINDOW_MS) one.samples.removeFirst()
        val (at, before) = one.samples.first()
        val ms = time - at
        if (ms < LEAST_MS) return null
        val done = one.samples.last().second
        // A continued transfer may begin a little before the point where it broke off.
        val speed = ((done - before) * 1000 / ms).coerceAtLeast(0)
        val isSteady = time - one.since >= WINDOW_MS && speed > 0
        return Speed(speed, if (isSteady) (one.transfer.size.toLong() - done).coerceAtLeast(0) / speed else null)
    }

    private companion object {
        const val WINDOW_MS = 3000L
        const val LEAST_MS = 400L
    }
}

/** All of [transfers] together; null while nothing is known. The rest includes files that still wait. */
fun Map<String, Speed>.total(transfers: List<Transfer>): Speed? {
    val open = transfers.filterNot { it.state.isFinished || it.state == TransferState.PAUSED }
    val known = open.mapNotNull { this[it.id] }
    if (known.isEmpty()) return null
    val speed = known.sumOf { it.bytesPerSecond }
    val left = open.sumOf { it.size.toLong() - it.transferred.toLong() }.coerceAtLeast(0)
    return Speed(speed, if (speed > 0 && known.any { it.secondsLeft != null }) left / speed else null)
}

/** For example 12.4 MB/s, or 640 kB/s. */
fun formatSpeed(bytesPerSecond: Long, locale: Locale = Locale.getDefault()): String =
    if (bytesPerSecond >= 1_000_000) String.format(locale, "%.1f MB/s", bytesPerSecond / 1e6)
    else String.format(locale, "%d kB/s", bytesPerSecond / 1000)

/** For example 0:05, 1:20 or 2:03:09. */
fun formatLeft(seconds: Long): String {
    val (hours, minutes) = seconds / 3600 to seconds / 60 % 60
    return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", minutes, seconds % 60)
}

/** For example "12.4 MB/s · 1:20 left". */
fun Speed.text(context: Context): String = listOfNotNull(
    formatSpeed(bytesPerSecond), secondsLeft?.let { context.getString(R.string.transfers_left, formatLeft(it)) },
).joinToString(" · ")
