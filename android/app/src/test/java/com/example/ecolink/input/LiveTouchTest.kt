package com.example.ecolink.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTouchTest {
    private val touch = LiveTouch()

    private fun all() = generateSequence { touch.next() }.toList()

    @Test
    fun `a button is pressed at once, and stays so until the finger is lifted`() {
        touch.add("touch_down", 0.5f, 0.5f, 0)
        val down = checkNotNull(touch.next())
        assertTrue(down.isFirst && !down.isLast)
        assertNull("the finger rests", touch.next())
        assertTrue(touch.isActive)
        touch.add("touch_up", 0.5f, 0.5f, 900)
        val up = checkNotNull(touch.next())
        assertTrue(up.isLast && !up.isFirst)
        assertTrue("nothing waits for the time that has passed already", up.durationMs < 20)
        assertFalse(touch.isActive)
    }

    @Test
    fun `movements that come too fast are joined, and each step begins where the last one ended`() {
        touch.add("touch_down", 0.1f, 0.1f, 0)
        val steps = mutableListOf(checkNotNull(touch.next()))
        for (i in 1..50) touch.add("touch_move", 0.1f + i * 0.01f, 0.1f, i * 8L)
        steps += checkNotNull(touch.next())
        touch.add("touch_up", 0.7f, 0.1f, 410)
        steps += all()
        assertEquals(3, steps.size)
        steps.zipWithNext { a, b -> assertEquals(a.toX, b.fromX) }
        assertEquals(0.7f, steps.last().toX)
    }

    @Test
    fun `two quick taps stay two taps`() {
        for (tap in 1..2) {
            touch.add("touch_down", 0.2f * tap, 0.5f, 0)
            touch.add("touch_up", 0.2f * tap, 0.5f, 30)
        }
        val steps = all()
        assertEquals(listOf(true, false, true, false), steps.map { it.isFirst })
        assertEquals(listOf(false, true, false, true), steps.map { it.isLast })
        assertEquals(listOf(0.2f, 0.2f, 0.4f, 0.4f), steps.map { it.toX })
    }

    @Test
    fun `a finger never stays on the screen`() {
        touch.add("touch_down", 0.2f, 0.2f, 0)
        touch.next()
        touch.release()
        assertTrue(checkNotNull(touch.next()).isLast)
        // The end was lost, and the next touch begins.
        touch.add("touch_down", 0.2f, 0.2f, 0)
        touch.next()
        touch.add("touch_down", 0.8f, 0.8f, 0)
        touch.add("touch_up", 0.8f, 0.8f, 20)
        assertEquals(listOf(true, false, true), all().map { it.isLast })
        assertFalse(touch.isActive)
    }

    @Test
    fun `after a touch on the device itself the rest is ignored`() {
        touch.add("touch_down", 0.2f, 0.2f, 0)
        touch.next()
        touch.cancelled()
        touch.add("touch_move", 0.3f, 0.2f, 10)
        touch.add("touch_up", 0.3f, 0.2f, 20)
        assertNull(touch.next())
        touch.add("touch_down", 0.5f, 0.5f, 0)
        assertTrue(checkNotNull(touch.next()).isFirst)
    }
}
