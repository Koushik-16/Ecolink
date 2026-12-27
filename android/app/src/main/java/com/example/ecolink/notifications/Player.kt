package com.example.ecolink.notifications

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.NowPlayingInfo
import com.example.ecolink.core.PlayerCommand
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.backgroundScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Media playback: shows and controls this device's on the PC, and the PC's here. */
@Singleton
class Player @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val images: SmallImages,
) : Feature {
    private val scope = backgroundScope(Dispatchers.IO.limitedParallelism(1), "Player")
    private val main = Handler(Looper.getMainLooper())
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, NotificationMirror::class.java)

    @Volatile
    private var current: MediaController? = null
    private var sentPlaying = false
    private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1)

    private val _others = MutableStateFlow(emptyMap<String, NowPlayingInfo>())

    /** What plays on connected devices, by device id. */
    val others = _others.asStateFlow()

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = changed()
        override fun onMetadataChanged(metadata: MediaMetadata?) = changed()
        override fun onSessionDestroyed() = choose(emptyList())
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { choose(it.orEmpty()) }

    init {
        @OptIn(FlowPreview::class)
        // Players report every change in several steps.
        scope.launch { changes.debounce(150).collect { sendTo(link.connectedPcs()) } }
    }

    fun attach() {
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsListener, component, main)
            choose(sessions.getActiveSessions(component))
        } catch (e: SecurityException) {
            Log.w(TAG, "Not allowed to see media playback", e)
        }
    }

    fun detach() {
        sessions.removeOnActiveSessionsChangedListener(sessionsListener)
        choose(emptyList())
    }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionDown -> _others.update { it - event.deviceId }
            is NodeEvent.PeerRemoved -> _others.update { it - event.deviceId }
            is NodeEvent.Message -> when (val message = event.message) {
                is FeatureMessage.PlayerCommand -> main.post { run(message.v1) }
                is FeatureMessage.NowPlaying -> _others.update {
                    if (message.v1.appName.isEmpty()) it - event.deviceId else it + (event.deviceId to message.v1)
                }
                else -> Unit
            }
            else -> Unit
        }
    }

    override fun onConnected(deviceId: String) {
        if (link.isPc(deviceId)) scope.launch { if (current != null) sendTo(listOf(deviceId)) }
    }

    override fun onGone(deviceId: String, gone: Set<String>) {
        if ("player" in gone) _others.update { it - deviceId }
    }

    /** [playerId] is one of [NowPlayingInfo.players], or empty for the one that is shown. */
    fun control(deviceId: String, action: String, positionMs: Long, playerId: String = "") {
        link.send(deviceId, FeatureMessage.PlayerCommand(PlayerCommand(action, positionMs, playerId)))
    }

    /** Prefers what is audible over what was paused. */
    private fun choose(active: List<MediaController>) {
        val best = active.find { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: active.firstOrNull()
        if (best?.sessionToken != current?.sessionToken) {
            current?.unregisterCallback(callback)
            current = best
            best?.registerCallback(callback, main)
        }
        changed()
    }

    private fun changed() {
        changes.tryEmit(Unit)
    }

    private fun sendTo(devices: List<String>) {
        val info = current?.let(::describe)
        if (info == null && !sentPlaying) return
        sentPlaying = info != null
        val message = FeatureMessage.NowPlaying(info ?: NowPlayingInfo("", "", "", false, 0, 0, ByteArray(0), emptyList(), ""))
        devices.forEach { link.send(it, message) }
    }

    private fun describe(controller: MediaController): NowPlayingInfo? {
        val metadata = controller.metadata ?: return null
        val state = controller.playbackState
        val playing = state?.state == PlaybackState.STATE_PLAYING
        var position = state?.position ?: 0
        if (state != null && playing) {
            val since = SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
            position += (since * state.playbackSpeed).toLong()
        }
        val picture = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        return NowPlayingInfo(
            appName = appName(controller.packageName),
            title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            playing = playing,
            positionMs = position.coerceAtLeast(0),
            durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
            artworkJpeg = picture?.let(images::artwork) ?: ByteArray(0),
            players = emptyList(),
            playerId = "",
        )
    }

    private fun appName(id: String): String = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(id, 0)) }.toString()
    } catch (_: PackageManager.NameNotFoundException) {
        id
    }

    private fun run(command: PlayerCommand) {
        val controls = current?.transportControls ?: return
        when (command.action) {
            "play" -> controls.play()
            "pause" -> controls.pause()
            "next" -> controls.skipToNext()
            "previous" -> controls.skipToPrevious()
            "seek" -> controls.seekTo(command.positionMs)
        }
    }

    private companion object {
        const val TAG = "Player"
    }
}
