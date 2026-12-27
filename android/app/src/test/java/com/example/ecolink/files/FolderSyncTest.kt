package com.example.ecolink.files

import com.example.ecolink.core.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderSyncTest {
    private fun file(name: String, size: Int = 10, at: Long = 100_000, id: String = name) =
        FileEntry(id, name, false, size.toULong(), at, "")

    @Test
    fun missingAndOlderCopiesAreFetched() {
        assertTrue("missing", isOutdated(file("a"), 0, 0))
        assertFalse("the same", isOutdated(file("a"), 10, 100_000))
        assertFalse("times are rounded", isOutdated(file("a"), 10, 99_000))
        assertTrue("changed there", isOutdated(file("a", size = 11, at = 200_000), 10, 100_000))
        assertTrue("changed there with the same size", isOutdated(file("a", at = 200_000), 10, 100_000))
        assertFalse("changed here later", isOutdated(file("a"), 12, 300_000))
    }

    @Test
    fun filesWithTheSameNameGetTheirOwnCopies() {
        val names = withUniqueNames(listOf(file("a.jpg", id = "1"), file("A.jpg", id = "2"), file("b.jpg")))
            .map { it.second }
        assertEquals(listOf("a (31).jpg", "A (32).jpg", "b.jpg"), names)
    }

    @Test
    fun namesStayInTheirFolder() {
        assertEquals("_", safeName(".."))
        assertEquals("_.._x", safeName("/../x"))
        assertEquals("Photo 1.jpg", safeName("Photo 1.jpg"))
    }

    @Test
    fun `folders with the same name have separate places`() {
        val first = placeFor("Phone", "Camera", emptyList())
        assertEquals("Phone/Camera", first)
        val second = placeFor("phone", "Camera", listOf(first))
        assertEquals("phone/Camera (2)", second)
        assertEquals("Phone/Camera (3)", placeFor("Phone", "Camera", listOf(first, second)))
        assertEquals("Device/_x", placeFor("", "/x", emptyList()))
    }
}
