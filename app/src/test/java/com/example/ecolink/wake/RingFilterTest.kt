package com.example.ecolink.wake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RingFilterTest {
    private var time = 1_000L
    private val filter = RingFilter { time }

    private fun bluetooth(caller: String = "pc") = filter.shouldRing(caller, overBluetooth = true)
    private fun connection(caller: String = "pc") = filter.shouldRing(caller, overBluetooth = false)

    @Test
    fun `a repeated advertisement rings once`() {
        assertTrue(bluetooth())
        time += 30_000
        assertFalse(bluetooth())
        assertTrue(bluetooth("tablet"))
        time += 20_000
        assertTrue(bluetooth())
    }

    @Test
    fun `the same call arriving again on the connection does not ring twice`() {
        assertTrue(bluetooth())
        time += 5_000
        assertFalse(connection())
        // Late advertisements of the same call.
        assertFalse(bluetooth())
        // The user calls again.
        time += 5_000
        assertTrue(connection())
    }

    @Test
    fun `a call on the connection hides its advertisement`() {
        assertTrue(connection())
        assertFalse(bluetooth())
        assertTrue(connection())
    }
}
