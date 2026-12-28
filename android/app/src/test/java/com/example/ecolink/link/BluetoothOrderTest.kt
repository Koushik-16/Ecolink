package com.example.ecolink.link

import org.junit.Assert.assertEquals
import org.junit.Test

class BluetoothOrderTest {
    private val headphones = "01" to "Headphones"
    private val car = "02" to null
    private val laptop = "03" to "Laptop"
    private val tablet = "04" to "Tablet"

    private fun order(known: List<String>, missing: Set<String>) =
        listOf(headphones, car, laptop, tablet).sortedWith(bestFirst(known, missing))

    @Test
    fun aMissingDeviceComesFirst() =
        assertEquals(listOf(tablet, headphones, car, laptop), order(emptyList(), setOf("Tablet")))

    @Test
    fun devicesReachedBeforeComeNext() =
        assertEquals(listOf(tablet, laptop, headphones, car), order(listOf("03"), setOf("Tablet")))

    @Test
    fun theLastOneReachedWins() =
        assertEquals(listOf(tablet, laptop, headphones, car), order(listOf("04", "03"), setOf("Renamed")))
}
