package com.example.ecolink.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.example.ecolink.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Notifications for windows that Android does not let EcoLink open by itself now. */
class Offer @Inject constructor(@ApplicationContext private val context: Context) {
    /** Shows a notification that opens [intent]. There is one for each [id]. */
    fun show(id: String, title: String, text: String, intent: Intent) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.links_channel), NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(context, id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_link)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        notifications.notify(id, NOTIFICATION, notification)
    }

    private companion object {
        const val CHANNEL = "links"
        const val NOTIFICATION = 40
    }
}
