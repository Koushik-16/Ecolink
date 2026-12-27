package com.example.ecolink.link

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.SettingInput
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Lets paired devices change the volume, the ringer and "do not disturb" of this one. */
@Singleton
class SoundSettings @Inject constructor(
    @ApplicationContext context: Context,
    private val link: LinkManager,
) : Feature {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    override val abilities: Set<String>
        get() = buildSet {
            if (!audio.isVolumeFixed) add("sound_settings")
            // Android gives this together with access to notifications.
            if (notifications.isNotificationPolicyAccessGranted) add("do_not_disturb")
        }

    override fun onEvent(event: NodeEvent) {
        val input = ((event as? NodeEvent.Message)?.message as? FeatureMessage.SettingInput)?.v1 ?: return
        try {
            apply(input)
        } catch (e: SecurityException) {
            // Only "do not disturb" and leaving it need the user's permission.
            Log.w("SoundSettings", "Android does not allow this change", e)
        }
        link.refreshAbilities()
    }

    /** Changes a setting of another device. Its next status shows the result. */
    fun change(deviceId: String, setting: String, value: String) =
        link.send(deviceId, FeatureMessage.SettingInput(SettingInput(setting, value)))

    private fun apply(input: SettingInput) {
        when (input.setting) {
            "volume" -> {
                val percent = input.value.toIntOrNull()?.coerceIn(0, 100) ?: return
                val stream = AudioManager.STREAM_MUSIC
                val least = audio.getStreamMinVolume(stream)
                val range = audio.getStreamMaxVolume(stream) - least
                audio.setStreamVolume(stream, least + (range * percent + 50) / 100, 0)
            }
            "mute" -> audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (input.value == "on") AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0,
            )
            "ringer" -> audio.ringerMode = when (input.value) {
                "normal" -> AudioManager.RINGER_MODE_NORMAL
                "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                "silent" -> AudioManager.RINGER_MODE_SILENT
                else -> return
            }
            "do_not_disturb" -> notifications.setInterruptionFilter(
                when (input.value) {
                    "on" -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    "off" -> NotificationManager.INTERRUPTION_FILTER_ALL
                    else -> return
                }
            )
        }
    }
}
