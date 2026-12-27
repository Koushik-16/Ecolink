package com.example.ecolink

import com.example.ecolink.calls.routeTo
import com.example.ecolink.core.CallRoute
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.streams.BitrateControl
import com.example.ecolink.streams.fitSize
import com.example.ecolink.ui.device.Control
import com.example.ecolink.ui.device.controlsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlsTest {
    private val all = setOf("screen", "camera", "microphone", "system_audio", "speaker")

    private fun device(kind: DeviceKind, vararg features: String, connected: Boolean = true) = LinkedDevice(
        PeerRecord("id", "Name", kind, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList(), ByteArray(0)),
        address = if (connected) "192.168.1.5:47800" else null,
        features = features.toSet(),
    )

    @Test
    fun onlyFilesCanWaitForADeviceThatIsAway() {
        val away = device(DeviceKind.PC, "files", "browse", "speaker", connected = false)
        assertEquals(
            listOf(Control.Ring, Control.SendPhotos, Control.SendFiles, Control.SendFolder),
            controlsFor(away, all),
        )
    }

    @Test
    fun aPcWithoutSoundOffersNoSound() {
        val pc = device(DeviceKind.PC, "files", "browse", "clipboard")
        assertEquals(
            listOf(
                Control.Browse, Control.Ring,
                Control.SendPhotos, Control.SendFiles, Control.SendFolder, Control.SendClipboard,
                Control.NewPhotos,
                Control.ShareScreen, Control.ShareCamera,
            ),
            controlsFor(pc, all),
        )
    }

    @Test
    fun aPcOverBluetoothShowsNoPictures() {
        for (address in listOf("bluetooth", "bluetooth:hub")) {
            val pc = device(DeviceKind.PC, "clipboard").copy(address = address)
            assertEquals(listOf(Control.Ring, Control.SendClipboard), controlsFor(pc, all))
        }
    }

    @Test
    fun callsAppearForEveryPhoneEvenBeforeTheyAreAllowed() {
        assertEquals(listOf(Control.Calls, Control.Ring), controlsFor(device(DeviceKind.PHONE, "calls", "dialer"), all))
        assertEquals(listOf(Control.Calls, Control.Ring), controlsFor(device(DeviceKind.PHONE, "calls_off"), all))
        assertEquals(listOf(Control.Ring), controlsFor(device(DeviceKind.TABLET), all))
    }

    @Test
    fun missingHardwareOnThisDeviceHidesControls() {
        val pc = device(DeviceKind.PC, "speaker", "system_audio")
        assertEquals(listOf(Control.Ring, Control.ShareScreen), controlsFor(pc, setOf("screen")))
    }

    @Test
    fun aTabletMirrorsAPhoneAndItsApps() {
        val phone = device(DeviceKind.PHONE, "screen", "apps", "sms", "viewer")
        assertEquals(
            listOf(
                Control.MirrorScreen, Control.Apps, Control.Messages, Control.Ring,
                Control.ShareScreen, Control.ShareCamera,
            ),
            controlsFor(phone, all),
        )
    }

    @Test
    fun aPcOffersTouchpadAndPingAndAPhonePhotos() {
        val pc = device(DeviceKind.PC, "touchpad", "ping")
        assertEquals(listOf(Control.Remote, Control.Ring, Control.Ping), controlsFor(pc, emptySet()))
        val phone = device(DeviceKind.PHONE, "capture")
        assertEquals(listOf(Control.TakePhoto, Control.Ring), controlsFor(phone, emptySet()))
    }

    @Test
    fun aCallMovesOnlyToTheHeadsetWithTheNameOfTheDevice() {
        val routes = listOf(
            CallRoute("1", "Earpiece", "earpiece", true),
            CallRoute("2", "Office-PC", "bluetooth", false),
        )
        assertEquals("2", routeTo("OFFICE-PC", routes)?.id)
        assertEquals(null, routeTo("Earpiece", routes))
    }

    @Test
    fun bitrateFallsQuicklyAndRecoversSlowly() {
        var now = 0L
        val control = BitrateControl(10_000_000) { now }
        assertTrue(control.onDropped())
        assertEquals(6_000_000, control.bitrate)
        assertFalse("one congestion counts once", control.onDropped())
        now += 1000
        assertFalse(control.onSent())
        repeat(20) {
            now += 2000
            control.onSent()
        }
        assertEquals(10_000_000, control.bitrate)
        repeat(50) {
            now += 1000
            control.onDropped()
        }
        assertEquals(500_000, control.bitrate)
    }

    @Test
    fun picturesKeepTheirShape() {
        assertEquals(1920 to 1080, fitSize(1920, 1080, 1920))
        assertEquals(864 to 1920, fitSize(1080, 2400, 1920))
        assertEquals(1080 to 2400, fitSize(1080, 2400, 0))
    }
}
