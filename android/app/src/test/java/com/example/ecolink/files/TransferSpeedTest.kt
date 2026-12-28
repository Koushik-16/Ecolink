package com.example.ecolink.files

import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSpeedTest {
    private var now = 0L
    private val meter = SpeedMeter { now }

    private fun transfer(done: Long, state: TransferState = TransferState.RUNNING, id: String = "1") =
        Transfer(id, "device", "a.mp4", true, state, 100_000_000u, done.toULong(), null, null)

    /** 10 MB in each second, reported four times a second. */
    private fun run(ms: Long, from: Long = 0): Long {
        var done = from
        repeat((ms / 250).toInt()) {
            meter.update(transfer(done))
            now += 250
            done += 2_500_000
        }
        meter.update(transfer(done))
        return done
    }

    @Test
    fun `the speed is an average, and the time left comes when it is steady`() {
        meter.update(transfer(0))
        assertTrue(meter.speeds().isEmpty())
        run(1000)
        assertEquals(Speed(10_000_000, null), meter.speeds()["1"])
        run(3000, from = 10_000_000)
        assertEquals(Speed(10_000_000, 6), meter.speeds()["1"])
    }

    @Test
    fun `a transfer that stands still gets slower and then stops`() {
        run(3000)
        now += 1500
        assertEquals(5_000_000, meter.speeds().getValue("1").bytesPerSecond)
        now += 3000
        assertEquals(Speed(0, null), meter.speeds()["1"])
    }

    @Test
    fun `paused and finished ones have no speed`() {
        run(3000)
        meter.update(transfer(30_000_000, TransferState.PAUSED))
        assertTrue(meter.isEmpty && meter.speeds().isEmpty())
    }

    @Test
    fun `waiting files count for the time that is left`() {
        val files = listOf(transfer(50_000_000), transfer(0, TransferState.WAITING, "2"), transfer(0, TransferState.DONE, "3"))
        val total = mapOf("1" to Speed(10_000_000, 5)).total(files)
        assertEquals(Speed(10_000_000, 15), total)
        assertNull(emptyMap<String, Speed>().total(files))
    }

    @Test
    fun `speeds and times are easy to read`() {
        assertEquals("12.4 MB/s", formatSpeed(12_400_000, Locale.US))
        assertEquals("640 kB/s", formatSpeed(640_000, Locale.US))
        assertEquals("0 kB/s", formatSpeed(0, Locale.US))
        assertEquals(listOf("0:05", "1:20", "2:03:09"), listOf(5L, 80L, 7389L).map(::formatLeft))
    }
}
