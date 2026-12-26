package com.example.ecolink.ui.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrCodeTest {
    // As long as a real code with a long device name and four addresses.
    private val code = "ecolink:" + "Ab3_".repeat(48)

    /** Draws the code like a camera image, with padding at the end of each row. */
    private fun photo(dark: Int, light: Int, scale: Int = 5, padding: Int = 32): Photo {
        val matrix = qrMatrix(code)
        val size = matrix.width * scale
        val stride = size + padding
        val bytes = ByteArray(stride * size) { i ->
            val x = i % stride
            val isDark = x < size && matrix.get(x / scale, i / stride / scale)
            (if (isDark) dark else light).toByte()
        }
        // Real camera planes leave out the padding of the last row.
        return Photo(bytes.copyOf(bytes.size - padding), stride, size)
    }

    private class Photo(val bytes: ByteArray, val stride: Int, val size: Int)

    private fun read(photo: Photo) =
        QrReader().read(photo.bytes, photo.stride, photo.size, photo.size)

    @Test
    fun `a shown code can be scanned`() = assertEquals(code, read(photo(dark = 20, light = 235)))

    @Test
    fun `an inverted code can be scanned`() = assertEquals(code, read(photo(dark = 235, light = 20)))

    @Test
    fun `an empty image has no code`() = assertNull(read(photo(dark = 128, light = 128)))
}
