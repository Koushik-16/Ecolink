package com.example.ecolink.history

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvTest {
    @Test
    fun fieldsAreQuotedAndNeverRunAsFormulas() {
        assertEquals("Desk", csvField("Desk"))
        assertEquals("\"Desk, big\"", csvField("Desk, big"))
        assertEquals("\"my \"\"Desk\"\"\"", csvField("my \"Desk\""))
        assertEquals("'=1+1", csvField("=1+1"))
        assertEquals("\"'@a,b\"", csvField("@a,b"))
    }
}
