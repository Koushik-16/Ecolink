package com.example.ecolink.streams

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.example.ecolink.core.MediaReceiver
import com.example.ecolink.core.StreamInfo
import java.io.IOException

/** Plays sound from another device with as little delay as possible. */
class SoundPlayer(
    private val stream: MediaReceiver,
    info: StreamInfo,
    private val route: SoundRoute,
    /** The device where the sound comes from. */
    private val deviceId: String,
    private val onEnded: () -> Unit,
) : Share {
    private val format = SoundFormat(info.codec, info.sampleRate.toInt(), info.channels.toInt())
    private val isOpus = format.codec == SoundFormat.OPUS

    @Volatile
    private var volume = 1f

    init {
        val isKnown = format.codec == SoundFormat.RAW || format.codec == SoundFormat.RAW_24 ||
            isOpus && format.sampleRate == SoundFormat.USUAL_RATE
        if (!isKnown || format.sampleRate !in 8_000..192_000 || format.channels !in 1..2) {
            stream.stop()
            throw IOException("Unknown sound format ${info.codec}")
        }
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                play()
            } catch (e: RuntimeException) {
                Log.w("SoundPlayer", "The sound cannot be played", e)
            } finally {
                stream.stop()
                onEnded()
            }
        }, "sound player").start()
    }

    /** Has room for [MOST_MS], and uses only as much as the network needs. */
    private fun track(asCall: Boolean): AudioTrack {
        val mask = if (format.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val encoding =
            if (format.bytesPerSample == 3) AudioFormat.ENCODING_PCM_24BIT_PACKED else AudioFormat.ENCODING_PCM_16BIT
        val least = AudioTrack.getMinBufferSize(format.sampleRate, mask, encoding)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (asCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                    .setContentType(if (asCall) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MUSIC)
                    // Sharing this device's sound must not send it back to where it came from.
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(format.sampleRate).setChannelMask(mask).setEncoding(encoding).build()
            )
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(maxOf(least, frames(MOST_MS) * format.channels * format.bytesPerSample))
            .build()
        track.bufferSizeInFrames = frames(if (isOpus) MOST_MS else FIRST_MS)
        return track
    }

    private fun frames(ms: Int) = format.sampleRate * ms / 1000

    private fun play() {
        val decoder = if (isOpus) OpusDecoder(format.channels) else null
        var asCall = route.asCall
        var track = track(asCall)
        try {
            track.play()
            var applied = 1f
            var gaps = 0
            var lastTime = 0L
            while (true) {
                if (asCall != route.asCall) {
                    asCall = route.asCall
                    track.release()
                    track = track(asCall)
                    applied = 1f
                    gaps = 0
                    track.play()
                }
                val wanted = if (route.isPhoneBusy || route.isCalling(deviceId)) 0f else volume
                if (applied != wanted) {
                    applied = wanted
                    track.setVolume(applied)
                }
                // Null ends the stream. A pause only means that nothing plays there.
                val frame = stream.next() ?: break
                // Without a pause there, a gap here comes from the network: more is kept ready from now on.
                val follows = frame.timeUs - lastTime <= format.packetMs * 1500L
                if (track.underrunCount != gaps) {
                    gaps = track.underrunCount
                    if (follows) track.bufferSizeInFrames = track.bufferSizeInFrames + frames(STEP_MS)
                }
                lastTime = frame.timeUs
                var isBroken = false
                val out: (ByteArray) -> Unit = { sound ->
                    if (asCall) route.played(peak(sound, format.bytesPerSample) * applied)
                    if (track.write(sound, 0, sound.size) < 0) isBroken = true
                }
                if (decoder == null) out(frame.data) else decoder.decode(frame.data, frame.timeUs, out)
                if (isBroken) break
            }
        } finally {
            decoder?.close()
            track.release()
        }
    }

    override fun change(state: StreamState) {
        volume = if (state.muted) 0f else state.volume
    }

    override fun stop() = stream.stop()

    private companion object {
        /** Little enough that voices in a video still fit to the picture. */
        const val FIRST_MS = 50
        const val STEP_MS = 20

        /** Bluetooth delivers unevenly. */
        const val MOST_MS = 200
    }
}
