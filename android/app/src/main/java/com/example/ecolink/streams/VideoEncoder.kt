package com.example.ecolink.streams

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.MediaFrame
import com.example.ecolink.core.MediaSender
import com.example.ecolink.core.SendOutcome
import java.io.IOException

/** The first of [wanted] that this device can encode, best in hardware. */
class ChosenEncoder(val name: String, val mime: String, private val capabilities: MediaCodecInfo.CodecCapabilities) {
    fun maxFps(width: Int, height: Int): Int = try {
        capabilities.videoCapabilities?.getSupportedFrameRatesFor(width, height)?.upper?.toInt() ?: 30
    } catch (_: IllegalArgumentException) {
        30 // The size is outside what the codec promises, which usually still works.
    }

    val constantBitrate: Boolean
        get() = capabilities.encoderCapabilities
            ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true

    companion object {
        fun find(wanted: List<String>): ChosenEncoder? {
            val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
            val formats = wanted.map(String::lowercase).filter { it in LIVE_FORMATS }
            fun first(encoders: List<MediaCodecInfo>) = formats.firstNotNullOfOrNull { mime ->
                encoders.find { mime in it.supportedTypes }
                    ?.let { ChosenEncoder(it.name, mime, it.getCapabilitiesForType(mime)) }
            }
            // A better format is of no use if the processor has to do all the work.
            return first(encoders.filter { it.isHardwareAccelerated }) ?: first(encoders)
        }
    }
}

/** Formats for live pictures, best first. The receiver tells which of them it can show. */
val LIVE_FORMATS =
    listOf("video/hevc", "video/av01", "video/avc", "video/x-vnd.on2.vp9", "video/x-vnd.on2.vp8")

/**
 * A key frame with everything a decoder needs to start there. [configuration] is what
 * the encoder has reported about the stream.
 */
fun completeKeyFrame(mime: String, configuration: ByteArray, frame: ByteArray): ByteArray = when (mime) {
    "video/avc", "video/hevc" -> if (frame.startsWith(configuration)) frame else configuration + frame
    "video/av01" -> {
        // Android describes AV1 as in an MP4 file: 4 bytes, and then the header of the stream.
        val header = if (configuration.firstOrNull() == AV1_BOX && configuration.size > 4) {
            configuration.copyOfRange(4, configuration.size)
        } else {
            configuration
        }
        if (hasAv1Header(frame)) frame else header + frame
    }
    else -> frame // VP8 and VP9 need nothing else.
}

private const val AV1_BOX = 0x81.toByte()

private fun ByteArray.startsWith(start: ByteArray) =
    size >= start.size && start.indices.all { this[it] == start[it] }

/** Looks through the parts of an AV1 frame for the header of the stream, which has type 1. */
private fun hasAv1Header(frame: ByteArray): Boolean {
    var at = 0
    while (at < frame.size) {
        val first = frame[at].toInt()
        if (first shr 3 and 15 == 1) return true
        at += if (first and 4 != 0) 2 else 1
        if (first and 2 == 0) return false // Without a length it is the last part.
        var length = 0
        var shift = 0
        do {
            val byte = frame.getOrNull(at++)?.toInt() ?: return false
            length = length or (byte and 127 shl shift)
            shift += 7
        } while (byte and 128 != 0 && shift < 28)
        if (length < 0) return false
        at += length
    }
    return false
}

/**
 * Encodes what is drawn on [surface] and sends it. Everything runs on [handler],
 * and every key frame starts with the codec configuration.
 */
class VideoEncoder(
    chosen: ChosenEncoder,
    width: Int,
    height: Int,
    fps: Int,
    bitrate: Int,
    private val handler: Handler,
    private var sender: MediaSender,
    private val target: StreamTarget,
    /** Opens the same stream once more after the connection was lost. */
    private val reopen: () -> MediaSender,
    private val onEnded: () -> Unit,
) {
    private val mime = chosen.mime
    private val control = BitrateControl(bitrate, SystemClock::elapsedRealtime)
    private val codec = MediaCodec.createByCodecName(chosen.name)
    private var configuration = ByteArray(0)
    private var lastKeyRequest = 0L
    private var released = false

    /** Another encoder has taken over. Its receiver has closed this one's stream, which is not the end. */
    private var retired = false

    /** Until when to wait for a lost connection; 0 while there is one. */
    private var waitUntil = 0L

    val surface: Surface

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit
        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (released) return
            if (retired) return codec.releaseOutputBuffer(index, false)
            val data = ByteArray(info.size)
            codec.getOutputBuffer(index)?.let {
                it.position(info.offset)
                it.get(data)
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) configuration = data
            else if (data.isNotEmpty() && waitUntil == 0L) send(data, info)
        }

        override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) {
            Log.w(TAG, "The encoder failed", error)
            if (!retired) onEnded()
        }
    }

    init {
        val format = MediaFormat.createVideoFormat(chosen.mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            // Key frames are large; the receiver asks for one when it needs it.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
            // A still picture gets sharp, and a new viewer sees something at once.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            if (chosen.constantBitrate) {
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            }
        }
        try {
            codec.setCallback(callback, handler)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
        } catch (e: RuntimeException) {
            codec.release()
            throw IOException("The encoder does not accept ${width}x$height", e)
        }
    }

    /** Continues on another stream, starting with a key frame. */
    fun switchTo(new: MediaSender) = handler.post { continueOn(new) }

    private fun continueOn(new: MediaSender) {
        sender.stop()
        sender = new
        waitUntil = 0
        requestKeyFrame(force = true)
    }

    /** The user has allowed this once. A short loss of the connection must not mean to ask again. */
    private fun reconnect() {
        if (released || retired || waitUntil == 0L) return
        if (!target.mayComeBack || SystemClock.elapsedRealtime() > waitUntil) return onEnded()
        try {
            continueOn(reopen())
        } catch (_: CoreException) {
            handler.postDelayed(::reconnect, RETRY_MS)
        }
    }

    fun requestKeyFrame() = handler.post { requestKeyFrame(force = false) }

    /** Sends nothing more. The camera may still draw until [release]. */
    fun retire() = handler.post {
        if (retired || released) return@post
        retired = true
        sender.stop()
    }

    fun release() {
        handler.post {
            if (released) return@post
            released = true
            sender.stop()
            try {
                codec.stop()
            } catch (_: IllegalStateException) {
                // It had failed before.
            }
            codec.release()
            surface.release()
        }
    }

    private fun send(data: ByteArray, info: MediaCodec.BufferInfo) {
        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        val complete = if (key) completeKeyFrame(mime, configuration, data) else data
        val changed = when (sender.send(MediaFrame(complete, info.presentationTimeUs, key))) {
            SendOutcome.SENT -> control.onSent()
            SendOutcome.DROPPED -> {
                requestKeyFrame(force = false)
                control.onDropped()
            }
            SendOutcome.CLOSED, SendOutcome.WAY_CHANGED -> {
                waitUntil = SystemClock.elapsedRealtime() + KEEP_MS
                // Whether the connection is gone, or the other user has closed the picture, is known then.
                handler.postDelayed(::reconnect, RETRY_MS)
                false
            }
        }
        if (changed) set(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, control.bitrate)
    }

    private fun requestKeyFrame(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastKeyRequest < KEY_INTERVAL_MS) return
        lastKeyRequest = now
        set(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
    }

    private fun set(key: String, value: Int) {
        if (released) return
        try {
            codec.setParameters(Bundle().apply { putInt(key, value) })
        } catch (e: IllegalStateException) {
            Log.w(TAG, "The encoder ignored $key", e)
        }
    }

    private companion object {
        const val TAG = "VideoEncoder"
        const val KEY_INTERVAL_MS = 300
        const val RETRY_MS = 500L
        const val KEEP_MS = 60_000L
    }
}
