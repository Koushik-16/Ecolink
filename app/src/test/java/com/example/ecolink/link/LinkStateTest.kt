package com.example.ecolink.link

import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.DeviceStatus
import com.example.ecolink.core.DisconnectReason
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.PeerRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkStateTest {
    private val desk = PeerRecord(
        "id-desk", "Desk", DeviceKind.PC, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList(),
    )
    private val paired = LinkState(LinkStatus.Running).after(NodeEvent.Paired(desk))
    private val connected = paired.after(NodeEvent.SessionUp("id-desk", "192.168.1.5:47800", listOf("files")))

    @Test
    fun `a session connects and disconnects its device`() {
        assertFalse(paired.devices.single().isConnected)
        assertTrue(connected.devices.single().isConnected)
        assertEquals(1, connected.connectedCount)
        val down = connected.after(NodeEvent.SessionDown("id-desk", DisconnectReason.LOST))
        assertEquals(paired, down)
    }

    @Test
    fun `new details keep the connection`() {
        val renamed = connected.after(NodeEvent.PeerUpdated(desk.copy(name = "Office")))
        assertEquals("Office", renamed.devices.single().peer.name)
        assertTrue(renamed.devices.single().isConnected)
    }

    @Test
    fun `pairing again does not duplicate a device`() {
        assertEquals(1, connected.after(NodeEvent.Paired(desk)).devices.size)
    }

    @Test
    fun `late latency does not revive a closed connection`() {
        val late = paired.after(NodeEvent.Latency("id-desk", 5u)).devices.single()
        assertFalse(late.isConnected)
        assertNull(late.latencyMs)
    }

    @Test
    fun `battery status lasts as long as the connection`() {
        val status = DeviceStatus(80u, charging = true, storageFree = 1u, storageTotal = 2u, headphones = "", features = emptyList())
        val known = connected.after(NodeEvent.Status("id-desk", status))
        assertEquals(status, known.devices.single().status)
        assertNull(paired.after(NodeEvent.Status("id-desk", status)).devices.single().status)
        val again = known.after(NodeEvent.SessionUp("id-desk", "192.168.1.6:47800", emptyList()))
        assertNull(again.devices.single().status)
    }

    @Test
    fun `searching stops when every device is connected`() {
        assertFalse(LinkState(LinkStatus.Running).isSearching)
        assertTrue(paired.isSearching)
        assertFalse(connected.isSearching)
        assertFalse(paired.copy(status = LinkStatus.Stopped).isSearching)
    }

    @Test
    fun `an unpaired device disappears`() {
        assertTrue(connected.after(NodeEvent.PeerRemoved("id-desk")).devices.isEmpty())
    }
}
