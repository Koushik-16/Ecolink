package com.example.ecolink.remote

import com.example.ecolink.core.DeviceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTest {
    @Test
    fun changesOfATextBecomeKeys() {
        assertEquals(0 to "a", typed("", "a"))
        assertEquals(1 to "", typed("ab", "a"))
        assertEquals("a corrected word", 2 to "he ", typed("teh", "the ").let { (removed, text) -> removed to text })
        assertEquals(0 to "", typed("same", "same"))
    }

    @Test
    fun emojisAreDeletedAsOneCharacter() {
        assertEquals(1 to "", typed("a\uD83D\uDE00", "a"))
        assertEquals("they share their first half", 1 to "\uD83D\uDE01", typed("\uD83D\uDE00", "\uD83D\uDE01"))
    }

    @Test
    fun heldKeysHaveAFixedOrder() {
        assertEquals("ctrl+shift+escape", combination(setOf(Modifier.Shift, Modifier.Ctrl), "escape"))
        assertEquals("f5", combination(emptySet(), "f5"))
    }

    private fun status(percent: Int?, charging: Boolean = false) = DeviceStatus(
        percent?.toUInt(), charging, 0u, 0u, "", emptyList(), "", null, null, "", null, false, false, emptyList(),
    )

    @Test
    fun aLowBatteryIsReportedOnce() {
        val battery = LowBattery()
        assertFalse(battery.shouldReport("a", status(null)))
        assertFalse(battery.shouldReport("a", status(16)))
        assertTrue(battery.shouldReport("a", status(15)))
        assertFalse(battery.shouldReport("a", status(14)))
        assertTrue("another device", battery.shouldReport("b", status(9)))
        assertFalse(battery.shouldReport("a", status(14, charging = true)))
        assertTrue("used up again", battery.shouldReport("a", status(12)))
    }
}
