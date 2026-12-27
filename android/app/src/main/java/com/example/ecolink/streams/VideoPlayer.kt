package com.example.ecolink.streams

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.example.ecolink.core.MediaReceiver
import com.example.ecolink.core.StreamInfo
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A screen or camera of another device that arrives here. */
class Picture(val id: ULong, val info: StreamInfo, val receiver: MediaReceiver)

/** Video formats this device can show, best first. */
fun videoFormats(): List<String> {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
    // Decoders in software would show the picture too late. Every device can show H.264.
    return LIVE_FORMATS.filter { mime ->
        mime == "video/avc" || decoders.any { mime in it.supportedTypes && it.isHardwareAccelerated }
    }
}

/** Shows a [Picture] on a surface, as soon as each frame arrives. */
class VideoPlayer(
    private val picture: Picture,
    surface: Surface,
    private val askForKeyFrame: () -> Unit,
) {
    private val handlerThread = HandlerThread("video output", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val codec = MediaCodec.createDecoderByType(picture.info.codec)

    /** Buffers the decoder has free. */
    private val inputs = LinkedBlockingQueue<Int>()

    @Volatile
    private var stopped = false
    private var lastAsked = 0L

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            inputs += index
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            guarded { codec.releaseOutputBuffer(index, true) }
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit

        override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) {
            Log.w(TAG, "The decoder failed", error)
        }
    }

    init {
        val info = picture.info
        val (width, height) = info.width.toInt() to info.height.toInt()
        val format = MediaFormat.createVideoFormat(info.codec, width, height).apply {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_ROTATION, info.rotation.toInt())
            // Key frames of a detailed screen are larger than decoders expect.
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, (width * height).coerceIn(1 shl 20, 8 shl 20))
        }
        try {
            codec.setCallback(callback, Handler(handlerThread.looper))
            codec.configure(format, surface, null, 0)
            codec.start()
        } catch (e: RuntimeException) {
            codec.release()
            handlerThread.quitSafely()
            throw e
        }
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            guarded(::feed)
        }, "video input").start()
    }

    private fun feed() {
        var needsKey = true
        while (!stopped) {
            val frame = picture.receiver.next() ?: return
            if (stopped) return
            if (needsKey && !frame.key) {
                ask()
                continue
            }
            val index = inputs.poll(500, TimeUnit.MILLISECONDS)
            val buffer = index?.let(codec::getInputBuffer)
            if (buffer == null || buffer.capacity() < frame.data.size) {
                // A lost frame breaks all following ones up to the next key frame.
                if (index != null) codec.queueInputBuffer(index, 0, 0, 0, 0)
                needsKey = true
                ask()
                continue
            }
            buffer.clear()
            buffer.put(frame.data)
            codec.queueInputBuffer(index, 0, frame.data.size, frame.timeUs, 0)
            needsKey = false
        }
    }

    private fun ask() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAsked < 300) return
        lastAsked = now
        askForKeyFrame()
    }

    /** Must be called before the surface is gone. The picture itself continues to arrive. */
    fun stop() {
        stopped = true
        guarded(codec::stop)
        codec.release()
        handlerThread.quitSafely()
    }

    /** The decoder can be stopped while another thread uses it. */
    private fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (e: IllegalStateException) {
            if (!stopped) Log.w(TAG, "The decoder stopped", e)
        }
    }

    private companion object {
        const val TAG = "VideoPlayer"
    }
}
