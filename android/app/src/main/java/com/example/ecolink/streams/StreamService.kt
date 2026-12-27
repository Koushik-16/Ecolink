package com.example.ecolink.streams

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.util.Log
import androidx.lifecycle.LifecycleService
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.StreamKind
import com.example.ecolink.link.LinkManager
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import javax.inject.Inject

/** Runs live streams, with the notification and service types Android demands for each. */
@AndroidEntryPoint
class StreamService : LifecycleService() {
    @Inject lateinit var center: StreamCenter
    @Inject lateinit var link: LinkManager

    /** Changed only on the main thread. */
    private val shares = mutableMapOf<StreamKey, Share>()
    private var projection: MediaProjection? = null
    private var screenUsed = false
    private lateinit var route: SoundRoute

    /** Otherwise Wi-Fi saves power between packets, which is heard and seen as stutter. */
    private val fastWifi by lazy {
        getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "EcoLink live")
            .apply { setReferenceCounted(false) }
    }

    override fun onCreate() {
        super.onCreate()
        val name = getString(R.string.streams_channel)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW)
        )
        center.service = this
        fastWifi.acquire()
        route = SoundRoute(this)
    }

    override fun onDestroy() {
        center.service = null
        shares.keys.toList().forEach { end(it, "") }
        route.close()
        fastWifi.release()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val kind = StreamKind.entries.getOrNull(intent?.getIntExtra(KIND, -1) ?: -1)
        val device = intent?.getStringExtra(DEVICE)
        if (intent?.action == ACTION_STOP || kind == null || device == null) {
            shares.keys.toList().forEach { end(it, "") }
            stopSelf()
            return START_NOT_STICKY
        }
        val key = StreamKey(device, kind, intent.getBooleanExtra(INCOMING, false))
        begin(key, intent.getParcelableExtra(PROJECTION, Intent::class.java))
        return START_NOT_STICKY
    }

    /** Starts one more stream with the consent that is already there. */
    fun begin(key: StreamKey) = mainExecutor.execute { begin(key, null) }

    private fun begin(key: StreamKey, consent: Intent?) {
        shares.remove(key)?.stop()
        try {
            // First the notification: Android requires it before screen, camera or microphone.
            goForeground(shares.keys + key)
            val share = open(key, consent)
            shares[key] = share
            share.change(center.initial(key))
            center.started(key)
            chooseSound()
        } catch (e: Exception) {
            Log.w(TAG, "The stream could not start", e)
            center.ended(key, "failed")
            stopIfIdle()
        }
    }

    fun keyFrame(key: StreamKey) = mainExecutor.execute { shares[key]?.keyFrame() }

    fun change(key: StreamKey, state: StreamState) =
        mainExecutor.execute {
            shares[key]?.change(state)
            chooseSound()
        }

    /** Again whenever a stream starts, ends or changes. */
    private fun chooseSound() = route.update(center.running.value.filterKeys { it in shares })

    fun stop(key: StreamKey) = mainExecutor.execute { end(key, "") }

    private fun open(key: StreamKey, consent: Intent?): Share {
        lateinit var share: Share
        // Ignores the end of an older stream with the same key.
        val onEnded = { mainExecutor.execute { if (shares[key] === share) end(key, "") } }
        if (key.incoming) {
            val (id, info) = center.arrived.remove(key) ?: throw IOException("The stream is gone")
            val stream = link.current?.takeStream(id) ?: throw IOException("The stream is gone")
            share = SoundPlayer(stream, info, route, onEnded)
            return share
        }
        val openStream: OpenStream = { info ->
            (link.current ?: throw CoreException.Stopped()).openStream(key.deviceId, key.kind, info)
        }
        share = when (key.kind) {
            StreamKind.SCREEN ->
                ScreenShare(this, projection(key.kind, consent), center.initial(key).options, openStream, onEnded)
            StreamKind.CAMERA -> CameraShare(this, this, center.initial(key).options, openStream, onEnded)
            StreamKind.MICROPHONE -> AudioShare.microphone(route, openStream, onEnded)
            StreamKind.SYSTEM_AUDIO -> AudioShare.playback(projection(key.kind, consent), route, openStream, onEnded)
        }
        return share
    }

    /**
     * Screen and sound can share one consent of the user, but Android gives only one
     * picture for each. A new consent ends the older one.
     */
    fun canReuseConsent(kind: StreamKind): Boolean =
        projection != null && (kind == StreamKind.SYSTEM_AUDIO || !screenUsed)

    private fun projection(kind: StreamKind, consent: Intent?): MediaProjection {
        val usable = projection.takeIf { consent == null && canReuseConsent(kind) }
        val result = usable ?: newProjection(consent ?: throw IOException("No consent"))
        if (kind == StreamKind.SCREEN) screenUsed = true
        return result
    }

    private fun newProjection(consent: Intent): MediaProjection {
        val new = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(Activity.RESULT_OK, consent) ?: throw IOException("Android refused the screen")
        // For example the user tapped "stop" in the status bar.
        new.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (projection !== new) return
                projection = null
                shares.keys.filter { it.usesProjection }.forEach { end(it, "") }
            }
        }, Handler(mainLooper))
        projection = new
        screenUsed = false
        return new
    }

    private fun end(key: StreamKey, reason: String) {
        val share = shares.remove(key) ?: return
        share.stop()
        center.ended(key, reason)
        chooseSound()
        if (shares.keys.none { it.usesProjection }) {
            projection?.stop()
            projection = null
        }
        stopIfIdle()
    }

    private fun stopIfIdle() {
        if (shares.isEmpty()) stopSelf() else goForeground(shares.keys)
    }

    private val StreamKey.usesProjection: Boolean
        get() = !incoming && (kind == StreamKind.SCREEN || kind == StreamKind.SYSTEM_AUDIO)

    private fun goForeground(keys: Set<StreamKey>) {
        val types = keys.fold(0) { types, key ->
            types or when {
                key.incoming -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                key.usesProjection -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                key.kind == StreamKind.CAMERA -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        }
        startForeground(NOTIFICATION, notification(keys), types)
    }

    private fun notification(keys: Set<StreamKey>): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, StreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val text = keys.joinToString { key ->
            val direction = if (key.incoming) R.string.streams_playing_from else R.string.streams_sharing_with
            getString(direction, getString(key.kind.title), center.deviceName(key.deviceId))
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_link)
            .setContentTitle(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.link_stop), stop).build())
            .build()
    }

    companion object {
        private const val TAG = "StreamService"
        private const val CHANNEL = "streams"
        private const val NOTIFICATION = 31
        private const val ACTION_STOP = "com.example.ecolink.STOP_STREAMS"
        private const val DEVICE = "device"
        private const val KIND = "kind"
        private const val INCOMING = "incoming"
        private const val PROJECTION = "projection"

        /** False when Android does not allow it now. */
        fun start(context: Context, key: StreamKey, projection: Intent?): Boolean {
            val intent = Intent(context, StreamService::class.java)
                .putExtra(DEVICE, key.deviceId).putExtra(KIND, key.kind.ordinal)
                .putExtra(INCOMING, key.incoming).putExtra(PROJECTION, projection)
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: IllegalStateException) {
                // Sound arrived while the app is closed, and Android does not allow it to play.
                Log.w(TAG, "Not allowed to start in the background now", e)
                false
            }
        }
    }
}
