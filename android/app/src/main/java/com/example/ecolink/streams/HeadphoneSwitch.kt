package com.example.ecolink.streams

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
import com.example.ecolink.R
import com.example.ecolink.Settings
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.SettingInput
import com.example.ecolink.core.StreamKind
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkedDevice
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bluetooth headphones for all devices. Android lets no app connect or disconnect
 * them, so they stay where they are and the sound of this device is sent there.
 */
@Singleton
class HeadphoneSwitch @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val streams: StreamCenter,
    private val settings: Settings,
) : Feature {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var isWatching = false
    private var isPlaying = false
    private var offeredAt = -PAUSE_MS

    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            val plays = configs.any { it.audioAttributes.usage in MUSIC }
            if (plays && !isPlaying) offer()
            if (!plays) notifications.cancel(OFFER)
            isPlaying = plays
        }
    }

    override fun onStart(node: Node) {
        if (isWatching) return
        isWatching = true
        audio.registerAudioPlaybackCallback(playback, Handler(Looper.getMainLooper()))
    }

    override fun onEvent(event: NodeEvent) {
        val message = event as? NodeEvent.Message ?: return
        val input = (message.message as? FeatureMessage.SettingInput)?.v1 ?: return
        if (input.setting != HEADPHONES) return
        val name = link.state.value.devices.find { it.peer.deviceId == message.deviceId }?.label ?: return
        // Only the user can do this on Android.
        val title = if (input.value == RELEASE) R.string.headphones_release else R.string.headphones_connect
        show(
            REQUEST, context.getString(title, name), context.getString(R.string.headphones_settings),
            Intent(ACTION_BLUETOOTH_SETTINGS),
        )
    }

    /** Something starts to play here, while the headphones are connected to another device. */
    private fun offer() {
        if (!settings.values.value.offerHeadphones || hasOwn()) return
        // The sound comes from another device, or is already on its way there.
        if (streams.running.value.keys.any { it.incoming || it.kind == StreamKind.SYSTEM_AUDIO }) return
        val now = SystemClock.elapsedRealtime()
        if (now - offeredAt < PAUSE_MS) return
        val holder = headphonesElsewhere(link.state.value.devices) ?: return
        offeredAt = now
        show(
            OFFER,
            context.getString(R.string.headphones_offer, holder.status?.headphones.orEmpty()),
            context.getString(R.string.headphones_offer_text, holder.label),
            StreamRequestActivity.intent(context, StreamKey(holder.peer.deviceId, StreamKind.SYSTEM_AUDIO)),
        )
    }

    fun hasOwn(): Boolean = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in ON_HEAD }

    /** Takes headphones from another device. A PC lets go of them alone; here the user has to connect them. */
    fun takeFrom(deviceId: String) = ask(deviceId, RELEASE)

    /** A PC with the feature [SWITCH] connects the headphones to itself. */
    fun giveTo(deviceId: String) = ask(deviceId, CONNECT)

    private fun ask(deviceId: String, what: String) =
        link.send(deviceId, FeatureMessage.SettingInput(SettingInput(HEADPHONES, what)))

    private fun show(id: Int, title: String, text: String, intent: Intent) {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.headphones_channel), NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        notifications.notify(id, notification)
    }

    companion object {
        /** Announced by a device that connects and disconnects its headphones when asked. */
        const val SWITCH = "headset_switch"
        private const val HEADPHONES = "headphones"
        private const val RELEASE = "release"
        private const val CONNECT = "connect"
        private const val CHANNEL = "headphones"
        private const val OFFER = 33
        private const val REQUEST = 34

        /** Who has ignored the offer is not asked again for every song. */
        private const val PAUSE_MS = 15 * 60_000L
        private val MUSIC = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME)
        private val ON_HEAD = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}

/** The connected device that has Bluetooth headphones. Sound over Bluetooth links would be too slow. */
fun headphonesElsewhere(devices: List<LinkedDevice>): LinkedDevice? =
    devices.find { it.isConnected && !it.isOverBluetooth && it.status?.headphones.orEmpty().isNotEmpty() }
