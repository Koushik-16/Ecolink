package com.example.ecolink.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import com.example.ecolink.core.DeviceStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject

/** Received files; visible to the user in the Downloads folder. */
val receiveFolder: File
    get() = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "EcoLink",
    )

/** Watches battery, storage and headphones of this device. */
class OwnStatus @Inject constructor(@ApplicationContext private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var battery: Intent? = null
    private var report: (DeviceStatus) -> Unit = {}
    private var features: () -> List<String> = { emptyList() }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            battery = intent
            report(read())
        }
    }

    private val audioCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) = report(read())
        override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) = report(read())
    }

    /** Calls [onChange] now and after every change. */
    fun start(features: () -> List<String>, onChange: (DeviceStatus) -> Unit) {
        this.features = features
        report = onChange
        // Android repeats the latest battery state right after registering.
        context.registerReceiver(
            batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED,
        )
        audio.registerAudioDeviceCallback(audioCallback, Handler(Looper.getMainLooper()))
    }

    /** Call when something changed that Android does not announce, such as a permission. */
    fun refresh() = report(read())

    fun stop() {
        context.unregisterReceiver(batteryReceiver)
        audio.unregisterAudioDeviceCallback(audioCallback)
    }

    private fun read(): DeviceStatus {
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val storage = StatFs(Environment.getDataDirectory().path)
        val headphones = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).find {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        return DeviceStatus(
            batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale).toUInt() else null,
            charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
            storageFree = storage.availableBytes.toULong(),
            storageTotal = storage.totalBytes.toULong(),
            headphones = headphones?.productName?.toString().orEmpty(),
            features = features(),
        )
    }
}
