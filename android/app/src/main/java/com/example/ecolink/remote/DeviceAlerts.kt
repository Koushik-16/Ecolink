package com.example.ecolink.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import com.example.ecolink.core.CaptureRequest
import com.example.ecolink.core.DeviceStatus
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.NotificationInfo
import com.example.ecolink.core.NotificationInput
import com.example.ecolink.link.Feature
import com.example.ecolink.link.Front
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.Offer
import com.example.ecolink.link.Part
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Decides when a device is reported as nearly empty: once, until it has been charged. */
class LowBattery {
    private val reported = mutableSetOf<String>()

    fun shouldReport(deviceId: String, status: DeviceStatus): Boolean {
        val percent = status.batteryPercent?.toInt() ?: return false
        if (status.charging || percent > OKAY) reported -= deviceId
        return !status.charging && percent <= LOW && reported.add(deviceId)
    }

    private companion object {
        const val LOW = 15
        const val OKAY = 20
    }
}

/** What other devices tell the user here: a ping, a low battery, notifications of the PC, a wanted photo. */
@Singleton
class DeviceAlerts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val front: Front,
    private val offer: Offer,
) : Feature {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val lowBattery = LowBattery()
    private var isWatching = false

    /** Notifications of PCs that are shown now: the device and the key. */
    private val shown = mutableSetOf<Pair<String, String>>()

    private val hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    override val abilities: Set<String> = if (hasCamera) setOf("ping", "capture") else setOf("ping")

    /** The user has swiped a notification of the PC away. */
    private val dismissed = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.getStringExtra(DEVICE) ?: return
            val key = intent.getStringExtra(KEY) ?: return
            synchronized(shown) { shown -= device to key }
            link.send(device, FeatureMessage.NotificationInput(NotificationInput(key, null, "")))
        }
    }

    override fun onStart(node: Node) {
        if (isWatching) return
        isWatching = true
        context.registerReceiver(dismissed, IntentFilter(ACTION_DISMISSED), Context.RECEIVER_NOT_EXPORTED)
    }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.Status -> if (lowBattery.shouldReport(event.deviceId, event.status)) {
                val percent = event.status.batteryPercent?.toInt() ?: 0
                notify(
                    "battery/${event.deviceId}", builder(BATTERY, R.string.alerts_battery_channel)
                        .setSmallIcon(R.drawable.ic_battery)
                        .setContentTitle(context.getString(R.string.alerts_battery_title, nameOf(event.deviceId)))
                        .setContentText(context.getString(R.string.alerts_battery_text, percent))
                        .setContentIntent(openApp()),
                )
            }
            is NodeEvent.SessionDown -> forget(event.deviceId)
            is NodeEvent.PeerRemoved -> forget(event.deviceId)
            is NodeEvent.Message -> when (val message = event.message) {
                is FeatureMessage.Ping -> notify(
                    "ping/${event.deviceId}", builder(PING, R.string.alerts_ping_channel)
                        .setSmallIcon(R.drawable.ic_link)
                        .setContentTitle(context.getString(R.string.alerts_ping_title, nameOf(event.deviceId)))
                        .setContentText(message.v1.take(MAX_TEXT).ifEmpty { context.getString(R.string.alerts_ping_text) })
                        .setContentIntent(openApp()),
                )
                is FeatureMessage.Capture -> if (hasCamera && message.v1.kind == PHOTO) capture(event.deviceId)
                // Phones show their own notifications; only those of a PC are missing here.
                is FeatureMessage.NotificationPosted -> if (link.isPc(event.deviceId)) show(event.deviceId, message.v1)
                is FeatureMessage.NotificationRemoved -> remove(event.deviceId, message.v1)
                else -> Unit
            }
            else -> Unit
        }
    }

    override fun onGone(deviceId: String, gone: Set<String>) {
        if ("notifications" in gone) forget(deviceId)
    }

    override fun onTurnedOff(parts: Set<Part>) {
        if (Part.Notifications in parts) synchronized(shown) { shown.map { it.first }.toSet() }.forEach(::forget)
    }

    fun ping(deviceId: String): Boolean = link.send(deviceId, FeatureMessage.Ping(""))

    /** Asks another device to take a photo, which arrives as a file. */
    fun askForPhoto(deviceId: String): Boolean = link.send(deviceId, FeatureMessage.Capture(CaptureRequest(PHOTO)))

    private fun capture(deviceId: String) {
        val intent = CaptureActivity.intent(context, deviceId)
        if (front.canOpen) {
            context.startActivity(intent)
        } else {
            offer.show(
                "capture/$deviceId", context.getString(R.string.capture_title, nameOf(deviceId)),
                context.getString(R.string.capture_text), intent,
            )
        }
    }

    private fun show(deviceId: String, info: NotificationInfo) {
        // Those from before the connection would all arrive at once.
        val isNew = synchronized(shown) { deviceId to info.key !in shown }
        if (isNew && !info.alerting) return
        synchronized(shown) { shown += deviceId to info.key }
        val dismiss = PendingIntent.getBroadcast(
            context, 0,
            Intent(ACTION_DISMISSED).setPackage(context.packageName).setIdentifier("$deviceId/${info.key}")
                .putExtra(DEVICE, deviceId).putExtra(KEY, info.key),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = BitmapFactory.decodeByteArray(info.iconPng, 0, info.iconPng.size)
        val text = info.text.take(MAX_TEXT)
        notify(
            tag(deviceId, info.key), builder(PC, R.string.alerts_pc_channel)
                .setSmallIcon(R.drawable.ic_pc)
                .setLargeIcon(icon)
                .setContentTitle(info.title.ifEmpty { info.appName })
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSubText("${info.appName} · ${nameOf(deviceId)}")
                .setWhen(info.postedAtMs).setShowWhen(true)
                .setOnlyAlertOnce(!info.alerting)
                .setDeleteIntent(dismiss),
        )
    }

    private fun remove(deviceId: String, key: String) {
        if (synchronized(shown) { shown.remove(deviceId to key) }) notifications.cancel(tag(deviceId, key), NOTIFICATION)
    }

    private fun forget(deviceId: String) {
        val gone = synchronized(shown) { shown.filter { it.first == deviceId }.also(shown::removeAll) }
        gone.forEach { (device, key) -> notifications.cancel(tag(device, key), NOTIFICATION) }
    }

    private fun tag(deviceId: String, key: String) = "pc/$deviceId/$key"

    private fun builder(channel: String, name: Int): Notification.Builder {
        val importance = if (channel == PC) NotificationManager.IMPORTANCE_DEFAULT else NotificationManager.IMPORTANCE_HIGH
        notifications.createNotificationChannel(NotificationChannel(channel, context.getString(name), importance))
        return Notification.Builder(context, channel).setAutoCancel(true)
    }

    private fun notify(tag: String, notification: Notification.Builder) =
        notifications.notify(tag, NOTIFICATION, notification.build())

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun nameOf(deviceId: String) =
        link.state.value.devices.find { it.peer.deviceId == deviceId }?.label.orEmpty()

    private companion object {
        const val ACTION_DISMISSED = "com.example.ecolink.PC_NOTIFICATION_DISMISSED"
        const val DEVICE = "device"
        const val KEY = "key"
        const val PHOTO = "photo"
        const val PING = "ping"
        const val BATTERY = "battery"
        const val PC = "pc"
        const val NOTIFICATION = 60
        const val MAX_TEXT = 1000
    }
}
