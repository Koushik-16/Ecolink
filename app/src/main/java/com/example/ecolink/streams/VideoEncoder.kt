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
            for (mime in wanted.map(String::lowercase)) {
                if (!mime.startsWith("video/")) continue
                val best = encoders.filter { mime in it.supportedTypes }.maxByOrNull { it.isHardwareAccelerated }
                if (best != null) return ChosenEncoder(best.name, mime, best.getCapabilitiesForType(mime))
            }
            return null
        }
    }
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
    private val onEnded: () -> Unit,
) {
    private val control = BitrateControl(bitrate, SystemClock::elapsedRealtime)
    private val codec = MediaCodec.createByCodecName(chosen.name)
    private var configuration = ByteArray(0)
    private var lastKeyRequest = 0L
    private var released = false

    val surface: Surface

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit
        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (released) return
            val data = ByteArray(info.size)
            codec.getOutputBuffer(index)?.let {
                it.position(info.offset)
                it.get(data)
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) configuration = data
            else if (data.isNotEmpty()) send(data, info)
        }

        override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) {
            Log.w(TAG, "The encoder failed", error)
            onEnded()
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
    fun switchTo(new: MediaSender) = handler.post {
        sender.stop()
        sender = new
        requestKeyFrame(force = true)
    }

    fun requestKeyFrame() = handler.post { requestKeyFrame(force = false) }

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
        val complete = if (key && !data.startsWith(configuration)) configuration + data else data
        val changed = when (sender.send(MediaFrame(complete, info.presentationTimeUs, key))) {
            SendOutcome.SENT -> control.onSent()
            SendOutcome.DROPPED -> {
                requestKeyFrame(force = false)
                control.onDropped()
            }
            SendOutcome.CLOSED -> {
                onEnded()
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

    private fun ByteArray.startsWith(start: ByteArray): Boolean =
        size >= start.size && start.indices.all { this[it] == start[it] }

    private companion object {
        const val TAG = "VideoEncoder"
        const val KEY_INTERVAL_MS = 300
    }
}
