package com.example.ecolink.sms

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import com.example.ecolink.core.SmsThread
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** The conversation with a message that has just come, if there is one. */
fun newMessage(before: List<SmsThread>, now: List<SmsThread>): SmsThread? {
    val known = before.associateBy { it.id }
    return now.filter { it.unread > 0u && it.unread > (known[it.id]?.unread ?: 0u) }.maxByOrNull { it.atMs }
}

/** Tells about new text messages on a connected phone. */
class SmsAlert @Inject constructor(@ApplicationContext private val context: Context) {
    fun show(deviceId: String, deviceName: String, thread: SmsThread) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.sms_channel), NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, 3, MainActivity.messages(context, deviceId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_chat)
            .setContentTitle(thread.name.ifEmpty { thread.numbers.joinToString() })
            .setContentText(thread.lastText)
            .setSubText(deviceName)
            .setStyle(Notification.BigTextStyle().bigText(thread.lastText))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        notifications.notify("$deviceId/${thread.id}", NOTIFICATION, notification)
    }

    private companion object {
        const val CHANNEL = "texts"
        const val NOTIFICATION = 50
    }
}
