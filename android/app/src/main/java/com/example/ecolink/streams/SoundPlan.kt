package com.example.ecolink.streams

import com.example.ecolink.core.StreamKind

/** How this device plays and records, so that nobody hears an echo. */
data class SoundPlan(
    /** Speaker and microphone work as in a call, where Android removes the speaker from the recording. */
    val asCall: Boolean,
    /** Own sound is only heard on the other device, not on both with a delay. */
    val muteHere: Boolean,
)

fun soundPlan(
    running: Map<StreamKey, StreamState>,
    hasHeadphones: Boolean,
    hasBluetoothMicrophone: Boolean,
): SoundPlan {
    val hears = running.keys.any { it.incoming && !it.kind.isPicture }
    val talks = running.keys.any { !it.incoming && it.kind == StreamKind.MICROPHONE }
    val shared = running.filterKeys { !it.incoming && it.kind == StreamKind.SYSTEM_AUDIO }.values
    return SoundPlan(
        // Android records from a Bluetooth headset only in a call, and its user may be far from this device.
        // Other headphones keep the sound away from the microphone, and sound better than a call.
        asCall = talks && (hasBluetoothMicrophone || hears && !hasHeadphones),
        // Muting would also silence what arrives from other devices.
        muteHere = shared.isNotEmpty() && shared.none { it.playHere || it.muted } && !hears && !hasHeadphones,
    )
}

/** Peak of little-endian sound, from 0 to 1. Of 24 bits, the upper 16 are enough. */
fun peak(data: ByteArray, bytesPerSample: Int = 2): Float {
    var highest = 0
    for (i in bytesPerSample - 2 until data.size - 1 step bytesPerSample) highest = maxOf(highest, kotlin.math.abs(sample(data, i)))
    return highest / 32768f
}

private fun sample(data: ByteArray, at: Int): Int = (data[at + 1].toInt() shl 8) or (data[at].toInt() and 0xFF)

/** Changes the loudness of 16-bit little-endian sound in place. */
fun scale(data: ByteArray, gain: Float) {
    for (i in 0 until data.size - 1 step 2) {
        val value = (sample(data, i) * gain).toInt().coerceIn(-32768, 32767)
        data[i] = value.toByte()
        data[i + 1] = (value shr 8).toByte()
    }
}

/**
 * Hears when a microphone picks up the loudspeaker that plays it, which grows into
 * a loud, pure tone. Speech and music are never that pure for that long. The
 * microphone then stays quieter until it is started again.
 */
class HowlGuard {
    var gain = 1f
        private set
    private var pureFor = 0

    /** Looks at 10 ms of mono sound with 48 kHz, as recorded. */
    fun listen(data: ByteArray) {
        // 8 kHz is enough, and there speech differs clearly from a tone.
        val low = FloatArray(data.size / 2 / STEP) { i ->
            var sum = 0f
            for (j in 0 until STEP) sum += sample(data, (i * STEP + j) * 2)
            sum / STEP / 32768f
        }
        pureFor = if (peak(data) > LOUD && impurity(low) < PURE) pureFor + 1 else 0
        if (pureFor < PACKETS) return
        pureFor = 0
        gain = (gain * 0.35f).coerceAtLeast(0.04f)
    }

    /** Every sample of a pure tone follows from the two before it. Returns the part that does not. */
    private fun impurity(x: FloatArray): Float {
        var r11 = 0f; var r12 = 0f; var r22 = 0f; var p1 = 0f; var p2 = 0f; var energy = 0f
        for (n in 2 until x.size) {
            r11 += x[n - 1] * x[n - 1]
            r12 += x[n - 1] * x[n - 2]
            r22 += x[n - 2] * x[n - 2]
            p1 += x[n] * x[n - 1]
            p2 += x[n] * x[n - 2]
            energy += x[n] * x[n]
        }
        val determinant = r11 * r22 - r12 * r12
        if (energy == 0f || determinant <= 1e-9f) return 1f
        val a = (p1 * r22 - p2 * r12) / determinant
        val b = (p2 * r11 - p1 * r12) / determinant
        return ((energy - a * p1 - b * p2) / energy).coerceIn(0f, 1f)
    }

    private companion object {
        const val STEP = 6
        const val LOUD = 0.2f
        const val PURE = 0.01f
        const val PACKETS = 30
    }
}
