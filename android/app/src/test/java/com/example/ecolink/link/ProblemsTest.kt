package com.example.ecolink.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemsTest {
    @Test
    fun `nothing is wrong while everything works, or before the first device`() {
        assertTrue(problemsIn(Conditions()).isEmpty())
        val bad = Conditions(
            hasDevices = false, hasNetwork = false, staysOnline = false, isBluetoothOn = false, freeBytes = 0, showsNotifications = false,
        )
        assertTrue(problemsIn(bad).isEmpty())
    }

    @Test
    fun `a device that is only away is not a problem`() {
        assertTrue(problemsIn(Conditions(isMissingOne = true)).isEmpty())
    }

    @Test
    fun `Bluetooth and a VPN matter only while a device is missing`() {
        val now = Conditions(isBluetoothOn = false, hasVpn = true)
        assertTrue(problemsIn(now).isEmpty())
        assertEquals(listOf(Problem.BluetoothOff, Problem.Vpn), problemsIn(now.copy(isMissingOne = true)))
        assertEquals(listOf(Problem.NoNetwork, Problem.BluetoothOff), problemsIn(now.copy(hasNetwork = false, hasVpn = false)))
    }

    @Test
    fun `the permission is asked for only when Bluetooth is on`() {
        val now = Conditions(isMissingOne = true, isBluetoothAllowed = false)
        assertEquals(listOf(Problem.BluetoothNotAllowed), problemsIn(now))
        assertEquals(listOf(Problem.BluetoothOff), problemsIn(now.copy(isBluetoothOn = false)))
    }

    @Test
    fun `other problems show by themselves`() {
        assertEquals(listOf(Problem.StopsWhenLocked), problemsIn(Conditions(staysOnline = false)))
        assertEquals(listOf(Problem.StorageFull), problemsIn(Conditions(freeBytes = 100_000_000)))
        assertEquals(listOf(Problem.NoNotifications), problemsIn(Conditions(showsNotifications = false)))
        assertTrue(problemsIn(Conditions(drops = 2)).isEmpty())
        assertEquals(listOf(Problem.Unstable), problemsIn(Conditions(drops = 3)))
    }
}
