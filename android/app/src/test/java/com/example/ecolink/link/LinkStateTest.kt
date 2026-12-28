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
        "id-desk", "Desk", DeviceKind.PC, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList(), ByteArray(0),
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
    fun `the screen does not change while a lost connection may come back`() {
        val down = connected.after(NodeEvent.SessionDown("id-desk", DisconnectReason.LOST))
        val shown = down.steady(connected, setOf("id-desk")).devices.single()
        assertTrue(shown.isConnected && shown.isQuiet)
        assertEquals(connected.devices.single().features, shown.features)
        assertEquals(down, down.steady(connected, emptySet()))
        // It was not shown as connected before either.
        assertEquals(down, down.steady(paired, setOf("id-desk")))
        assertEquals(connected, connected.steady(connected, setOf("id-desk")))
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
    fun `a silent device is marked until it is heard again`() {
        val quiet = connected.withQuiet(setOf("id-desk"))
        assertTrue(quiet.devices.single().isQuiet)
        assertTrue(quiet.devices.single().isConnected)
        assertFalse(quiet.after(NodeEvent.Latency("id-desk", 5u)).devices.single().isQuiet)
        assertFalse(quiet.withQuiet(emptySet()).devices.single().isQuiet)
        assertFalse(paired.withQuiet(setOf("id-desk")).devices.single().isQuiet)
    }

    @Test
    fun `a new way keeps the status and names the device in between`() {
        val tablet = desk.copy(deviceId = "id-tab", name = "Tab", kind = DeviceKind.TABLET)
        val status = DeviceStatus(
            80u, false, 0u, 0u, "", emptyList(), "wifi", 3u, null, "", null, false, false, emptyList(),
        )
        val direct = connected.after(NodeEvent.Paired(tablet))
            .after(NodeEvent.SessionUp("id-tab", "192.168.1.6:47800", listOf("files")))
            .after(NodeEvent.Status("id-tab", status))
        val through = direct.after(NodeEvent.SessionUp("id-tab", "relay:id-desk", listOf("files")))
        val device = through.devices.last()
        assertEquals("Desk", device.through)
        assertEquals(status, device.status)
        assertFalse(device.isOverBluetooth)
        assertNull(direct.devices.last().through)
        val slow = through.after(NodeEvent.SessionUp("id-tab", "bluetooth:id-desk", listOf("files"))).devices.last()
        assertEquals("Desk", slow.through)
        assertTrue(slow.isOverBluetooth)
    }

    @Test
    fun `battery status lasts as long as the connection`() {
        val status = DeviceStatus(80u, true, 1u, 2u, "", emptyList(), "wifi", 3u, null, "normal", 50u, false, false, emptyList())
        val known = connected.after(NodeEvent.Status("id-desk", status))
        assertEquals(status, known.devices.single().status)
        assertNull(paired.after(NodeEvent.Status("id-desk", status)).devices.single().status)
        val again = known.after(NodeEvent.SessionDown("id-desk", DisconnectReason.LOST))
            .after(NodeEvent.SessionUp("id-desk", "192.168.1.6:47800", emptyList()))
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
    fun `devices with the same name get numbers in the order of pairing`() {
        val second = desk.copy(deviceId = "id-new", pairedAtMs = desk.pairedAtMs + 1)
        val third = desk.copy(deviceId = "id-other", name = "Other", pairedAtMs = 0)
        val all = paired.after(NodeEvent.Paired(second)).after(NodeEvent.Paired(third))
        val expected = mapOf("id-desk" to desk.name, "id-new" to "${desk.name} (2)", "id-other" to "Other")
        assertEquals(expected, all.devices.associate { it.peer.deviceId to it.label })
        val connected = all.after(NodeEvent.SessionUp("id-new", "192.168.1.7:47800", emptyList()))
        assertEquals(expected, connected.devices.associate { it.peer.deviceId to it.label })
        val left = connected.after(NodeEvent.PeerRemoved("id-desk"))
        assertEquals(desk.name, left.devices.first { it.peer.deviceId == "id-new" }.label)
    }

    @Test
    fun `a device on Bluetooth is connected but still searched in the network`() {
        val near = paired.after(NodeEvent.SessionUp("id-desk", "bluetooth", listOf("calls")))
        assertEquals(1, near.connectedCount)
        assertTrue(near.isSearching)
    }

    @Test
    fun `a disconnected device stays so until the user wants it again`() {
        val off = connected.withPaused(setOf("id-desk")).after(NodeEvent.SessionDown("id-desk", DisconnectReason.LOST))
        assertTrue(off.devices.single().isPaused)
        assertFalse("not searched", off.isSearching)
        assertFalse(off.withPaused(emptySet()).devices.single().isPaused)
        val again = off.after(NodeEvent.Paired(desk))
        assertFalse(again.devices.single().isPaused)
        assertTrue(again.paused.isEmpty())
        assertTrue(off.after(NodeEvent.PeerRemoved("id-desk")).paused.isEmpty())
    }

    @Test
    fun `an unpaired device disappears`() {
        assertTrue(connected.after(NodeEvent.PeerRemoved("id-desk")).devices.isEmpty())
    }
}
