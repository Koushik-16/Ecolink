package com.example.ecolink.link

import android.annotation.SuppressLint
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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import com.example.ecolink.Settings
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps the connections to paired devices alive while the app is closed. */
@AndroidEntryPoint
class LinkService : Service() {
    @Inject lateinit var link: LinkManager
    @Inject lateinit var settings: Settings

    private val scope = backgroundScope(Dispatchers.Main.immediate, "LinkService")
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    /**
     * On battery, the processor sleeps soon after the screen goes off. This device would then stop
     * answering, and the others would see it as offline.
     */
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EcoLink:link")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val name = getString(R.string.link_channel)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW)
        )
        scope.launch {
            link.shown.map { it.connectedCount }.distinctUntilChanged().drop(1).collect {
                notifications.notify(NOTIFICATION, buildNotification(it))
            }
        }
        scope.launch {
            val isConnected = link.state.map { it.connectedCount > 0 }
            combine(isConnected, settings.values.map { it.stayConnected }, ::Pair).distinctUntilChanged()
                .collect { (connected, stay) -> stayAwake(connected, stay) }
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
        if (awake.isHeld) awake.release()
        link.stop()
        super.onDestroy()
    }

    @SuppressLint("WakelockTimeout") // Ends with the connection or the service.
    private fun stayAwake(connected: Boolean, stay: Boolean) = when {
        connected && stay -> awake.acquire()
        // Time to find the others again, for example after the router has restarted.
        awake.isHeld -> awake.acquire(RECONNECT_MS)
        else -> Unit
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
        private const val RECONNECT_MS = 3 * 60_000L
        private const val ACTION_STOP = "com.example.ecolink.STOP_LINK"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, LinkService::class.java))
        }
    }
}
