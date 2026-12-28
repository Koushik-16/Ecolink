package com.example.ecolink.streams

import com.example.ecolink.core.StreamKind
import com.example.ecolink.core.StreamOptions
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundPlanTest {
    private val state = StreamState(StreamOptions(emptyList(), 0u, 0u, 0u, null, 0u))
    private val talking = StreamKey("a", StreamKind.MICROPHONE) to state
    private val hearing = StreamKey("a", StreamKind.MICROPHONE, incoming = true) to state
    private val sharing = StreamKey("a", StreamKind.SYSTEM_AUDIO) to state

    private fun plan(vararg running: Pair<StreamKey, StreamState>, headphones: Boolean = false, headset: Boolean = false) =
        soundPlan(mapOf(*running), headphones, headset)

    @Test
    fun `a conversation over the loudspeaker works like a call`() {
        assertTrue(plan(talking, hearing).asCall)
        assertFalse(plan(talking, hearing, headphones = true).asCall)
        assertFalse(plan(talking).asCall)
        assertFalse(plan(hearing).asCall)
    }

    @Test
    fun `the microphone of a headset is used`() {
        assertTrue(plan(talking, headphones = true, headset = true).asCall)
        assertFalse(plan(hearing, headphones = true, headset = true).asCall)
    }

    @Test
    fun `shared sound is heard in one place`() {
        assertTrue(plan(sharing).muteHere)
        assertFalse(plan(sharing, headphones = true).muteHere)
        assertFalse(plan(sharing.first to state.copy(playHere = true)).muteHere)
        assertFalse("nobody would hear it", plan(sharing.first to state.copy(muted = true)).muteHere)
        assertFalse("what arrives must stay audible", plan(sharing, hearing).muteHere)
        assertFalse(plan().muteHere)
    }

    /** 10 ms for each packet, as the microphone delivers it. */
    private fun packets(count: Int, sound: (Double) -> Double) = List(count) { packet ->
        ByteArray(960).also { data ->
            for (i in 0 until 480) {
                val value = (sound((packet * 480 + i) / 48_000.0) * 32767).toInt()
                data[i * 2] = value.toByte()
                data[i * 2 + 1] = (value shr 8).toByte()
            }
        }
    }

    private fun gainAfter(packets: List<ByteArray>) = HowlGuard().apply { packets.forEach(::listen) }.gain

    @Test
    fun `a howl makes the microphone quieter`() {
        for (tone in listOf(300, 800, 1500, 3000)) {
            val noise = Random(1)
            val howl = packets(100) { 0.6 * sin(2 * PI * tone * it) + 0.005 * noise.nextDouble(-1.0, 1.0) }
            assertTrue("$tone Hz", gainAfter(howl) < 0.2f)
        }
    }

    @Test
    fun `a voice stays as loud as it is`() {
        // Vowels: a low tone with many overtones, whose pitch moves.
        val voice = packets(300) { t ->
            val phase = 2 * PI * (140 * t + 3 * sin(2 * PI * 2 * t))
            (1..20).sumOf { sin(it * phase) / it } * 0.35
        }
        assertEquals(1f, gainAfter(voice))
        val random = Random(1)
        assertEquals(1f, gainAfter(packets(300) { random.nextDouble(-0.8, 0.8) }))
        assertEquals("a quiet tone", 1f, gainAfter(packets(300) { 0.05 * sin(2 * PI * 1000 * it) }))
        assertEquals("a short beep", 1f, gainAfter(packets(20) { 0.6 * sin(2 * PI * 1000 * it) }))
    }

    @Test
    fun `loudness is measured and changed`() {
        val data = packets(1) { 0.5 * sin(2 * PI * 1000 * it) }.single()
        assertEquals(0.5f, peak(data), 0.01f)
        scale(data, 0.5f)
        assertEquals(0.25f, peak(data), 0.01f)
        assertEquals(1f, peak(byteArrayOf(0, 0x80.toByte())), 0f)
    }
}
