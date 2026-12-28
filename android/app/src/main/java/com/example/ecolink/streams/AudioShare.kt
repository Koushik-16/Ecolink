package com.example.ecolink.streams

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.projection.MediaProjection
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.MediaFrame
import com.example.ecolink.core.MediaSender
import com.example.ecolink.core.SendOutcome
import com.example.ecolink.core.StreamInfo

/**
 * Sends sound: as it is over the network, and compressed over Bluetooth. When the way
 * changes, the stream starts again in the format that fits, without asking the user again.
 */
class AudioShare private constructor(
    private val isMicrophone: Boolean,
    private val newRecord: (SoundFormat) -> AudioRecord,
    private val route: SoundRoute,
    private val target: StreamTarget,
    private val open: OpenStream,
    private val onEnded: () -> Unit,
) : Share {
    private enum class End { Stopped, Closed, OtherFormat }

    @Volatile
    private var stopped = false

    @Volatile
    private var muted = false

    @Volatile
    private var savesData = false

    /** The device does not record in high quality. */
    private var isPlain = false
    private val howls = HowlGuard()

    init {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                run()
            } catch (e: CoreException) {
                Log.w(TAG, "The sound stream could not be opened", e)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Recording failed", e)
            } finally {
                if (!stopped) onEnded()
            }
        }, "audio share").start()
    }

    /** The best format now, or null while the device is away. */
    private fun format(): SoundFormat? {
        val best = soundFormat(target.way(savesData) ?: return null, isMicrophone)
        val isHigh = best.codec == SoundFormat.RAW_24
        return if (isPlain && isHigh) SoundFormat(SoundFormat.RAW, SoundFormat.USUAL_RATE, best.channels) else best
    }

    private fun run() {
        while (!stopped) {
            val format = waitForFormat() ?: return
            val sender = try {
                val (codec, rate, channels) = format
                open(StreamInfo(codec, 0u, 0u, rate.toUInt(), channels.toUInt(), 0u))
            } catch (e: CoreException) {
                // The way has changed in this moment. Without a new one, waiting ends by itself.
                Log.i(TAG, "No way for ${format.codec}: ${e.javaClass.simpleName}")
                Thread.sleep(RETRY_MS)
                continue
            }
            val end = try {
                send(sender, format)
            } finally {
                sender.stop()
            }
            // Whether the connection is gone is known a moment later.
            if (end == End.Closed) Thread.sleep(RETRY_MS)
            if (end == End.Stopped || end == End.Closed && !target.mayComeBack) return
        }
    }

    private fun waitForFormat(): SoundFormat? {
        val until = SystemClock.elapsedRealtime() + KEEP_MS
        while (!stopped && SystemClock.elapsedRealtime() < until) {
            format()?.let { return it }
            if (!target.mayComeBack) return null
            Thread.sleep(RETRY_MS)
        }
        return null
    }

    private fun record(format: SoundFormat): AudioRecord? = try {
        newRecord(format).also { it.startRecording() }
    } catch (e: RuntimeException) {
        if (format.codec != SoundFormat.RAW_24) throw e
        Log.i(TAG, "No recording with 24 bits and ${format.sampleRate} Hz", e)
        null
    }

    private fun send(sender: MediaSender, format: SoundFormat): End {
        val record = record(format)
        if (record == null) {
            isPlain = true
            return End.OtherFormat
        }
        // Removes what the own speaker plays, if the device can do it.
        val canceller = if (isMicrophone && SoundRoute.canCancelEcho) {
            AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
        } else {
            null
        }
        val opus = if (format.codec != SoundFormat.OPUS) null else OpusEncoder(
            format.channels, if (isMicrophone) VOICE_BITRATE else MUSIC_BITRATE,
        )
        try {
            return pump(record, sender, format, opus)
        } finally {
            opus?.close()
            canceller?.release()
            record.release()
        }
    }

    private fun pump(record: AudioRecord, sender: MediaSender, format: SoundFormat, opus: OpusEncoder?): End {
        val start = SystemClock.elapsedRealtimeNanos() / 1000
        val perSecond = 1000 / format.packetMs
        var packets = 0L
        var silent = 0
        var outcome = SendOutcome.SENT
        while (!stopped) {
            val data = ByteArray(format.packetBytes)
            if (record.read(data, 0, data.size, AudioRecord.READ_BLOCKING) != data.size) return End.Stopped
            val time = start + packets++ * format.packetMs * 1000
            if (isMicrophone) clean(data)
            // Silence costs battery and network for nothing. The end of a sound is still sent.
            silent = if (data.all { it == 0.toByte() }) silent + 1 else 0
            // Recorded nothing although an app plays: this device mutes the recording as well.
            if (!isMicrophone && silent == perSecond * 2 && route.isMuted && route.isMusicActive) route.cannotMute()
            // For example Bluetooth is replaced by Wi-Fi, or the user wants to save data.
            if (packets % perSecond == 0L && format().let { it != null && it != format }) return End.OtherFormat
            if (muted || silent > perSecond / 2) continue
            if (opus == null) {
                outcome = sender.send(MediaFrame(data, time, true))
            } else {
                opus.encode(data, time) { packet, at -> outcome = sender.send(MediaFrame(packet, at, true)) }
            }
            if (outcome == SendOutcome.WAY_CHANGED) return End.OtherFormat
            if (outcome == SendOutcome.CLOSED) return End.Closed
        }
        return End.Stopped
    }

    private fun clean(data: ByteArray) {
        // During a call, people in the room would hear themselves from the other devices.
        if (route.mustPauseMicrophone || route.isAnyoneCalling) {
            data.fill(0)
            return
        }
        howls.listen(data)
        if (howls.gain < 1f) scale(data, howls.gain)
    }

    override fun change(state: StreamState) {
        muted = state.muted
        savesData = state.savesData
    }

    override fun stop() {
        stopped = true
    }

    companion object {
        private const val TAG = "AudioShare"
        private const val MUSIC_BITRATE = 128_000
        private const val VOICE_BITRATE = 40_000
        private const val RETRY_MS = 500L

        /** How long the sound waits for a lost device. */
        private const val KEEP_MS = 2 * 60_000L

        // The caller has checked the permission.
        @SuppressLint("MissingPermission")
        fun microphone(route: SoundRoute, target: StreamTarget, open: OpenStream, onEnded: () -> Unit) = AudioShare(
            isMicrophone = true,
            { builder(it).setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION).build() },
            route, target, open, onEnded,
        )

        /** What other apps play. Apps can forbid this, and calls are never included. */
        @SuppressLint("MissingPermission")
        fun playback(
            projection: MediaProjection,
            route: SoundRoute,
            target: StreamTarget,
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
            return AudioShare(
                isMicrophone = false, { builder(it).setAudioPlaybackCaptureConfig(sources).build() },
                route, target, open, onEnded,
            )
        }

        private fun builder(format: SoundFormat): AudioRecord.Builder {
            val mask = if (format.channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
            val encoding =
                if (format.bytesPerSample == 3) AudioFormat.ENCODING_PCM_24BIT_PACKED else AudioFormat.ENCODING_PCM_16BIT
            val least = AudioRecord.getMinBufferSize(format.sampleRate, mask, encoding)
            return AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(format.sampleRate).setChannelMask(mask).setEncoding(encoding).build()
                )
                .setBufferSizeInBytes(least.coerceAtLeast(format.packetBytes * 4))
        }
    }
}
