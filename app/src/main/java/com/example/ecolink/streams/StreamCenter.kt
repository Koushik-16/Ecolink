package com.example.ecolink.streams

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.StreamAction
import com.example.ecolink.core.StreamInfo
import com.example.ecolink.core.StreamKind
import com.example.ecolink.core.StreamOptions
import com.example.ecolink.history.ActivityKind
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One live stream. [incoming] ones are sounds played here. */
data class StreamKey(val deviceId: String, val kind: StreamKind, val incoming: Boolean = false)

/** How a stream looks and sounds now. */
data class StreamState(val options: StreamOptions, val muted: Boolean = false, val volume: Float = 1f)

/** Decides which live streams run. [StreamService] runs them. */
@Singleton
class StreamCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val log: ActivityLog,
) : Feature {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    /** Asked for, but not allowed by the user yet. */
    private val requests = ConcurrentHashMap<StreamKey, StreamState>()

    /** Sounds that arrived and wait for the service, with the core's stream id. */
    val arrived = ConcurrentHashMap<StreamKey, Pair<ULong, StreamInfo>>()

    private val _running = MutableStateFlow(emptyMap<StreamKey, StreamState>())
    val running = _running.asStateFlow()

    private val _prepared = MutableStateFlow(emptyMap<StreamKey, StreamState>())

    /** What the user chose for streams that are not running. */
    val prepared = _prepared.asStateFlow()

    @Volatile
    var service: StreamService? = null

    override val abilities: Set<String>
        get() = buildSet {
            val packages = context.packageManager
            add("screen")
            if (packages.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) add("camera")
            if (packages.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) add("microphone")
            if (packages.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT)) {
                add("system_audio")
                add("speaker")
            }
        }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.StreamControl -> control(StreamKey(event.deviceId, event.kind), event.action)
            is NodeEvent.StreamStarted -> {
                val key = StreamKey(event.deviceId, event.kind, incoming = true)
                if (event.kind == StreamKind.SYSTEM_AUDIO || event.kind == StreamKind.MICROPHONE) {
                    arrived[key] = event.streamId to event.info
                    if (!StreamService.start(context, key, null)) {
                        arrived.remove(key)
                        link.current?.takeStream(event.streamId)?.stop()
                    }
                } else {
                    link.current?.takeStream(event.streamId)?.stop() // Only a PC shows pictures.
                }
            }
            is NodeEvent.SessionDown -> forget(event.deviceId)
            is NodeEvent.PeerRemoved -> forget(event.deviceId)
            else -> Unit
        }
    }

    private fun control(key: StreamKey, action: StreamAction) {
        when (action) {
            is StreamAction.Request -> {
                val current = running.value[key]
                val wanted = (current ?: StreamState(action.v1)).copy(options = action.v1)
                if (current == null) {
                    requests[key] = wanted
                    ask(key)
                } else {
                    // Asked again: the receiver lost its picture or wants another one.
                    if (wanted != current) change(key, wanted)
                    service?.keyFrame(key)
                }
            }
            is StreamAction.Stop -> {
                requests.remove(key)
                notifications.cancel(key.tag, REQUEST)
                service?.stop(key)
            }
            is StreamAction.KeyFrame -> service?.keyFrame(key)
            is StreamAction.Camera -> running.value[key]?.let { current ->
                change(key, current.copy(options = current.options.copy(camera = action.v1)))
            }
        }
    }

    private fun forget(deviceId: String) {
        requests.keys.filter { it.deviceId == deviceId }.forEach {
            requests.remove(it)
            notifications.cancel(it.tag, REQUEST)
        }
        arrived.keys.removeAll { it.deviceId == deviceId }
        running.value.keys.filter { it.deviceId == deviceId }.forEach { service?.stop(it) }
    }

    fun deviceName(id: String): String =
        link.state.value.devices.find { it.peer.deviceId == id }?.peer?.name.orEmpty()

    /** What a stream that starts now should look like. */
    fun initial(key: StreamKey): StreamState = requests[key] ?: prepared.value[key] ?: StreamState(DEFAULT_OPTIONS)

    /** Applies at once to a running stream, and otherwise when it starts. */
    fun change(key: StreamKey, state: StreamState) {
        // The next stream starts the same way, but never muted or with the light on.
        val camera = state.options.camera?.copy(torch = false, zoom = 1f)
        _prepared.update { it + (key to state.copy(options = state.options.copy(camera = camera), muted = false)) }
        if (key !in running.value) return
        _running.update { if (key in it) it + (key to state) else it }
        service?.change(key, state)
    }

    // ---- Started on this device ----

    /** Shares something of this device; Android then asks the user. Call from a visible window. */
    fun share(deviceId: String, kind: StreamKind) {
        val key = StreamKey(deviceId, kind)
        requests.remove(key)
        context.startActivity(StreamRequestActivity.intent(context, key))
    }

    /** Asks another device to send its sound here. */
    fun listenTo(deviceId: String, kind: StreamKind) =
        tell(deviceId, kind, StreamAction.Request(DEFAULT_OPTIONS.copy(codecs = listOf("audio/raw"))))

    fun stop(key: StreamKey) {
        service?.stop(key)
        // Otherwise a stream that has not started yet would still come.
        if (key.incoming) tell(key.deviceId, key.kind, StreamAction.Stop(""))
    }

    // ---- For the request window and the service ----

    fun declined(key: StreamKey) {
        requests.remove(key)
        notifications.cancel(key.tag, REQUEST)
        tell(key.deviceId, key.kind, StreamAction.Stop("declined"))
    }

    fun started(key: StreamKey) {
        notifications.cancel(key.tag, REQUEST)
        _running.update { it + (key to initial(key)) }
        log.add(ActivityKind.STREAM, key.deviceId)
    }

    fun ended(key: StreamKey, reason: String) {
        requests.remove(key)
        val wasRunning = key in running.value
        _running.update { it - key }
        // The end of a stream tells the receiver enough. "Stop" would also end the
        // same kind of stream in the other direction.
        if (!key.incoming && !wasRunning) tell(key.deviceId, key.kind, StreamAction.Stop(reason))
    }

    private fun tell(deviceId: String, kind: StreamKind, action: StreamAction) {
        scope.launch {
            try {
                link.current?.controlStream(deviceId, kind, action)
            } catch (e: CoreException) {
                Log.i(TAG, "The other device is gone: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Android shows other windows only over an app that is open; otherwise a notification asks. */
    private fun ask(key: StreamKey) {
        val state = RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        val intent = StreamRequestActivity.intent(context, key)
        if (state.importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
            context.startActivity(intent)
            return
        }
        val name = context.getString(R.string.streams_request_channel)
        notifications.createNotificationChannel(
            NotificationChannel(REQUEST_CHANNEL, name, NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, REQUEST_CHANNEL)
            .setSmallIcon(R.drawable.ic_link)
            .setContentTitle(context.getString(key.kind.question, deviceName(key.deviceId)))
            .setContentText(context.getString(R.string.streams_tap))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(120_000)
            .build()
        notifications.notify(key.tag, REQUEST, notification)
    }

    private val StreamKey.tag: String get() = "$deviceId/$kind"

    private companion object {
        const val TAG = "StreamCenter"
        const val REQUEST_CHANNEL = "stream_requests"
        const val REQUEST = 30
        val DEFAULT_OPTIONS = StreamOptions(listOf("video/avc", "audio/raw"), 1920u, 60u, 0u, null)
    }
}

val StreamKind.question: Int
    get() = when (this) {
        StreamKind.SCREEN -> R.string.streams_ask_screen
        StreamKind.CAMERA -> R.string.streams_ask_camera
        StreamKind.SYSTEM_AUDIO -> R.string.streams_ask_sound
        StreamKind.MICROPHONE -> R.string.streams_ask_microphone
    }

val StreamKind.title: Int
    get() = when (this) {
        StreamKind.SCREEN -> R.string.streams_screen
        StreamKind.CAMERA -> R.string.streams_camera
        StreamKind.SYSTEM_AUDIO -> R.string.streams_sound
        StreamKind.MICROPHONE -> R.string.streams_microphone
    }
