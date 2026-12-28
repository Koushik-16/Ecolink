package com.example.ecolink.streams

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val WAIT_US = 10_000L
private const val RATE = SoundFormat.USUAL_RATE

/** Runs a codec for sound step by step, on the thread that uses it. */
private class SoundCodec(private val codec: MediaCodec, format: MediaFormat, flags: Int) : AutoCloseable {
    private val info = MediaCodec.BufferInfo()

    init {
        try {
            codec.configure(format, null, null, flags)
            codec.start()
        } catch (e: RuntimeException) {
            codec.release()
            throw e
        }
    }

    /** Puts [data] in and hands out everything that is ready. */
    fun run(data: ByteArray, timeUs: Long, onReady: (ByteArray, Long) -> Unit) {
        val index = codec.dequeueInputBuffer(WAIT_US)
        if (index >= 0) {
            codec.getInputBuffer(index)?.apply {
                clear()
                put(data)
            }
            codec.queueInputBuffer(index, 0, data.size, timeUs, 0)
        }
        while (true) {
            val ready = codec.dequeueOutputBuffer(info, 0)
            if (ready == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (ready < 0) return
            val result = ByteArray(info.size)
            codec.getOutputBuffer(ready)?.let {
                it.position(info.offset)
                it.get(result)
            }
            codec.releaseOutputBuffer(ready, false)
            val isSound = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            if (isSound && result.isNotEmpty()) onReady(result, info.presentationTimeUs)
        }
    }

    override fun close() = codec.release()
}

/** Turns 16-bit sound with 48 kHz into packets of 20 ms. */
class OpusEncoder(channels: Int, bitrate: Int) : AutoCloseable {
    private val codec = SoundCodec(
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS),
        MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, RATE / 50 * channels * 2)
        },
        MediaCodec.CONFIGURE_FLAG_ENCODE,
    )

    fun encode(sound: ByteArray, timeUs: Long, onPacket: (ByteArray, Long) -> Unit) = codec.run(sound, timeUs, onPacket)

    override fun close() = codec.close()
}

/** What an Ogg file would say about the sound. Android's decoder asks for it. */
fun opusHeader(channels: Int): ByteArray = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
    .put("OpusHead".toByteArray()).put(1).put(channels.toByte())
    .putShort(0).putInt(RATE).putShort(0).put(0).array()

/** Turns packets back into 16-bit sound with 48 kHz. */
class OpusDecoder(channels: Int) : AutoCloseable {
    private val codec = SoundCodec(
        MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS),
        MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, channels).apply {
            fun ns(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0, value)
            setByteBuffer("csd-0", ByteBuffer.wrap(opusHeader(channels)))
            setByteBuffer("csd-1", ns(0))
            setByteBuffer("csd-2", ns(80_000_000))
        },
        0,
    )

    fun decode(packet: ByteArray, timeUs: Long, onSound: (ByteArray) -> Unit) =
        codec.run(packet, timeUs) { sound, _ -> onSound(sound) }

    override fun close() = codec.close()
}
