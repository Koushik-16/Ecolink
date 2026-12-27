package com.example.ecolink.wake

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Rings like an alarm, so a call is also heard in silent mode. */
@Singleton
class WakeAlert @Inject constructor(@ApplicationContext private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val filter = RingFilter(SystemClock::elapsedRealtime)

    fun ring(callerId: String, callerName: String, overBluetooth: Boolean) {
        if (!filter.shouldRing(callerId, overBluetooth)) return
        createChannel()
        val openApp = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, WakeReceiver::class.java).setAction(WakeReceiver.ACTION_STOP_RINGING),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_link)
            .setContentTitle(context.getString(R.string.wake_title))
            .setContentText(context.getString(R.string.wake_text, callerName))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setTimeoutAfter(RING_MS)
            .addAction(0, context.getString(R.string.wake_stop), stop)
            .build()
        // Repeats the sound until the user reacts or the time is over.
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        notifications.notify(NOTIFICATION, notification)
    }

    fun stop() = notifications.cancel(NOTIFICATION)

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL, context.getString(R.string.wake_channel), NotificationManager.IMPORTANCE_HIGH,
        )
        channel.setSound(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
        )
        channel.enableVibration(true)
        notifications.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL = "wake"
        const val NOTIFICATION = 2
        const val RING_MS = 60_000L
    }
}
