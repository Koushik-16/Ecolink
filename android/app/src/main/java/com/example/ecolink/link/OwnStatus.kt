package com.example.ecolink.link

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import com.example.ecolink.core.DeviceStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject

/** Received files; visible to the user in the Downloads folder. */
val receiveFolder: File
    get() = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "EcoLink",
    )

/** Watches battery, storage, network and sound of this device. */
class OwnStatus @Inject constructor(@ApplicationContext private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val telephony = context.getSystemService(TelephonyManager::class.java)
        .takeIf { context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS) }
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var network: NetworkCapabilities? = null

    @Volatile
    private var battery: Intent? = null
    private var report: (DeviceStatus) -> Unit = {}
    private var features: () -> List<String> = { emptyList() }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            battery = intent
            report(read())
        }
    }

    private val soundReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = report(read())
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
            changed(capabilities)

        override fun onLost(network: Network) = changed(null)

        private fun changed(capabilities: NetworkCapabilities?) {
            network = capabilities
            report(read())
        }
    }

    private val signalCallback = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength) = report(read())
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
        val sound = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION).apply {
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(VOLUME_CHANGED)
        }
        context.registerReceiver(soundReceiver, sound, Context.RECEIVER_NOT_EXPORTED)
        connectivity.registerDefaultNetworkCallback(networkCallback)
        telephony?.registerTelephonyCallback(worker, signalCallback)
    }

    /** Call when something changed that Android does not announce, such as a permission. */
    fun refresh() = report(read())

    fun stop() {
        context.unregisterReceiver(batteryReceiver)
        audio.unregisterAudioDeviceCallback(audioCallback)
        context.unregisterReceiver(soundReceiver)
        connectivity.unregisterNetworkCallback(networkCallback)
        telephony?.unregisterTelephonyCallback(signalCallback)
    }

    private fun read(): DeviceStatus {
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val storage = StatFs(Environment.getDataDirectory().path)
        val headphones = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).find {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        val online = network
        val onWifi = online?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val stream = AudioManager.STREAM_MUSIC
        val least = audio.getStreamMinVolume(stream)
        val volume = (audio.getStreamVolume(stream) - least) * 100 / (audio.getStreamMaxVolume(stream) - least)
            .coerceAtLeast(1)
        return DeviceStatus(
            batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale).toUInt() else null,
            charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
            // Rounded, because it changes all the time and every change is sent.
            storageFree = (storage.availableBytes / STORAGE_STEP * STORAGE_STEP).toULong(),
            storageTotal = storage.totalBytes.toULong(),
            headphones = headphones?.productName?.toString().orEmpty(),
            features = features(),
            network = when {
                online == null -> ""
                onWifi -> "wifi"
                online.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                online.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> ""
            },
            wifiSignal = online?.signalStrength
                ?.takeIf { onWifi && it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED }?.let(::bars),
            mobileSignal = mobileBars(),
            ringer = when (audio.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> "normal"
            },
            volumePercent = volume.coerceIn(0, 100).toUInt(),
            doNotDisturb = notifications.currentInterruptionFilter.let {
                it != NotificationManager.INTERRUPTION_FILTER_ALL &&
                    it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            },
            muted = audio.isStreamMute(stream),
            outputs = emptyList(),
        )
    }

    private fun bars(rssi: Int): UInt =
        (wifi.calculateSignalLevel(rssi) * 4 / wifi.maxSignalLevel.coerceAtLeast(1)).coerceIn(0, 4).toUInt()

    private fun mobileBars(): UInt? = try {
        telephony?.takeIf { it.simState == TelephonyManager.SIM_STATE_READY }
            ?.signalStrength?.level?.coerceIn(0, 4)?.toUInt()
    } catch (_: RuntimeException) {
        null // Some brands ask for a permission here.
    }

    private companion object {
        const val STORAGE_STEP = 100_000_000L

        // Not part of the public API, but sent by every version of Android.
        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    }
}
