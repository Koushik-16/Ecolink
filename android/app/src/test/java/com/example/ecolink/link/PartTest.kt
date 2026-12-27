package com.example.ecolink.link

import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.DeviceStatus
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.core.PointerInput
import com.example.ecolink.core.StreamKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartTest {
    private val all = Part.entries.flatMap { it.features } + listOf("viewer", "speaker", "ping")
    private val phone = PeerRecord(
        "id-phone", "Pocket", DeviceKind.PHONE, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList(), ByteArray(0),
    )
    private val connected = LinkState(LinkStatus.Running).after(NodeEvent.Paired(phone))
        .after(NodeEvent.SessionUp("id-phone", "192.168.1.5:47800", listOf("files", "browse", "sms", "ping")))

    private fun status(vararg features: String) = NodeEvent.Status(
        "id-phone",
        DeviceStatus(80u, false, 0u, 0u, "", features.toList(), "wifi", 3u, null, "", null, false, false, emptyList()),
    )

    @Test
    fun `everything is on at first and a feature belongs to one part only`() {
        assertEquals(all.toSet(), usable(all, emptySet()))
        assertEquals(all.size, all.toSet().size)
        assertEquals(Part.entries.size, Part.entries.map { it.key }.toSet().size)
    }

    @Test
    fun `what is turned off is no longer offered`() {
        val left = usable(all, setOf(Part.Calls, Part.Messages))
        assertEquals(all.toSet() - setOf("calls", "dialer", "calls_off", "call_audio", "sms"), left)
        assertEquals(setOf("ping"), usable(all, Part.entries.toSet()))
    }

    @Test
    fun `browsing needs files`() {
        assertFalse("browse" in usable(all, setOf(Part.Files)))
        assertTrue("files" in usable(all, setOf(Part.Browse)))
        assertFalse(Part.Browse.isOn(setOf(Part.Files)))
    }

    @Test
    fun `pictures and sound can be shown while one source is on`() {
        assertTrue("viewer" in usable(all, setOf(Part.Screen)))
        assertFalse("viewer" in usable(all, setOf(Part.Screen, Part.Camera)))
        assertTrue("speaker" in usable(all, setOf(Part.Microphone)))
        assertFalse("speaker" in usable(all, setOf(Part.Sound, Part.Microphone)))
        assertEquals(4, StreamKind.entries.map { it.part }.toSet().size)
    }

    @Test
    fun `a ping always arrives, and only the screen can be touched here`() {
        assertTrue(FeatureMessage.Ping("").parts.isEmpty())
        val touch = FeatureMessage.PointerInput(PointerInput("click", 0f, 0f, 0f, 0f, 0u, "", 0f))
        assertEquals(setOf(Part.Control, Part.Screen), touch.parts)
        assertEquals(setOf(Part.Screen), touch.partsHere)
    }

    @Test
    fun `turned off here means not usable on any device`() {
        val off = connected.withOff(setOf(Part.Messages))
        assertEquals(setOf("files", "browse", "ping"), off.devices.single().features)
        assertEquals(mapOf("id-phone" to setOf("sms")), off.lostSince(connected))
        assertEquals(mapOf("id-phone" to setOf("sms")), off.withOff(emptySet()).gainedSince(off))
        // Still off after the device connects again.
        val again = off.after(NodeEvent.SessionUp("id-phone", "relay:x", listOf("sms", "ping")))
        assertEquals(setOf("ping"), again.devices.single().features)
    }

    @Test
    fun `a device that turns something off or on is noticed`() {
        val less = connected.after(status("files", "ping"))
        assertEquals(mapOf("id-phone" to setOf("browse", "sms")), less.lostSince(connected))
        assertTrue(less.gainedSince(connected).isEmpty())
        val more = less.after(status("files", "ping", "sms"))
        assertEquals(mapOf("id-phone" to setOf("sms")), more.gainedSince(less))
    }

    @Test
    fun `connecting is not a change of features`() {
        val apart = LinkState(LinkStatus.Running).after(NodeEvent.Paired(phone))
        assertTrue(connected.gainedSince(apart).isEmpty())
        assertTrue(apart.lostSince(connected).isEmpty())
    }
}
