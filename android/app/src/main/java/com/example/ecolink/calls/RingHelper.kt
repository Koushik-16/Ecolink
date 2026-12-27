package com.example.ecolink.calls

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech

/** While the phone rings: says who calls, and notices when the phone is turned over. For the main thread. */
class RingHelper(private val context: Context, private val onTurnedOver: () -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private var voice: TextToSpeech? = null
    private var isWatching = false
    private var wasFaceUp = false

    fun watch() {
        if (isWatching) return
        val gravity = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        wasFaceUp = false
        isWatching = sensors.registerListener(this, gravity, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun say(text: String) {
        if (voice != null) return
        // Silent and vibrating phones stay quiet.
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            val ready = engine
            if (status != TextToSpeech.SUCCESS || ready == null || voice !== ready) return@TextToSpeech
            ready.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            repeat(3) {
                ready.speak(text, TextToSpeech.QUEUE_ADD, null, "caller$it")
                ready.playSilentUtterance(3000, TextToSpeech.QUEUE_ADD, null)
            }
        }
        voice = engine
    }

    /** The phone no longer rings, or was silenced. */
    fun stop() {
        voice?.shutdown()
        voice = null
        if (isWatching) sensors.unregisterListener(this)
        isWatching = false
    }

    fun vibrate() = context.getSystemService(Vibrator::class.java)
        .vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))

    override fun onSensorChanged(event: SensorEvent) {
        val up = event.values[2]
        // A phone that already lies on its face rings as usual.
        if (up > -3) wasFaceUp = true
        if (wasFaceUp && up < -8) {
            stop()
            onTurnedOver()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
