package com.example.ecolink.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalNetworkTest {
    private val wifi = mapOf("wifi" to "wlan0")

    @Test
    fun `a hotspot without internet has to be chosen while mobile data is the default`() {
        assertEquals("wifi", chooseNetwork(wifi, "mobile", setOf("wlan0", "rmnet_data1")))
        assertEquals("wifi", chooseNetwork(wifi, null, setOf("wlan0")))
    }

    @Test
    fun `Android's choice is right when the Wi-Fi is the default`() {
        assertNull(chooseNetwork(wifi, "wifi", setOf("wlan0")))
    }

    @Test
    fun `the own hotspot needs no chosen network`() {
        assertNull(chooseNetwork(emptyMap(), "mobile", setOf("ap0")))
        assertNull(chooseNetwork(wifi, "mobile", setOf("wlan0", "ap0")))
    }

    @Test
    fun `a VPN does not count as a hotspot`() {
        assertEquals("wifi", chooseNetwork(wifi, "vpn", setOf("wlan0", "tun0")))
    }
}
