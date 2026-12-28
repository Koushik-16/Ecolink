package com.example.ecolink.streams

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.WindowManager
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.MediaSender
import com.example.ecolink.core.StreamInfo
import com.example.ecolink.core.StreamOptions
import java.io.IOException

/** Opens a stream to the receiving device. Blocks for a moment. */
typealias OpenStream = (StreamInfo) -> MediaSender

/** The device that gets a stream. */
interface StreamTarget {
    /** What matters for sound, or null while the device is away. */
    fun way(savesData: Boolean): SoundWay?

    /** The connection is lost, or was just now, and nobody has ended it. */
    val mayComeBack: Boolean
}

/** A running live stream. */
interface Share {
    fun keyFrame() {}

    /** Applies the parts that matter for this kind of stream. */
    fun change(state: StreamState) {}
    fun stop()
}

internal fun videoInfo(mime: String, width: Int, height: Int, rotation: Int) =
    StreamInfo(mime, width.toUInt(), height.toUInt(), 0u, 0u, rotation.toUInt())

/** About 0.1 bit per pixel for H.264 and VP8; newer codecs need less. */
internal fun bitrate(options: StreamOptions, mime: String, width: Int, height: Int, fps: Int): Int {
    if (options.bitrateKbps > 0u) return options.bitrateKbps.toInt().coerceAtMost(100_000) * 1000
    val bitsPerPixel = if (mime == "video/avc" || mime == "video/x-vnd.on2.vp8") 0.1 else 0.065
    return (width.toLong() * height * fps * bitsPerPixel).toLong().coerceIn(1_000_000, 25_000_000).toInt()
}

/** Sends the whole screen. */
class ScreenShare(
    private val context: Context,
    private val projection: MediaProjection,
    private var options: StreamOptions,
    private val target: StreamTarget,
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
        val openSame = { open(videoInfo(chosen.mime, w, h, rotation = 0)) }
        val sender = try {
            openSame()
        } catch (e: CoreException) {
            if (encoder == null || !target.mayComeBack) throw e
            // Turned while the connection is lost.
            size = 0 to 0
            handler.postDelayed({ guarded { show(source.first, source.second) } }, 500)
            return
        }
        val new = VideoEncoder(
            chosen, w, h, fps, bitrate(options, chosen.mime, w, h, fps), handler, sender, target, openSame, onEnded,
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
