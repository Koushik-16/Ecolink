package com.example.ecolink.wake

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay

/**
 * Bluetooth LE side of wake-up calls. Needs no Bluetooth pairing: the core signs
 * every call, and only the called device can recognise it.
 */
@Singleton
@SuppressLint("MissingPermission") // Every public function checks isAllowed.
class WakeRadio @Inject constructor(@ApplicationContext private val context: Context) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val isAllowed: Boolean get() = NEEDED.all(context::isGranted)

    val canCall: Boolean
        get() = isAllowed && adapter?.isEnabled == true && adapter.bluetoothLeAdvertiser != null

    /** Sends a call until cancelled or for at most 30 seconds. */
    suspend fun call(advertisement: ByteArray) {
        val advertiser = adapter?.bluetoothLeAdvertiser
        if (!canCall || advertiser == null) return
        // The classic format: devices with any Bluetooth version hear it, up to the newest.
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(CALL_MS.toInt())
            .build()
        val data = AdvertiseData.Builder().addManufacturerData(COMPANY_ID, advertisement).build()
        val callback = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "Bluetooth could not send the call, error $errorCode")
            }
        }
        try {
            advertiser.startAdvertising(settings, data, callback)
            delay(CALL_MS)
        } finally {
            advertiser.stopAdvertising(callback)
        }
    }

    /**
     * Asks Android to start [WakeReceiver] when a call is in the air. This keeps
     * working when the app's process is gone, until Bluetooth or the device restarts.
     */
    fun listen() {
        val scanner = adapter?.bluetoothLeScanner
        // While Bluetooth is off, some devices keep a part of it on that only the system may use.
        if (!isAllowed || scanner == null || adapter?.isEnabled != true) return
        val magic = byteArrayOf('E'.code.toByte(), 'L'.code.toByte(), 1)
        val filter = ScanFilter.Builder().setManufacturerData(COMPANY_ID, magic).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        ifOn {
            scanner.stopScan(scanIntent())
            val error = scanner.startScan(listOf(filter), settings, scanIntent())
            if (error != 0) Log.w(TAG, "Not listening for wake-up calls, error $error")
        }
    }

    fun stopListening() {
        if (isAllowed && adapter?.isEnabled == true) ifOn { adapter.bluetoothLeScanner?.stopScan(scanIntent()) }
    }

    /** Bluetooth can be turned off at any moment. Once it is on again, [listen] is called again. */
    private fun ifOn(action: () -> Unit) {
        try {
            action()
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth is just being turned off", e)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Bluetooth is just being turned off", e)
        }
    }

    // Mutable, because Android adds the scan results to it.
    private fun scanIntent() = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, WakeReceiver::class.java).setAction(WakeReceiver.ACTION_CALL),
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val TAG = "WakeRadio"
        private const val CALL_MS = 30_000L

        /** Reserved for uses without a registered company. */
        const val COMPANY_ID = 0xFFFF

        private val NEEDED =
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE)

        /** What to ask for: also what [com.example.ecolink.link.BluetoothLink] needs. Android asks only once for all. */
        val PERMISSIONS = NEEDED + Manifest.permission.BLUETOOTH_CONNECT
    }
}
