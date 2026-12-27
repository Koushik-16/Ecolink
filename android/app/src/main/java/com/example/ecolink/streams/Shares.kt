package com.example.ecolink.streams

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import com.example.ecolink.core.CameraOptions
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.MediaFrame
import com.example.ecolink.core.MediaReceiver
import com.example.ecolink.core.MediaSender
import com.example.ecolink.core.SendOutcome
import com.example.ecolink.core.StreamInfo
import com.example.ecolink.core.StreamOptions
import java.io.IOException
import java.util.concurrent.Executor

/** Opens a stream to the receiving device. Blocks for a moment. */
typealias OpenStream = (StreamInfo) -> MediaSender

/** A running live stream. */
interface Share {
    fun keyFrame() {}

    /** Applies the parts that matter for this kind of stream. */
    fun change(state: StreamState) {}
    fun stop()
}

private fun videoInfo(mime: String, width: Int, height: Int, rotation: Int) =
    StreamInfo(mime, width.toUInt(), height.toUInt(), 0u, 0u, rotation.toUInt())

/** About 0.1 bit per pixel for H.264 and VP8; newer codecs need less. */
private fun bitrate(options: StreamOptions, mime: String, width: Int, height: Int, fps: Int): Int {
    if (options.bitrateKbps > 0u) return options.bitrateKbps.toInt().coerceAtMost(100_000) * 1000
    val bitsPerPixel = if (mime == "video/avc" || mime == "video/x-vnd.on2.vp8") 0.1 else 0.065
    return (width.toLong() * height * fps * bitsPerPixel).toLong().coerceIn(1_000_000, 25_000_000).toInt()
}

/** Sends the whole screen. */
class ScreenShare(
    private val context: Context,
    private val projection: MediaProjection,
    private var options: StreamOptions,
    private val open: OpenStream,
    private val onEnded: () -> Unit,
) : Share {
    private val thread = HandlerThread("screen", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val chosen = ChosenEncoder.find(options.codecs) ?: throw IOException("No common video codec")
    private var encoder: VideoEncoder? = null
    private var display: VirtualDisplay? = null
    private var source = 0 to 0
    private var size = 0 to 0
    private var stopped = false

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = onEnded()

        // The device was turned, or a foldable was opened.
        override fun onCapturedContentResize(width: Int, height: Int) = guarded { show(width, height) }
    }

    init {
        projection.registerCallback(callback, handler)
        handler.post {
            guarded {
                val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
                show(bounds.width(), bounds.height())
            }
        }
    }

    override fun keyFrame() {
        handler.post { encoder?.requestKeyFrame() }
    }

    override fun change(state: StreamState) {
        handler.post {
            val old = options
            options = state.options
            val same = old.maxSize == options.maxSize && old.maxFps == options.maxFps &&
                old.bitrateKbps == options.bitrateKbps
            if (same || encoder == null) return@post
            size = 0 to 0
            guarded { show(source.first, source.second) }
        }
    }

    override fun stop() {
        handler.post {
            stopped = true
            projection.unregisterCallback(callback)
            display?.release()
            encoder?.release()
            // The encoder's own cleanup is already queued.
            handler.post { thread.quitSafely() }
        }
    }

    private fun guarded(action: () -> Unit) {
        if (stopped) return
        try {
            action()
        } catch (e: Exception) {
            Log.w("ScreenShare", "Sharing the screen failed", e)
            onEnded()
        }
    }

    private fun show(width: Int, height: Int) {
        source = width to height
        val fitted = fitSize(width, height, options.maxSize.toInt())
        if (fitted == size) return
        size = fitted
        val (w, h) = fitted
        val wanted = options.maxFps.toInt().takeIf { it > 0 } ?: 60
        val fps = wanted.coerceAtMost(chosen.maxFps(w, h)).coerceAtLeast(10)
        val sender = open(videoInfo(chosen.mime, w, h, rotation = 0))
        val new = VideoEncoder(
            chosen, w, h, fps, bitrate(options, chosen.mime, w, h, fps), handler, sender, onEnded,
        )
        val density = context.resources.configuration.densityDpi
        val current = display
        if (current == null) {
            // Android allows one virtual display per consent, so it is reused.
            display = projection.createVirtualDisplay(
                "EcoLink", w, h, density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                new.surface, null, handler,
            )
        } else {
            current.resize(w, h, density)
            current.surface = new.surface
        }
        encoder?.release()
        encoder = new
    }
}

/** Sends the camera picture. Create and use on the main thread. */
class CameraShare(
    private val context: Context,
    private val owner: LifecycleOwner,
    private var options: StreamOptions,
    private val open: OpenStream,
    private val onEnded: () -> Unit,
) : Share {
    private val thread = HandlerThread("camera", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val worker = Executor { handler.post(it) }
    private val chosen = ChosenEncoder.find(options.codecs) ?: throw IOException("No common video codec")
    private val fps = (options.maxFps.toInt().takeIf { it > 0 } ?: 30).coerceAtMost(30)
    private val settings get() = options.camera ?: CameraOptions(front = false, zoom = 1f, torch = false)
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var camera: Camera? = null
    private var stopped = false

    @Volatile
    private var encoder: VideoEncoder? = null

    private val orientation = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            preview?.targetRotation = when (degrees) {
                in 45 until 135 -> Surface.ROTATION_270
                in 135 until 225 -> Surface.ROTATION_180
                in 225 until 315 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
        }
    }

    init {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                provider = future.get()
                bind()
                orientation.enable()
            } catch (e: Exception) {
                fail(e)
            }
        }, context.mainExecutor)
    }

    override fun keyFrame() {
        encoder?.requestKeyFrame()
    }

    override fun change(state: StreamState) {
        val old = options
        val wasFront = settings.front
        options = state.options
        val same = wasFront == settings.front && old.maxSize == options.maxSize &&
            old.bitrateKbps == options.bitrateKbps
        try {
            if (same) applySettings() else bind()
        } catch (e: RuntimeException) {
            fail(e)
        }
    }

    override fun stop() {
        stopped = true
        orientation.disable()
        preview?.let { provider?.unbind(it) }
        encoder?.release()
        handler.post { handler.post { thread.quitSafely() } }
    }

    private fun bind() {
        val provider = provider ?: return
        val side = options.maxSize.toInt().takeIf { it > 0 } ?: 1920
        val new = Preview.Builder()
            .setTargetFrameRate(Range(minOf(15, fps), fps))
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(
                        Size(side, side * 9 / 16),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    )
                ).build()
            )
            .build()
        new.setSurfaceProvider(worker, ::encode)
        preview?.let(provider::unbind)
        preview = new
        val wanted =
            if (settings.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        // Some tablets have only one camera.
        val selector = wanted.takeIf(provider::hasCamera) ?: provider.availableCameraInfos.first().cameraSelector
        camera = provider.bindToLifecycle(owner, selector, new)
        applySettings()
    }

    private fun applySettings() {
        val camera = camera ?: return
        val range = camera.cameraInfo.zoomState.value
        if (range != null && settings.zoom > 0) {
            camera.cameraControl.setZoomRatio(settings.zoom.coerceIn(range.minZoomRatio, range.maxZoomRatio))
        }
        if (camera.cameraInfo.hasFlashUnit()) camera.cameraControl.enableTorch(settings.torch)
    }

    /** Called on the worker for every new camera, which then draws into a new encoder. */
    private fun encode(request: SurfaceRequest) {
        val (width, height) = request.resolution.let { it.width to it.height }
        var current: VideoEncoder? = null
        var rotation = -1
        request.setTransformationInfoListener(worker) { info ->
            if (info.rotationDegrees == rotation || stopped) return@setTransformationInfoListener
            rotation = info.rotationDegrees
            try {
                val sender = open(videoInfo(chosen.mime, width, height, rotation))
                val running = current
                if (running != null) {
                    running.switchTo(sender)
                } else {
                    val rate = bitrate(options, chosen.mime, width, height, fps)
                    val new = VideoEncoder(chosen, width, height, fps, rate, handler, sender, onEnded)
                    current = new
                    encoder = new
                    request.provideSurface(new.surface, worker) { new.release() }
                }
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    private fun fail(e: Exception) {
        Log.w("CameraShare", "Sharing the camera failed", e)
        onEnded()
    }
}

private const val SAMPLE_RATE = 48_000
private const val FRAMES_PER_PACKET = SAMPLE_RATE / 100 // 10 ms

/** Sends sound as 16-bit little-endian PCM. */
class AudioShare private constructor(
    private val record: AudioRecord,
    channels: Int,
    private val route: SoundRoute,
    open: OpenStream,
    private val onEnded: () -> Unit,
) : Share {
    @Volatile
    private var stopped = false

    @Volatile
    private var muted = false

    private val isMicrophone = channels == 1
    private val howls = HowlGuard()

    /** Removes what the own speaker plays, if the device can do it. */
    private val canceller = if (isMicrophone && SoundRoute.canCancelEcho) {
        AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
    } else {
        null
    }

    init {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                val info = StreamInfo("audio/raw", 0u, 0u, SAMPLE_RATE.toUInt(), channels.toUInt(), 0u)
                send(open(info), FRAMES_PER_PACKET * channels * 2)
            } catch (e: CoreException) {
                Log.w(TAG, "The sound stream could not be opened", e)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Recording failed", e)
            } finally {
                canceller?.release()
                record.release()
                if (!stopped) onEnded()
            }
        }, "audio share").start()
    }

    private fun send(sender: MediaSender, packet: Int) {
        record.startRecording()
        val start = SystemClock.elapsedRealtimeNanos() / 1000
        var packets = 0L
        var silent = 0
        while (!stopped) {
            val data = ByteArray(packet)
            if (record.read(data, 0, packet, AudioRecord.READ_BLOCKING) != packet) break
            val time = start + packets++ * 10_000
            if (isMicrophone) clean(data)
            // Silence costs battery and network for nothing. The end of a sound is still sent.
            silent = if (data.all { it == 0.toByte() }) silent + 1 else 0
            // Recorded nothing although an app plays: this device mutes the recording as well.
            if (!isMicrophone && silent == MUTED_PACKETS && route.isMuted && route.isMusicActive) route.cannotMute()
            if (muted || silent > SILENT_PACKETS) continue
            if (sender.send(MediaFrame(data, time, true)) == SendOutcome.CLOSED) break
        }
        sender.stop()
    }

    private fun clean(data: ByteArray) {
        if (route.mustPauseMicrophone) {
            data.fill(0)
            return
        }
        howls.listen(data)
        if (howls.gain < 1f) scale(data, howls.gain)
    }

    override fun change(state: StreamState) {
        muted = state.muted
    }

    override fun stop() {
        stopped = true
    }

    companion object {
        private const val TAG = "AudioShare"
        private const val SILENT_PACKETS = 50
        private const val MUTED_PACKETS = 200

        // The caller has checked the permission.
        @SuppressLint("MissingPermission")
        fun microphone(route: SoundRoute, open: OpenStream, onEnded: () -> Unit): AudioShare {
            val record = builder(AudioFormat.CHANNEL_IN_MONO)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION).build()
            return AudioShare(record, 1, route, open, onEnded)
        }

        /** What other apps play. Apps can forbid this, and calls are never included. */
        @SuppressLint("MissingPermission")
        fun playback(
            projection: MediaProjection,
            route: SoundRoute,
            open: OpenStream,
            onEnded: () -> Unit,
        ): AudioShare {
            val sources = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                // What this app plays comes from other devices.
                .excludeUid(Process.myUid())
                .build()
            val record = builder(AudioFormat.CHANNEL_IN_STEREO)
                .setAudioPlaybackCaptureConfig(sources).build()
            return AudioShare(record, 2, route, open, onEnded)
        }

        private fun builder(channels: Int): AudioRecord.Builder {
            val least = AudioRecord.getMinBufferSize(SAMPLE_RATE, channels, AudioFormat.ENCODING_PCM_16BIT)
            return AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(channels)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                )
                .setBufferSizeInBytes(least.coerceAtLeast(FRAMES_PER_PACKET * 4 * 4))
        }
    }
}

/** Plays sound from another device with as little delay as possible. */
class SoundPlayer(
    private val stream: MediaReceiver,
    info: StreamInfo,
    private val route: SoundRoute,
    onEnded: () -> Unit,
) : Share {
    @Volatile
    private var volume = 1f

    init {
        val rate = info.sampleRate.toInt()
        val channels = info.channels.toInt()
        if (info.codec != "audio/raw" || rate !in 8_000..192_000 || channels !in 1..2) {
            stream.stop()
            throw IOException("Unknown sound format ${info.codec}")
        }
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val least = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        // Wi-Fi delivers unevenly; 80 ms hides that without an audible delay to the picture.
        val buffer = maxOf(least, rate * channels * 2 * 80 / 1000)
        fun track(asCall: Boolean) = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (asCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                    .setContentType(
                        if (asCall) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MUSIC
                    )
                    // Sharing this device's sound must not send it back to where it came from.
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(buffer)
            .build()
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var asCall = route.asCall
            var track = track(asCall)
            try {
                track.play()
                var applied = 1f
                while (true) {
                    if (asCall != route.asCall) {
                        asCall = route.asCall
                        track.release()
                        track = track(asCall)
                        applied = 1f
                        track.play()
                    }
                    val wanted = if (route.isPhoneBusy) 0f else volume
                    if (applied != wanted) {
                        applied = wanted
                        track.setVolume(applied)
                    }
                    // Null ends the stream. A pause only means that nothing plays there.
                    val frame = stream.next() ?: break
                    if (asCall) route.played(peak(frame.data) * applied)
                    if (track.write(frame.data, 0, frame.data.size) < 0) break
                }
            } finally {
                stream.stop()
                track.release()
                onEnded()
            }
        }, "sound player").start()
    }

    override fun change(state: StreamState) {
        volume = if (state.muted) 0f else state.volume
    }

    override fun stop() = stream.stop()
}
