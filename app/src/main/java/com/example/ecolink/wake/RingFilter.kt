package com.example.ecolink.wake

/**
 * One call can arrive several times: over Bluetooth many times per second, and
 * again on the connection once it is up. This lets each call ring only once.
 */
class RingFilter(private val now: () -> Long) {
    private class Ring(val at: Long, val overBluetooth: Boolean)

    private val last = mutableMapOf<String, Ring>()

    @Synchronized
    fun shouldRing(callerId: String, overBluetooth: Boolean): Boolean {
        val previous = last[callerId]
        val age = previous?.let { now() - it.at }
        val repeated = when {
            previous == null || age == null -> false
            overBluetooth -> age < BLUETOOTH_REPEAT_MS
            // A second call on the connection is a new tap, so it rings again.
            else -> previous.overBluetooth && age < CONNECTING_MS
        }
        if (!repeated) {
            last[callerId] = Ring(now(), overBluetooth)
        } else if (!overBluetooth && previous != null) {
            last[callerId] = Ring(previous.at, overBluetooth = false)
        }
        return !repeated
    }

    private companion object {
        /** Longer than a caller advertises. */
        const val BLUETOOTH_REPEAT_MS = 45_000L

        /** How long the core still delivers a call to a device that comes back. */
        const val CONNECTING_MS = 90_000L
    }
}
