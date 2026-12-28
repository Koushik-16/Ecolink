package com.example.ecolink.streams

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import com.example.ecolink.R
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.CameraOptions
import com.example.ecolink.core.CameraState
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DisconnectReason
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.StreamAction
import com.example.ecolink.core.StreamInfo
import com.example.ecolink.core.StreamKind
import com.example.ecolink.core.StreamOptions
import com.example.ecolink.history.ActivityKind
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.link.Feature
import com.example.ecolink.link.Front
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.Part
import com.example.ecolink.link.backgroundScope
import com.example.ecolink.link.part
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.ui.viewer.ViewerActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One live stream. [incoming] ones are played or shown here. */
data class StreamKey(val deviceId: String, val kind: StreamKind, val incoming: Boolean = false)

/** How a stream looks and sounds now. */
data class StreamState(
    val options: StreamOptions,
    val muted: Boolean = false,
    val volume: Float = 1f,
    /** Sound that is shared is also heard on this device. */
    val playHere: Boolean = false,
    /** Sound is compressed on a fast network too. */
    val savesData: Boolean = false,
)

/** Decides which live streams run. [StreamService] runs them. */
@Singleton
class StreamCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val log: ActivityLog,
    private val front: Front,
) : Feature {
    private val scope = backgroundScope(Dispatchers.IO, "StreamCenter")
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

    private val _pictures = MutableStateFlow(emptyMap<StreamKey, Picture>())

    /** Screens and cameras of other devices that arrive now. [ViewerActivity] shows them. */
    val pictures = _pictures.asStateFlow()

    private val _cameras = MutableStateFlow(emptyMap<String, CameraState>())

    /** What the cameras of other devices can do and do now, by device. */
    val cameras = _cameras.asStateFlow()

    /** When a connection broke off last. */
    private val lostAt = ConcurrentHashMap<String, Long>()

    private val _refused = MutableSharedFlow<StreamKey>(extraBufferCapacity = 4)

    /** Emits a request of this device that the other one did not allow. */
    val refused = _refused.asSharedFlow()

    /** Pictures this device has asked for. Others come from users who share something here. */
    private val asked = ConcurrentHashMap.newKeySet<StreamKey>()

    @Volatile
    var service: StreamService? = null

    override val abilities: Set<String>
        get() = buildSet {
            val packages = context.packageManager
            add("screen")
            add("viewer")
            if (packages.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
                add("camera")
                add("camera_control")
            }
            if (packages.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) add("microphone")
            if (packages.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT)) {
                add("system_audio")
                add("speaker")
                add("opus")
                add("hires_audio")
            }
        }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.StreamControl -> control(StreamKey(event.deviceId, event.kind), event.action)
            is NodeEvent.StreamStarted -> {
                val key = StreamKey(event.deviceId, event.kind, incoming = true)
                if (event.kind == StreamKind.SYSTEM_AUDIO || event.kind == StreamKind.MICROPHONE) {
                    arrived[key] = event.streamId to event.info
                    // Android does not let every app begin to play in the background. The user can.
                    if (!StreamService.start(context, key, null)) offerToPlay(key)
                } else {
                    val receiver = link.current?.takeStream(event.streamId) ?: return
                    _pictures.update { it + (key to Picture(event.streamId, event.info, receiver)) }
                    if (asked.add(key)) invite(key)
                }
            }
            is NodeEvent.StreamEnded -> {
                val key = StreamKey(event.deviceId, event.kind, incoming = true)
                if (arrived[key]?.first == event.streamId) {
                    arrived.remove(key)
                    notifications.cancel(key.tag, SOUND)
                }
                if (key.kind.isPicture) scope.launch { pictureEnded(key, event.streamId) }
            }
            is NodeEvent.SessionDown -> forget(event.deviceId, isLost = event.reason == DisconnectReason.LOST)
            is NodeEvent.PeerRemoved -> forget(event.deviceId, isLost = false)
            else -> Unit
        }
    }

    /**
     * A turned screen or another camera comes as a new stream. Its start and the end of the old
     * one arrive in any order, so only after a moment is it known that nothing follows.
     */
    private suspend fun pictureEnded(key: StreamKey, id: ULong) {
        // A PC can open its cameras only one after the other.
        val isPc = link.state.value.devices.any { it.peer.deviceId == key.deviceId && it.peer.kind == DeviceKind.PC }
        delay(if (isPc && key.kind == StreamKind.CAMERA) REPLACE_PC_MS else REPLACE_MS)
        val before = _pictures.getAndUpdate { if (it[key]?.id == id) it - key else it }
        // Otherwise another one is shown, or the user has closed it and may be asking again.
        if (before[key]?.id != id) return
        // Lost together with the connection, it comes back by itself.
        if (mayComeBack(key.deviceId)) return
        asked.remove(key)
        notifications.cancel(key.tag, PICTURE)
    }

    override fun onLost(deviceId: String) {
        lostAt[deviceId] = SystemClock.elapsedRealtime()
    }

    /** The connection to a device is lost, or was just now, and nobody wants it so. */
    fun mayComeBack(deviceId: String): Boolean {
        val device = link.state.value.devices.find { it.peer.deviceId == deviceId } ?: return false
        val since = SystemClock.elapsedRealtime() - (lostAt[deviceId] ?: -JUST_LOST_MS)
        return !device.isPaused && (!device.isConnected || since < JUST_LOST_MS)
    }

    /** For a stream to a device. */
    fun target(key: StreamKey) = object : StreamTarget {
        private val ownRate = context.getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: SoundFormat.USUAL_RATE

        override fun way(savesData: Boolean): SoundWay? {
            val device = link.state.value.devices.find { it.peer.deviceId == key.deviceId && it.isConnected } ?: return null
            val most = initial(key).options.maxSampleRate.toInt()
            return SoundWay(device.features, device.isOverBluetooth, most, ownRate, savesData)
        }

        override val mayComeBack: Boolean get() = mayComeBack(key.deviceId)
    }

    override fun onTurnedOff(parts: Set<Part>) {
        val all = requests.keys + running.value.keys + pictures.value.keys + arrived.keys
        for (key in all.filter { it.kind.part in parts }) {
            if (requests.containsKey(key)) declined(key) else stop(key)
        }
    }

    private fun control(key: StreamKey, action: StreamAction) {
        when (action) {
            is StreamAction.Request -> {
                val current = running.value[key]
                val wanted = (current ?: StreamState(action.v1)).copy(options = action.v1)
                if (current == null) {
                    requests[key] = wanted
                    if (isAllowedWithScreen(key)) service?.begin(key) else ask(key)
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
                val picture = key.copy(incoming = true)
                if (picture !in pictures.value && asked.remove(picture)) _refused.tryEmit(picture)
            }
            is StreamAction.KeyFrame -> service?.keyFrame(key)
            is StreamAction.Camera -> running.value[key]?.let { current ->
                change(key, current.copy(options = current.options.copy(camera = action.v1)))
            }
            is StreamAction.Capture -> if (key in running.value) service?.capture(key, action.v1)
            is StreamAction.CameraState -> _cameras.update { it + (key.deviceId to action.v1) }
        }
    }

    /**
     * Android's question about the screen also covers what is played, so a device
     * that already sees the screen gets the sound without a second question.
     */
    private fun isAllowedWithScreen(key: StreamKey): Boolean =
        key.kind == StreamKind.SYSTEM_AUDIO && key.copy(kind = StreamKind.SCREEN) in running.value &&
            context.isGranted(Manifest.permission.RECORD_AUDIO) && service?.canReuseConsent(key.kind) == true

    /** After a loss, what the user has allowed here waits for a while by itself, so nobody is asked again. */
    private fun forget(deviceId: String, isLost: Boolean) {
        requests.keys.filter { it.deviceId == deviceId }.forEach {
            requests.remove(it)
            notifications.cancel(it.tag, REQUEST)
        }
        arrived.keys.filter { it.deviceId == deviceId }.forEach {
            arrived.remove(it)
            notifications.cancel(it.tag, SOUND)
        }
        _cameras.update { it - deviceId }
        asked.removeAll { it.deviceId == deviceId }
        _pictures.update { all -> all.filterKeys { it.deviceId != deviceId } }
        running.value.keys.filter { it.deviceId == deviceId && (it.incoming || !isLost) }
            .forEach { service?.stop(it) }
    }

    fun deviceName(id: String): String =
        link.state.value.devices.find { it.peer.deviceId == id }?.label.orEmpty()

    /** What a stream that starts now should look like. */
    fun initial(key: StreamKey): StreamState = requests[key] ?: prepared.value[key] ?: StreamState(DEFAULT_OPTIONS)

    /** Applies at once to a running stream, and otherwise when it starts. */
    fun change(key: StreamKey, state: StreamState) {
        // The next stream starts the same way, but never muted or with the light on.
        val camera = state.options.camera?.copy(
            torch = false, zoom = 1f, exposure = 0f, focus = null, whiteBalance = "",
        )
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
        tell(deviceId, kind, StreamAction.Request(DEFAULT_OPTIONS.copy(codecs = SOUND_FORMATS)))

    /** Opens the screen or camera of another device in its own window. Call from a visible one. */
    fun watch(deviceId: String, kind: StreamKind) =
        context.startActivity(ViewerActivity.intent(context, deviceId, kind))

    /** Asks for the picture that a [ViewerActivity] is waiting for. */
    fun request(key: StreamKey) {
        asked += key
        val options = (prepared.value[key] ?: StreamState(DEFAULT_OPTIONS)).options
        tell(key.deviceId, key.kind, StreamAction.Request(options.copy(codecs = videoFormats())))
    }

    /** Changes the camera of another device that is shown here. */
    fun controlCamera(deviceId: String, wish: CameraOptions) {
        val key = StreamKey(deviceId, StreamKind.CAMERA, incoming = true)
        val state = prepared.value[key] ?: StreamState(DEFAULT_OPTIONS)
        change(key, state.copy(options = state.options.copy(camera = wish)))
        tell(deviceId, StreamKind.CAMERA, StreamAction.Camera(wish))
    }

    fun stop(key: StreamKey) {
        val picture = pictures.value[key]
        if (picture != null || key.incoming && key.kind.isPicture) {
            asked.remove(key)
            _pictures.update { it - key }
            picture?.receiver?.stop()
        }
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

    fun tell(deviceId: String, kind: StreamKind, action: StreamAction) {
        scope.launch {
            try {
                link.current?.controlStream(deviceId, kind, action)
            } catch (e: CoreException) {
                Log.i(TAG, "The other device is gone: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun offerToPlay(key: StreamKey) = openOrNotify(
        key, SOUND, StreamRequestActivity.intent(context, key),
        context.getString(R.string.streams_playing_from, context.getString(key.kind.title), deviceName(key.deviceId)),
        R.string.streams_tap_play,
    )

    private fun ask(key: StreamKey) = openOrNotify(
        key, REQUEST, StreamRequestActivity.intent(context, key),
        context.getString(key.kind.question, deviceName(key.deviceId)), R.string.streams_tap,
    )

    /** The user of the other device has started to share a picture with this one. */
    private fun invite(key: StreamKey) = openOrNotify(
        key, PICTURE, ViewerActivity.intent(context, key.deviceId, key.kind),
        context.getString(key.kind.invitation, deviceName(key.deviceId)), R.string.streams_tap_watch,
    )

    /** Android shows windows only over an app that is open, or with a permission. Otherwise a notification asks. */
    private fun openOrNotify(key: StreamKey, id: Int, intent: Intent, title: String, @StringRes text: Int) {
        if (front.canOpen) {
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
            .setContentTitle(title)
            .setContentText(context.getString(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(120_000)
            .build()
        notifications.notify(key.tag, id, notification)
    }

    private val StreamKey.tag: String get() = "$deviceId/$kind"

    private companion object {
        const val TAG = "StreamCenter"
        const val REQUEST_CHANNEL = "stream_requests"
        const val REQUEST = 30
        const val PICTURE = 32
        const val SOUND = 33

        /** What this device can play, best first. */
        val SOUND_FORMATS = listOf(SoundFormat.RAW_24, SoundFormat.RAW, SoundFormat.OPUS)
        const val JUST_LOST_MS = 5_000L
        const val REPLACE_MS = 1_500L
        const val REPLACE_PC_MS = 5_000L
        val DEFAULT_OPTIONS = StreamOptions(
            listOf("video/avc", "audio/raw"), 1920u, 60u, 0u, null, SoundFormat.HIGH_RATE.toUInt(),
        )
    }
}

/** Android allows it only after a question of its own. */
val StreamKey.usesProjection: Boolean
    get() = !incoming && (kind == StreamKind.SCREEN || kind == StreamKind.SYSTEM_AUDIO)

val StreamKind.isPicture: Boolean get() = this == StreamKind.SCREEN || this == StreamKind.CAMERA

private val StreamKind.invitation: Int
    get() = if (this == StreamKind.CAMERA) R.string.streams_invite_camera else R.string.streams_invite_screen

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
