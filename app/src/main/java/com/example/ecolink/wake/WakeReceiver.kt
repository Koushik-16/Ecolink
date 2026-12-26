package com.example.ecolink.wake

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.ecolink.core.checkWakeCall
import com.example.ecolink.link.DeviceStore
import com.example.ecolink.link.LinkService
import com.example.ecolink.ui.setup.canUseLocalNetwork
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Android delivers Bluetooth wake-up calls here, starting the app if necessary. */
@AndroidEntryPoint
class WakeReceiver : BroadcastReceiver() {
    @Inject lateinit var store: DeviceStore
    @Inject lateinit var alert: WakeAlert

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STOP_RINGING -> alert.stop()
            ACTION_CALL -> {
                val calls = intent.calls()
                if (calls.isEmpty() || !store.hasPeers) return
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        answer(context, calls)
                    } catch (e: Exception) {
                        Log.e(TAG, "The wake-up call could not be checked", e)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    private fun Intent.calls(): List<ByteArray> = getParcelableArrayListExtra(
        BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java,
    ).orEmpty()
        .mapNotNull { it.scanRecord?.getManufacturerSpecificData(WakeRadio.COMPANY_ID) }
        .distinctBy { it.toList() }

    private fun answer(context: Context, calls: List<ByteArray>) {
        val saved = store.load()
        val callerId = calls.firstNotNullOfOrNull { checkWakeCall(saved.identity, saved.peers, it) }
        val caller = saved.peers.find { it.deviceId == callerId } ?: return
        alert.ring(caller.deviceId, caller.name, overBluetooth = true)
        if (!context.canUseLocalNetwork()) return
        try {
            LinkService.start(context)
        } catch (e: IllegalStateException) {
            // Android may forbid this in the background. The device rings anyway,
            // and tapping the notification opens the app and connects.
            Log.w(TAG, "The link cannot start in the background now", e)
        }
    }

    companion object {
        private const val TAG = "WakeReceiver"
        const val ACTION_CALL = "com.example.ecolink.WAKE_CALL"
        const val ACTION_STOP_RINGING = "com.example.ecolink.STOP_RINGING"
    }
}
