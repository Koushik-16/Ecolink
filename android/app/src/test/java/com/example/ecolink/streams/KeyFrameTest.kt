package com.example.ecolink.streams

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class KeyFrameTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `H264 and H265 get their configuration once`() {
        val configuration = bytes(0, 0, 0, 1, 0x67, 9)
        val frame = bytes(0, 0, 0, 1, 0x65, 5)
        val whole = configuration + frame
        for (mime in listOf("video/avc", "video/hevc")) {
            assertArrayEquals(whole, completeKeyFrame(mime, configuration, frame))
            assertArrayEquals(whole, completeKeyFrame(mime, configuration, whole))
        }
    }

    @Test
    fun `AV1 gets the stream header without the MP4 box`() {
        val header = bytes(0x0A, 2, 7, 7) // Type 1 with a length of 2.
        val box = bytes(0x81, 5, 12, 0) + header
        val delimiter = bytes(0x12, 0)
        val picture = bytes(0x32, 3, 1, 2, 3)
        assertArrayEquals(header + picture, completeKeyFrame("video/av01", box, picture))
        val complete = delimiter + header + picture
        assertArrayEquals(complete, completeKeyFrame("video/av01", box, complete))
        assertArrayEquals(header + picture, completeKeyFrame("video/av01", header, picture))
    }

    @Test
    fun `VP8 and VP9 stay as they are`() {
        val frame = bytes(1, 2, 3)
        for (mime in listOf("video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9")) {
            assertArrayEquals(frame, completeKeyFrame(mime, bytes(9, 9), frame))
        }
    }
}
