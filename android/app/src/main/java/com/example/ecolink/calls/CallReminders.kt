package com.example.ecolink.calls

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.ecolink.R
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Reminds the user to call somebody back. */
@Singleton
class CallReminders @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: DialerSettings,
) {
    fun add(number: String, name: String, at: Long) {
        val new = Reminder(number, name, at)
        settings.update { all -> all.copy(reminders = all.reminders.filter { it.number != number } + new) }
        schedule(new)
    }

    fun remove(number: String) {
        context.getSystemService(AlarmManager::class.java).cancel(alarm(number))
        settings.update { all -> all.copy(reminders = all.reminders.filter { it.number != number }) }
    }

    /** Android forgets alarms when it restarts. */
    fun restore() = settings.values.value.reminders.forEach(::schedule)

    // A few minutes later is fine, so no permission for exact alarms is needed.
    private fun schedule(reminder: Reminder) = context.getSystemService(AlarmManager::class.java)
        .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.at, alarm(reminder.number))

    private fun alarm(number: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(number).putExtra(NUMBER, number),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun show(number: String) {
        val reminder = settings.values.value.reminders.find { it.number == number } ?: return
        settings.update { it.copy(reminders = it.reminders - reminder) }
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.reminder_channel), NotificationManager.IMPORTANCE_HIGH)
        )
        val dial = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null), context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val open = PendingIntent.getActivity(context, number.hashCode(), dial, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(context.getString(R.string.reminder_title, reminder.name.ifEmpty { number }))
            .setContentText(settings.values.value.notes[numberKey(number)] ?: number)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        notifications.notify(number, NOTIFICATION, notification)
    }

    companion object {
        const val NUMBER = "number"
        private const val CHANNEL = "call_reminders"
        private const val NOTIFICATION = 23
    }
}

@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {
    @Inject lateinit var reminders: CallReminders

    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra(CallReminders.NUMBER)?.let(reminders::show)
    }
}
