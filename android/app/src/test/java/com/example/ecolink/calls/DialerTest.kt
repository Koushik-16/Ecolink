package com.example.ecolink.calls

import com.example.ecolink.core.ContactInfo
import com.example.ecolink.core.RecentCallInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class) // For JSON.
class DialerTest {
    private val asha = ContactInfo("Åsha Rao", listOf("+91 98765 43210"), "1", false, listOf("Mobile"))

    @Test
    fun `contacts are found by name, number and number keys`() {
        for (text in listOf("asha", "RAO", "å", "98765", "4321 0", "2742", "27", "726", "2742726", "")) {
            assertTrue(text, asha.matches(text))
        }
        for (text in listOf("ravi", "555", "2743", "*", "99")) assertFalse(text, asha.matches(text))
    }

    @Test
    fun `the same person has one key with and without the country`() {
        assertEquals(numberKey("+91 98765 43210"), numberKey("098765-43210"))
        assertEquals("112", numberKey("112"))
        assertEquals("*123#", numberKey("*123#"))
    }

    @Test
    fun `calls in a row with one person are shown together`() {
        fun call(number: String, kind: String) = RecentCallInfo("", number, 0, kind, 0u, "", "")
        val groups = groupCalls(
            listOf(
                call("+91 98765 43210", "missed"), call("9876543210", "missed"), call("9876543210", "incoming"),
                call("080 1234567", "incoming"), call("9876543210", "incoming"),
            )
        )
        assertEquals(listOf(2, 1, 1, 1), groups.map { it.calls.size })
        assertTrue(groupCalls(emptyList()).isEmpty())
    }

    @Test
    fun `settings survive a restart`() {
        val values = DialerValues(
            listOf("Later, \"please\""), mapOf('2' to "+91 98765 43210"), mapOf("876543210" to "1"),
            mapOf("876543210" to "Likes tea\nand cake"), listOf(Reminder("112", "Ravi", 5)),
            UnknownCallers.Silence, flipToSilence = true, vibrateOnAnswer = true, announceCaller = true,
        )
        assertEquals(values, dialerValues(JSONObject(values.toJson().toString())))
    }
}
