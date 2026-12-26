package com.example.ecolink.files

import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferListTest {
    private fun transfer(id: String, state: TransferState) =
        Transfer(id, "device", "a.txt", true, state, 10u, 0u, null, null)

    @Test
    fun updatesKeepTheirPlaceAndNewOnesComeFirst() {
        val list = emptyList<Transfer>()
            .with(transfer("1", TransferState.RUNNING))
            .with(transfer("2", TransferState.WAITING))
            .with(transfer("1", TransferState.DONE))
        assertEquals(listOf("2", "1"), list.map { it.id })
        assertEquals(TransferState.DONE, list.last().state)
    }

    @Test
    fun oldFinishedTransfersAreForgottenButActiveOnesNever() {
        var list = listOf(transfer("active", TransferState.PAUSED))
        repeat(500) { list = list.with(transfer("$it", TransferState.DONE)) }
        assertEquals(201, list.size)
        assertTrue(list.any { it.id == "active" })
        assertEquals("499", list.first().id)
    }
}
