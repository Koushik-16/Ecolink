package com.example.ecolink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PicturesTest {
    @Test
    fun `a huge picture is made smaller while it is read`() {
        assertEquals(1, sampleSize(640, 480, 640))
        assertEquals(1, sampleSize(1280, 10, 640))
        assertEquals(2, sampleSize(1281, 10, 640))
        val scale = checkNotNull(sampleSize(30_000, 30_000, 192))
        assertEquals(true, 30_000 / scale <= 2 * 192)
    }

    @Test
    fun `what is no picture is left out`() {
        assertNull(sampleSize(-1, -1, 640))
        assertNull(sampleSize(0, 5, 640))
        assertNull(sampleSize(1_000_000, 1_000_000, 640))
        assertNull(decodePicture(ByteArray(0), 640))
    }
}
