package com.example.ecolink.files

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Opens a file in an app that the user chooses. */
fun viewer(context: Context, uri: Uri, name: String): Intent {
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, context.contentResolver.getType(uri))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return Intent.createChooser(view, name)
}

/** Shows running transfers and received files. */
class TransferNotification @Inject constructor(@ApplicationContext private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var lastUpdate = 0L
    private var lastCount = 0

    init {
        val name = context.getString(R.string.transfers_channel)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW)
        )
    }

    fun show(transfers: List<Transfer>, speeds: Map<String, Speed>) {
        val running = transfers.filter { it.state == TransferState.RUNNING }
        val now = SystemClock.elapsedRealtime()
        // Android ignores apps that update more often.
        if (running.size == lastCount && now - lastUpdate < UPDATE_MS) return
        lastUpdate = now
        lastCount = running.size
        handler.removeCallbacksAndMessages(null)
        if (running.isEmpty()) {
            // The next of many files usually follows at once; the notification must not flicker.
            handler.postDelayed({ notifications.cancel(RUNNING) }, 1500)
            return
        }
        val total = running.sumOf { it.size.toLong() }
        val done = running.sumOf { it.transferred.toLong() }
        val title = if (running.size == 1) {
            running.first().name
        } else {
            context.resources.getQuantityString(R.plurals.transfers_running, running.size, running.size)
        }
        val percent = if (total > 0) (done * 100 / total).toInt() else 0
        notifications.notify(
            RUNNING,
            builder(title).setContentText(speeds.total(running)?.text(context)).setProgress(100, percent, false)
                .setOngoing(true).setOnlyAlertOnce(true).build(),
        )
    }

    fun showReceived(transfer: Transfer, uri: Uri?) {
        val builder = builder(context.getString(R.string.transfers_received, transfer.name)).setAutoCancel(true)
        if (uri != null) {
            builder.setContentIntent(
                PendingIntent.getActivity(
                    context, transfer.id.hashCode(), viewer(context, uri, transfer.name),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            )
        }
        // The same id: many files must not fill the notification shade.
        notifications.notify(transfer.deviceId, RECEIVED, builder.build())
    }

    fun showUnreadable(name: String) = notifications.notify(
        UNREADABLE, builder(context.getString(R.string.transfers_unreadable, name)).setAutoCancel(true).build(),
    )

    private fun builder(title: String): NotificationCompat.Builder {
        val openApp = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_link)
            .setContentTitle(title)
            .setContentIntent(openApp)
    }

    private companion object {
        const val CHANNEL = "transfers"
        const val RUNNING = 10
        const val RECEIVED = 11
        const val UNREADABLE = 12
        const val UPDATE_MS = 500
    }
}
