package com.example.ecolink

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
        PeerRecord("id", "Name", kind, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList()),
        address = if (connected) "192.168.1.5:47800" else null,
        features = features.toSet(),
    )

    @Test
    fun onlyFilesCanWaitForADeviceThatIsAway() {
        val away = device(DeviceKind.PC, "files", "browse", "speaker", connected = false)
        assertEquals(
            listOf(Control.SendPhotos, Control.SendFiles, Control.SendFolder),
            controlsFor(away, all, DeviceKind.PHONE),
        )
    }

    @Test
    fun aPcWithoutSoundOffersNoSound() {
        val pc = device(DeviceKind.PC, "files", "browse", "clipboard")
        assertEquals(
            listOf(
                Control.SendPhotos, Control.SendFiles, Control.SendFolder, Control.SendClipboard,
                Control.Browse, Control.NewPhotos,
                Control.ShareScreen, Control.ShareCamera,
            ),
            controlsFor(pc, all, DeviceKind.PHONE),
        )
    }

    @Test
    fun callsOfAPhoneAppearOnATabletOnly() {
        val phone = device(DeviceKind.PHONE, "calls")
        assertEquals(listOf(Control.Calls), controlsFor(phone, all, DeviceKind.TABLET))
        assertEquals(emptyList<Control>(), controlsFor(phone, all, DeviceKind.PHONE))
    }

    @Test
    fun missingHardwareOnThisDeviceHidesControls() {
        val pc = device(DeviceKind.PC, "speaker", "system_audio")
        assertEquals(listOf(Control.ShareScreen), controlsFor(pc, setOf("screen"), DeviceKind.TABLET))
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
