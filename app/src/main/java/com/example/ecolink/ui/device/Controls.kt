package com.example.ecolink.ui.device

import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.StreamKind
import com.example.ecolink.link.LinkedDevice

enum class ControlGroup { Share, Live, Sound }

/** Everything one device can offer in its controls menu, in the order shown. */
enum class Control(val group: ControlGroup) {
    SendFiles(ControlGroup.Share),
    SendFolder(ControlGroup.Share),
    SendClipboard(ControlGroup.Share),
    Browse(ControlGroup.Share),
    Calls(ControlGroup.Live),
    ShareScreen(ControlGroup.Live),
    ShareCamera(ControlGroup.Live),
    ShareSound(ControlGroup.Sound),
    ShareMicrophone(ControlGroup.Sound),
    PlaySound(ControlGroup.Sound),
    Listen(ControlGroup.Sound),
}

/** The stream a control starts or stops, and whether it is played here. */
val Control.stream: Pair<StreamKind, Boolean>?
    get() = when (this) {
        Control.ShareScreen -> StreamKind.SCREEN to false
        Control.ShareCamera -> StreamKind.CAMERA to false
        Control.ShareSound -> StreamKind.SYSTEM_AUDIO to false
        Control.ShareMicrophone -> StreamKind.MICROPHONE to false
        Control.PlaySound -> StreamKind.SYSTEM_AUDIO to true
        Control.Listen -> StreamKind.MICROPHONE to true
        else -> null
    }

/**
 * The controls that work between this device and [other]. Both sides count: the
 * other one needs the ability, and so does this one, for example a camera.
 */
fun controlsFor(other: LinkedDevice, ownAbilities: Set<String>, ownKind: DeviceKind): List<Control> {
    // Files wait for a device that is away; everything else needs a connection.
    if (!other.isConnected) return listOf(Control.SendFiles, Control.SendFolder)
    val theirs = other.features
    val isPc = other.peer.kind == DeviceKind.PC
    return buildList {
        if ("files" in theirs) {
            add(Control.SendFiles)
            add(Control.SendFolder)
        }
        if ("clipboard" in theirs) add(Control.SendClipboard)
        if ("browse" in theirs) add(Control.Browse)
        // A phone has its own calls, so phones do not show each other's.
        if ("calls" in theirs && ownKind != DeviceKind.PHONE) add(Control.Calls)
        // Only the Windows app shows pictures.
        if (isPc && "screen" in ownAbilities) add(Control.ShareScreen)
        if (isPc && "camera" in ownAbilities) add(Control.ShareCamera)
        if ("speaker" in theirs) {
            if ("system_audio" in ownAbilities) add(Control.ShareSound)
            if ("microphone" in ownAbilities) add(Control.ShareMicrophone)
        }
        if ("speaker" in ownAbilities) {
            if ("system_audio" in theirs) add(Control.PlaySound)
            if ("microphone" in theirs) add(Control.Listen)
        }
    }
}
