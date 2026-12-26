package com.example.ecolink

import com.example.ecolink.sms.SmsRow
import com.example.ecolink.sms.conversations
import org.junit.Assert.assertEquals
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
}
