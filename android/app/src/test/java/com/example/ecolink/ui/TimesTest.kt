package com.example.ecolink.ui

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class TimesTest {
    private val zone = ZoneId.of("Asia/Kolkata")

    private fun ms(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `days change at midnight and not after 24 hours`() {
        val now = ms(26, 9)
        assertEquals(0, daysAgo(ms(26, 0), now, zone))
        assertEquals(1, daysAgo(ms(25, 23, 59), now, zone))
        assertEquals(1, daysAgo(ms(25, 0), now, zone))
        assertEquals(7, daysAgo(ms(19, 12), now, zone))
    }
}
