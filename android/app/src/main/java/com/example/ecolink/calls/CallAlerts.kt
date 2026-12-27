package com.example.ecolink.calls

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.CallsInfo
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** The call notification of this device, needed while EcoLink is the phone app. */
class OwnCallAlert @Inject constructor(@ApplicationContext private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    init {
        // Android itself plays the ringtone.
        val channel = NotificationChannel(
            CHANNEL, context.getString(R.string.calls_channel), NotificationManager.IMPORTANCE_HIGH,
        )
        channel.setSound(null, null)
        notifications.createNotificationChannel(channel)
    }

    fun show(info: CallsInfo) {
        val call = info.calls.find { it.state == "ringing" } ?: info.calls.firstOrNull() ?: return hide()
        val open = PendingIntent.getActivity(
            context, 0, CallActivity.intent(context), PendingIntent.FLAG_IMMUTABLE,
        )
        val person = Person.Builder().setName(call.title(context)).setImportant(true).build()
        val style = if (call.state == "ringing") {
            Notification.CallStyle.forIncomingCall(
                person, CallAction.intent(context, null, call.id, "reject"),
                CallAction.intent(context, null, call.id, "answer"),
            )
        } else {
            Notification.CallStyle.forOngoingCall(person, CallAction.intent(context, null, call.id, "hang_up"))
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentIntent(open)
            .setFullScreenIntent(open, call.state == "ringing")
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setOnlyAlertOnce(call.state != "ringing")
            .setStyle(style)
            .build()
        notifications.notify(NOTIFICATION, notification)
    }

    fun hide() = notifications.cancel(NOTIFICATION)

    private companion object {
        const val CHANNEL = "own_calls"
        const val NOTIFICATION = 20
    }
}

/** Another device wants to make calls, but the user has not allowed that yet. */
class CallPermissionAlert @Inject constructor(@ApplicationContext private val context: Context) {
    fun show(deviceName: String) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL, context.getString(R.string.calls_permission_channel), NotificationManager.IMPORTANCE_HIGH,
            )
        )
        val open = PendingIntent.getActivity(
            context, 1, MainActivity.settings(context), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(context.getString(R.string.calls_permission_title, deviceName))
            .setContentText(context.getString(R.string.calls_permission_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        notifications.notify(NOTIFICATION, notification)
    }

    private companion object {
        const val CHANNEL = "call_permission"
        const val NOTIFICATION = 22
    }
}

/** Rings while a connected phone rings. */
class RemoteCallAlert @Inject constructor(@ApplicationContext private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    fun show(deviceId: String, deviceName: String, info: CallsInfo) {
        val call = info.calls.find { it.state == "ringing" }
        if (call == null) {
            notifications.cancel(deviceId, NOTIFICATION)
            return
        }
        createChannel()
        val open = PendingIntent.getActivity(
            context, 2, MainActivity.calls(context, deviceId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun action(title: Int, name: String) = Notification.Action.Builder(
            null, context.getString(title), CallAction.intent(context, deviceId, call.id, name),
        ).build()
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(call.title(context))
            .setContentText(context.getString(R.string.calls_incoming_on, deviceName))
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_CALL)
            .setTimeoutAfter(90_000)
            .addAction(action(R.string.calls_reject, "reject"))
            .addAction(action(R.string.calls_answer, "answer"))
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        notifications.notify(deviceId, NOTIFICATION, notification)
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL, context.getString(R.string.calls_remote_channel), NotificationManager.IMPORTANCE_HIGH,
        )
        channel.setSound(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build(),
        )
        notifications.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL = "remote_calls"
        const val NOTIFICATION = 21
    }
}

fun CallInfo.title(context: Context): String =
    name.ifEmpty { number }.ifEmpty { context.getString(R.string.calls_unknown) }

/** Buttons of the call notifications. */
@AndroidEntryPoint
class CallAction : BroadcastReceiver() {
    @Inject lateinit var center: CallCenter

    override fun onReceive(context: Context, intent: Intent) {
        val input = CallInput(
            intent.getStringExtra(ACTION).orEmpty(), intent.getStringExtra(CALL).orEmpty(), "",
        )
        val device = intent.getStringExtra(DEVICE)
        if (device == null) center.run(input) else center.send(device, input)
    }

    companion object {
        private const val DEVICE = "device"
        private const val CALL = "call"
        private const val ACTION = "action"

        /** [deviceId] is null for calls on this device. */
        fun intent(context: Context, deviceId: String?, callId: String, action: String): PendingIntent {
            val intent = Intent(context, CallAction::class.java)
                .setAction("$deviceId/$callId/$action") // Makes each one a separate PendingIntent.
                .putExtra(DEVICE, deviceId).putExtra(CALL, callId).putExtra(ACTION, action)
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
