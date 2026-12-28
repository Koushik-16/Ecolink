package com.example.ecolink.streams

/** How sound travels to another device. */
data class SoundFormat(val codec: String, val sampleRate: Int, val channels: Int) {
    /** Of PCM; Opus is recorded and played with 16 bits. */
    val bytesPerSample: Int get() = if (codec == RAW_24) 3 else 2
    val packetMs: Int get() = if (codec == OPUS) 20 else 10
    val packetFrames: Int get() = sampleRate * packetMs / 1000
    val packetBytes: Int get() = packetFrames * channels * bytesPerSample

    companion object {
        const val RAW = "audio/raw"
        const val RAW_24 = "audio/raw24"
        const val OPUS = "audio/opus"
        const val USUAL_RATE = 48_000
        const val HIGH_RATE = 96_000
    }
}

/** What matters for the choice of a [SoundFormat]. */
data class SoundWay(
    /** What the other device can do. */
    val features: Set<String>,
    val isOverBluetooth: Boolean,
    /** The most it wants; 0 if it did not say. */
    val maxSampleRate: Int,
    /** What this device mixes its sound with. More would only make the packets larger. */
    val ownSampleRate: Int,
    /** The user prefers less data. */
    val savesData: Boolean = false,
)

/** The best format for the way to the other device. */
fun soundFormat(way: SoundWay, isMicrophone: Boolean): SoundFormat {
    val channels = if (isMicrophone) 1 else 2
    val compressed = way.isOverBluetooth || way.savesData && "opus" in way.features
    if (compressed) return SoundFormat(SoundFormat.OPUS, SoundFormat.USUAL_RATE, channels)
    // Voices gain nothing from it.
    if (isMicrophone || "hires_audio" !in way.features) return SoundFormat(SoundFormat.RAW, SoundFormat.USUAL_RATE, channels)
    val isHigh = way.maxSampleRate >= SoundFormat.HIGH_RATE && way.ownSampleRate >= SoundFormat.HIGH_RATE
    return SoundFormat(SoundFormat.RAW_24, if (isHigh) SoundFormat.HIGH_RATE else SoundFormat.USUAL_RATE, channels)
}
