package com.example.ecolink.streams

import com.example.ecolink.core.CameraPoint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SoundFormatTest {
    private val new = SoundWay(setOf("speaker", "opus", "hires_audio"), false, 96_000, 48_000)

    @Test
    fun `sound is as good as the way and both devices allow`() {
        assertEquals(SoundFormat("audio/raw24", 48_000, 2), soundFormat(new, false))
        assertEquals(SoundFormat("audio/raw24", 96_000, 2), soundFormat(new.copy(ownSampleRate = 192_000), false))
        assertEquals(48_000, soundFormat(new.copy(ownSampleRate = 96_000, maxSampleRate = 0), false).sampleRate)
        assertEquals("audio/raw", soundFormat(new.copy(features = setOf("speaker")), false).codec)
        assertEquals(SoundFormat("audio/raw", 48_000, 1), soundFormat(new, true))
    }

    @Test
    fun `only compressed sound goes over Bluetooth`() {
        for (isMicrophone in listOf(true, false)) {
            assertEquals("audio/opus", soundFormat(new.copy(isOverBluetooth = true), isMicrophone).codec)
        }
        assertEquals("audio/opus", soundFormat(new.copy(savesData = true), false).codec)
        // An older device knows only one format.
        assertEquals("audio/raw", soundFormat(new.copy(features = setOf("speaker"), savesData = true), false).codec)
    }

    @Test
    fun `packets have the size of their format`() {
        assertEquals(2880, SoundFormat("audio/raw24", 48_000, 2).packetBytes)
        assertEquals(960, SoundFormat("audio/raw", 48_000, 1).packetBytes)
        assertEquals(3840, SoundFormat("audio/opus", 48_000, 2).packetBytes)
        assertEquals(19, opusHeader(2).size)
        assertArrayEquals(byteArrayOf(1, 2, 0, 0, 0x80.toByte(), 0xBB.toByte(), 0, 0), opusHeader(2).copyOfRange(8, 16))
    }

    @Test
    fun `the peak of 24 bits is that of 16`() {
        assertEquals(0.5f, peak(byteArrayOf(9, 0, 0x40, 0, 0, 0), 3), 0.001f)
        assertEquals(0.5f, peak(byteArrayOf(0, 0x40)), 0.001f)
    }

    @Test
    fun `a tap on a turned picture reaches the right place`() {
        // Top right as people see it.
        val tap = CameraPoint(1f, 0f)
        assertEquals(CameraPoint(1f, 0f), unturned(tap, 0))
        assertEquals(CameraPoint(0f, 0f), unturned(tap, 90))
        assertEquals(CameraPoint(0f, 1f), unturned(tap, 180))
        assertEquals(CameraPoint(1f, 1f), unturned(tap, 270))
    }
}
