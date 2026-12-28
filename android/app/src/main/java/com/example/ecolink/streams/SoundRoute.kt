package com.example.ecolink.streams

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.edit
import com.example.ecolink.R
import com.example.ecolink.ui.setup.isGranted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Chooses speaker and microphone for the running streams. Used on the main thread. */
class SoundRoute(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val preferences = context.getSharedPreferences("sound_route", Context.MODE_PRIVATE)
    private var running = emptyMap<StreamKey, StreamState>()

    /** Read by the threads that play and record. */
    @Volatile
    var asCall = false
        private set

    @Volatile
    private var onHeadset = false

    @Volatile
    private var loudUntil = 0L

    /** The phone rings or a call runs: sound from other devices waits. */
    @Volatile
    var isPhoneBusy = false
        private set

    /** Connected devices with a call that somebody has answered. */
    @Volatile
    private var calling = emptySet<String>()

    /** Here or on a connected device. Their microphones would send the talk around otherwise. */
    val isAnyoneCalling: Boolean get() = isPhoneBusy || calling.isNotEmpty()

    /** What comes from this device now may be the talk itself. */
    fun isCalling(deviceId: String): Boolean = deviceId in calling

    /** [isHere] is true during a call on this device, which Android may not have announced yet. */
    fun setCalls(isHere: Boolean, elsewhere: Set<String>) {
        isCallHere = isHere
        calling = elsewhere
        look(audio.mode)
    }

    private var isCallHere = false

    private fun look(mode: Int) {
        // In that mode another app talks, for example to somebody on the internet.
        val isOtherApp = mode == AudioManager.MODE_IN_COMMUNICATION && !asCall
        isPhoneBusy = isCallHere || mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE || isOtherApp
        apply()
    }

    private val handler = Handler(Looper.getMainLooper())

    private val modes = AudioManager.OnModeChangedListener(::look)

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) = apply()
        override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) = apply()
    }

    init {
        // The app was stopped by force while the sound was off.
        unmute()
        audio.registerAudioDeviceCallback(devices, handler)
        audio.addOnModeChangedListener(context.mainExecutor, modes)
    }

    fun update(running: Map<StreamKey, StreamState>) {
        this.running = running
        apply()
    }

    fun close() {
        audio.unregisterAudioDeviceCallback(devices)
        audio.removeOnModeChangedListener(modes)
        update(emptyMap())
    }

    /** The speaker plays something now. */
    fun played(peak: Float) {
        if (peak > AUDIBLE) loudUntil = SystemClock.elapsedRealtime() + ECHO_MS
    }

    /** Without Android's echo canceller only one side is heard at a time. */
    val mustPauseMicrophone: Boolean
        get() = asCall && !onHeadset && !canCancelEcho && SystemClock.elapsedRealtime() < loudUntil

    /** Muting took the sound away from the recording as well, which some devices do. */
    fun cannotMute() {
        if (preferences.getBoolean(CANNOT_MUTE, false)) return
        preferences.edit { putBoolean(CANNOT_MUTE, true) }
        apply()
    }

    val isMuted: Boolean get() = preferences.getBoolean(MUTED, false)

    val isMusicActive: Boolean get() = audio.isMusicActive

    private fun apply() {
        val headset = audio.availableCommunicationDevices.find(::isBluetoothHeadset)
        val hasHeadphones = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any(::isOnHead)
        val plan = soundPlan(running, hasHeadphones, headset != null)
        if (plan.muteHere && !preferences.getBoolean(CANNOT_MUTE, false)) mute() else unmute()
        // A real call decides for itself.
        val free = audio.mode != AudioManager.MODE_IN_CALL && audio.mode != AudioManager.MODE_RINGTONE
        if (plan.asCall && !free || plan.asCall == asCall && (headset != null) == onHeadset) return
        onHeadset = headset != null
        asCall = plan.asCall
        if (asCall) {
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            // Otherwise a phone would use its earpiece.
            val speaker =
                audio.availableCommunicationDevices.find { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            (headset ?: speaker)?.let(audio::setCommunicationDevice)
        } else {
            audio.clearCommunicationDevice()
            if (free) audio.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun mute() {
        // Silenced by the user already: then it must stay so afterwards.
        if (isMuted || _ignoresMute.value || audio.isStreamMute(AudioManager.STREAM_MUSIC)) return
        preferences.edit { putBoolean(MUTED, true) }
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        handler.postDelayed(::checkMute, 500)
    }

    /** Some phones, for example of vivo, take changes of the volume only from their own keys. */
    private fun checkMute() {
        if (!isMuted || audio.isStreamMute(AudioManager.STREAM_MUSIC) || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return
        preferences.edit { putBoolean(MUTED, false) }
        _ignoresMute.value = true
        Toast.makeText(context, R.string.sound_press_volume, Toast.LENGTH_LONG).show()
    }

    private fun unmute() {
        _ignoresMute.value = false
        if (!isMuted) return
        preferences.edit { putBoolean(MUTED, false) }
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
    }

    private fun isBluetoothHeadset(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && !isLoudspeaker(device.address)

    private fun isOnHead(device: AudioDeviceInfo): Boolean = when (device.type) {
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID -> true
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> !isLoudspeaker(device.address)
        else -> false
    }

    /** Bluetooth speakers and headphones look the same to the audio system. */
    @SuppressLint("MissingPermission")
    private fun isLoudspeaker(address: String): Boolean {
        if (!context.isGranted(Manifest.permission.BLUETOOTH_CONNECT)) return false
        val kind = try {
            context.getSystemService(BluetoothManager::class.java)?.adapter
                ?.getRemoteDevice(address)?.bluetoothClass?.deviceClass
        } catch (_: IllegalArgumentException) {
            null // Some versions of Android hide the address.
        }
        return kind == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER ||
            kind == BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO ||
            kind == BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO ||
            kind == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
    }

    companion object {
        val canCancelEcho: Boolean by lazy { AcousticEchoCanceler.isAvailable() }
        private val _ignoresMute = MutableStateFlow(false)

        /** Sound is shared and also heard here, because this device does not let apps turn it off. */
        val ignoresMute = _ignoresMute.asStateFlow()
        private const val MUTED = "muted"
        private const val CANNOT_MUTE = "cannot_mute"
        private const val AUDIBLE = 0.02f

        /** The buffer of the player and the sound in the room. */
        private const val ECHO_MS = 300L
    }
}
