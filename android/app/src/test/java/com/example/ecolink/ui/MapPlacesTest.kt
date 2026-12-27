package com.example.ecolink.ui

import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.core.StreamKind
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.ui.devices.Traffic
import com.example.ecolink.ui.devices.isLastStepOverBluetooth
import com.example.ecolink.ui.devices.mapPlaces
import com.example.ecolink.ui.devices.trafficOf
import com.example.ecolink.ui.devices.wayTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapPlacesTest {
    private fun device(id: String, address: String? = "10.0.0.1:47800") = LinkedDevice(
        PeerRecord(id, id, DeviceKind.PHONE, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList(), ByteArray(0)),
        address,
    )

    private fun way(id: String, all: List<LinkedDevice>) =
        wayTo(all.first { it.peer.deviceId == id }, all).map { it.peer.deviceId }

    @Test
    fun `a way names the devices in between in their order`() {
        val all = listOf(device("far", "relay:mid"), device("mid", "relay:near"), device("near"))
        assertEquals(listOf("near", "mid", "far"), way("far", all))
        assertEquals(listOf("near"), way("near", all))
    }

    @Test
    fun `a device in between that is gone, or a circle, does no harm`() {
        assertEquals(listOf("a"), way("a", listOf(device("a", "relay:x"))))
        assertEquals(listOf("a"), way("a", listOf(device("a", "relay:b"), device("b", null))))
        val circle = listOf(device("a", "relay:b"), device("b", "relay:a"))
        assertEquals(listOf("b", "a"), way("a", circle))
        mapPlaces(circle)
    }

    @Test
    fun `only the step that uses Bluetooth is shown as slow`() {
        val own = listOf(device("near", "bluetooth"), device("far", "bluetooth:near"))
        assertTrue(isLastStepOverBluetooth(own[0], own))
        assertFalse(isLastStepOverBluetooth(own[1], own))
        val other = listOf(device("near"), device("far", "bluetooth:near"))
        assertFalse(isLastStepOverBluetooth(other[0], other))
        assertTrue(isLastStepOverBluetooth(other[1], other))
    }

    @Test
    fun `two devices behind each other stand in the order of the connection`() {
        val places = mapPlaces(listOf(device("far", "relay:near"), device("near")))
        val x = listOf(places.own, places.others.getValue("near"), places.others.getValue("far")).map { it.x }
        assertEquals(x.sorted(), x)
        assertEquals(1, places.rows)
    }

    @Test
    fun `devices that belong together are neighbours, and every place is used once`() {
        for (count in 1..14) {
            val all = List(count) { device("$it", if (it % 3 == 2) "relay:0" else "10.0.0.1:1") }
            val places = mapPlaces(all)
            assertEquals(count, places.others.values.toSet().size)
            assertFalse(places.own in places.others.values)
        }
        val four = mapPlaces(listOf(device("a"), device("b"), device("hub"), device("far", "relay:hub")))
        assertEquals(four.others.getValue("hub").x, four.others.getValue("far").x)
    }

    @Test
    fun `traffic has a direction`() {
        fun file(id: String, outgoing: Boolean, state: TransferState = TransferState.RUNNING) =
            Transfer("$id$outgoing", id, "a", outgoing, state, 9u, 1u, null, null)
        val files = listOf(file("a", true), file("b", true), file("b", false), file("c", true, TransferState.PAUSED))
        val streams = setOf(StreamKey("d", StreamKind.SCREEN, incoming = true))
        assertEquals(
            mapOf("a" to Traffic(sends = true), "b" to Traffic(true, true), "d" to Traffic(receives = true)),
            trafficOf(files, streams),
        )
    }
}
