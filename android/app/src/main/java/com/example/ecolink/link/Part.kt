package com.example.ecolink.link

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.example.ecolink.R
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.StreamKind

/**
 * A part of EcoLink that the user can turn off on this device. It then neither offers
 * it to other devices nor uses it with them. The Windows app has the same parts, [key]
 * and [features] included. A ring or ping always works, so that a lost device is found.
 */
enum class Part(
    val key: String,
    val features: Set<String>,
    @param:StringRes val title: Int,
    @param:StringRes val text: Int,
    @param:DrawableRes val icon: Int,
) {
    Files("files", setOf("files"), R.string.part_files, R.string.part_files_text, R.drawable.ic_file),
    Browse("browse", setOf("browse"), R.string.part_browse, R.string.part_browse_text, R.drawable.ic_folder),
    Clipboard("clipboard", setOf("clipboard"), R.string.part_clipboard, R.string.part_clipboard_text, R.drawable.ic_clipboard),
    Calls(
        "calls", setOf("calls", "dialer", "calls_off", "call_audio"),
        R.string.part_calls, R.string.part_calls_text, R.drawable.ic_call,
    ),
    Messages("sms", setOf("sms"), R.string.part_messages, R.string.part_messages_text, R.drawable.ic_chat),
    Notifications(
        "notifications", setOf("notifications"),
        R.string.part_notifications, R.string.part_notifications_text, R.drawable.ic_bell,
    ),
    Player("player", setOf("player"), R.string.part_player, R.string.part_player_text, R.drawable.ic_play),
    Screen("screen", setOf("screen", "input", "live_touch"), R.string.part_screen, R.string.part_screen_text, R.drawable.ic_mirror),
    Camera("camera", setOf("camera", "capture", "camera_control"), R.string.part_camera, R.string.part_camera_text, R.drawable.ic_camera),
    Sound("sound", setOf("system_audio"), R.string.part_sound, R.string.part_sound_text, R.drawable.ic_volume),
    Microphone("microphone", setOf("microphone"), R.string.part_microphone, R.string.part_microphone_text, R.drawable.ic_mic),
    Apps("apps", setOf("apps", "links"), R.string.part_apps, R.string.part_apps_text, R.drawable.ic_apps),
    Control("control", setOf("touchpad", "commands"), R.string.part_control, R.string.part_control_text, R.drawable.ic_mouse),
    SoundSettings(
        "sound_settings", setOf("sound_settings", "do_not_disturb", "headset_switch"),
        R.string.part_sound_settings, R.string.part_sound_settings_text, R.drawable.ic_controls,
    ),
}

/** Whether a part works when those in [off] are turned off. Browsing ends with a file on its way. */
fun Part.isOn(off: Set<Part>): Boolean = this !in off && (this != Part.Browse || Part.Files !in off)

/** What is left of the [features] of any device when the parts in [off] are turned off here. */
fun usable(features: Collection<String>, off: Set<Part>): Set<String> {
    if (off.isEmpty()) return features.toSet()
    val gone = Part.entries.filterNot { it.isOn(off) }.flatMap { it.features }.toMutableSet()
    // Both show or play what several parts send.
    if (Part.Screen in off && Part.Camera in off) gone += "viewer"
    if (Part.Sound in off && Part.Microphone in off) gone += "speaker"
    return features.toSet() - gone
}

val StreamKind.part: Part
    get() = when (this) {
        StreamKind.SCREEN -> Part.Screen
        StreamKind.CAMERA -> Part.Camera
        StreamKind.SYSTEM_AUDIO -> Part.Sound
        StreamKind.MICROPHONE -> Part.Microphone
    }

/** The parts a message belongs to: one of them has to be on. Empty for what always works. */
val FeatureMessage.parts: Set<Part>
    get() = when (this) {
        is FeatureMessage.Clipboard -> setOf(Part.Clipboard)
        is FeatureMessage.NotificationPosted,
        is FeatureMessage.NotificationRemoved,
        is FeatureMessage.NotificationInput -> setOf(Part.Notifications)
        is FeatureMessage.NowPlaying,
        is FeatureMessage.PlayerCommand -> setOf(Part.Player)
        is FeatureMessage.Calls,
        is FeatureMessage.CallInput,
        is FeatureMessage.PhoneBook -> setOf(Part.Calls)
        // Moves the pointer of a PC, and touches a mirrored screen.
        is FeatureMessage.PointerInput -> setOf(Part.Control, Part.Screen)
        is FeatureMessage.SmsThreads,
        is FeatureMessage.SmsRequest,
        is FeatureMessage.SmsPage,
        is FeatureMessage.SmsSend,
        is FeatureMessage.SmsResult -> setOf(Part.Messages)
        is FeatureMessage.AppsRequest,
        is FeatureMessage.AppList,
        is FeatureMessage.OpenApp,
        is FeatureMessage.OpenLink -> setOf(Part.Apps)
        is FeatureMessage.SettingInput -> setOf(Part.SoundSettings)
        is FeatureMessage.CommandList,
        is FeatureMessage.RunCommand -> setOf(Part.Control)
        is FeatureMessage.Capture -> setOf(Part.Camera)
        is FeatureMessage.Ping -> emptySet()
    }

/** The same for a message that has arrived. A pointer can only touch this screen, there is no touchpad to turn off. */
val FeatureMessage.partsHere: Set<Part>
    get() = if (this is FeatureMessage.PointerInput) setOf(Part.Screen) else parts
