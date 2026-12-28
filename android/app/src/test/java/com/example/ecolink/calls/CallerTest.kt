package com.example.ecolink.calls

import com.example.ecolink.core.CallsInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallerTest {
    private fun calls(state: String, full: Boolean = true) =
        CallsInfo(listOf(basicCall(true, "123", null, 0).copy(state = state)), false, emptyList(), full, "")

    @Test
    fun `the number stays when Android repeats the call without it`() {
        val first = basicCall(true, "+91 98765 43210", null, now = 5).copy(name = "Asha")
        for (number in listOf(null, "")) {
            val second = basicCall(true, number, first, now = 6)
            assertEquals("+91 98765 43210", second.number)
            assertEquals("Asha", second.name)
        }
        // The other way round.
        val late = basicCall(true, "123", basicCall(true, null, null, 5), now = 6)
        assertEquals("123", late.number)
    }

    @Test
    fun `the time counts from the answer`() {
        val ringing = basicCall(true, "123", null, now = 5)
        assertEquals(0, ringing.connectedAtMs)
        val active = basicCall(false, null, ringing, now = 9)
        assertEquals("active" to 9L, active.state to active.connectedAtMs)
        assertEquals(9, basicCall(false, "123", active, now = 20).connectedAtMs)
    }

    @Test
    fun `the card shows the call somebody talks in`() {
        assertNull(shownCall(NO_CALLS, emptyMap()))
        assertNull("it only rings", shownCall(NO_CALLS, mapOf("p" to calls("ringing"))))
        assertEquals("p", shownCall(NO_CALLS, mapOf("q" to NO_CALLS, "p" to calls("active")))?.deviceId)
        assertNull("another phone app has its own", shownCall(calls("active", full = false), emptyMap()))
        assertNull(checkNotNull(shownCall(calls("active"), mapOf("p" to calls("active")))).deviceId)
    }
}
