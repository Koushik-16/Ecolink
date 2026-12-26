package com.example.ecolink.link

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps the connections to paired devices alive while the app is closed. */
@AndroidEntryPoint
class LinkService : Service() {
    @Inject lateinit var link: LinkManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val name = getString(R.string.link_channel)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW)
        )
        scope.launch {
            link.state.map { it.connectedCount }.distinctUntilChanged().drop(1).collect {
                notifications.notify(NOTIFICATION, buildNotification(it))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(
                NOTIFICATION,
                buildNotification(link.state.value.connectedCount),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // Android restarted us at a moment it does not allow. The app starts
            // the service again the next time it is opened.
            Log.w(TAG, "Not allowed to run in the background now", e)
            stopSelf()
            return START_NOT_STICKY
        }
        link.start()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        link.stop()
        super.onDestroy()
    }

    private fun buildNotification(connected: Int): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, LinkService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (connected == 0) {
            getString(R.string.link_waiting)
        } else {
            resources.getQuantityString(R.plurals.link_connected, connected, connected)
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_link)
            .setContentTitle(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.link_stop), stop)
            .build()
    }

    companion object {
        private const val TAG = "LinkService"
        private const val CHANNEL = "link"
        private const val NOTIFICATION = 1
        private const val ACTION_STOP = "com.example.ecolink.STOP_LINK"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, LinkService::class.java))
        }
    }
}
