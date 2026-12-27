package com.example.ecolink

import com.example.ecolink.sms.SmsRow
import com.example.ecolink.sms.conversations
import com.example.ecolink.core.SmsMessage
import com.example.ecolink.core.SmsPage
import com.example.ecolink.core.SmsThread
import com.example.ecolink.sms.newMessage
import com.example.ecolink.sms.newestFirst
import com.example.ecolink.ui.messages.Conversation
import com.example.ecolink.ui.messages.sameNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsTest {
    @Test
    fun messagesBecomeConversationsWithTheNewestFirst() {
        val rows = sequenceOf(
            SmsRow(2, "+1", "new", 50, unread = true),
            SmsRow(1, "+2", "hello", 40, unread = false),
            SmsRow(2, "+1", "older", 30, unread = true),
            SmsRow(2, "+1", "read", 20, unread = false),
            SmsRow(3, "+3", "too many", 10, unread = true),
        )
        val threads = conversations(rows, limit = 2) { if (it == "+1") "Ann" else "" }
        assertEquals(listOf("2", "1"), threads.map { it.id })
        assertEquals(listOf("Ann", ""), threads.map { it.name })
        assertEquals("new" to 2u, threads[0].lastText to threads[0].unread)
        assertEquals(40L to 0u, threads[1].atMs to threads[1].unread)
    }

    @Test
    fun textAndPictureMessagesComeInOneOrder() {
        fun rows(vararg times: Long) = times.asSequence().map { SmsRow(1, "+1", "$it", it, unread = false) }
        fun merged(a: Sequence<SmsRow>, b: Sequence<SmsRow>) = newestFirst(a, b).map { it.at }.toList()
        assertEquals(listOf(9L, 7L, 5L, 4L, 1L), merged(rows(9, 5, 1), rows(7, 4)))
        assertEquals(listOf(3L), merged(rows(), rows(3)))
        assertEquals(emptyList<Long>(), merged(rows(), rows()))
    }

    private fun thread(id: String, unread: Int, at: Long) = SmsThread(id, "", listOf("+1"), "text", at, unread.toUInt())

    @Test
    fun onlyNewUnreadMessagesAlert() {
        val before = listOf(thread("1", 1, 10), thread("2", 0, 5))
        assertNull(newMessage(before, before))
        assertNull("read on the phone", newMessage(before, listOf(thread("1", 0, 10))))
        assertEquals("2", newMessage(before, listOf(thread("2", 1, 20), thread("1", 1, 10)))?.id)
    }

    @Test
    fun pagesOfAConversationFitTogether() {
        fun message(id: Int, state: String = "sent") = SmsMessage("$id", "text", id * 10L, true, state, "", emptyList())
        val start = Conversation("t", "Ann", "+1")
        val latest = start.with(SmsPage("t", listOf(message(4, "sending"), message(3)), true, 0))
        val older = latest.with(SmsPage("t", listOf(message(2), message(1)), false, 30))
        assertEquals(listOf("4", "3", "2", "1"), older.messages.map { it.id })
        assertFalse(older.hasMore)
        val newer = older.with(SmsPage("t", listOf(message(5), message(4)), true, 0))
        assertEquals(listOf("5", "4", "3", "2", "1"), newer.messages.map { it.id })
        assertEquals("sent", newer.messages[1].state)
        assertFalse("the beginning is already here", newer.hasMore)
        assertEquals(newer, newer.with(SmsPage("other", listOf(message(9)), true, 0)))
    }

    @Test
    fun numbersMatchWithAndWithoutTheCountry() {
        assertTrue(sameNumber("+91 98765 43210", "09876543210"))
        assertFalse(sameNumber("+91 98765 43210", "98765 43211"))
        assertFalse(sameNumber("12345", "912345"))
        assertFalse(sameNumber(null, "1"))
    }
}
