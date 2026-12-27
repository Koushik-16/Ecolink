package com.example.ecolink.ui.device

import com.example.ecolink.calls.CallCenter
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.StreamKind
import com.example.ecolink.link.LinkedDevice

enum class ControlGroup { Use, Share, Live, Sound }

/** Everything one device can offer in its controls menu, in the order shown. */
enum class Control(val group: ControlGroup) {
    MirrorScreen(ControlGroup.Use),
    Apps(ControlGroup.Use),
    Calls(ControlGroup.Use),
    Messages(ControlGroup.Use),
    Browse(ControlGroup.Use),
    Remote(ControlGroup.Use),
    WatchCamera(ControlGroup.Use),
    TakePhoto(ControlGroup.Use),
    Ring(ControlGroup.Use),
    Ping(ControlGroup.Use),
    SendPhotos(ControlGroup.Share),
    SendFiles(ControlGroup.Share),
    SendFolder(ControlGroup.Share),
    SendClipboard(ControlGroup.Share),
    NewPhotos(ControlGroup.Share),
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

private val SENDING = listOf(Control.SendPhotos, Control.SendFiles, Control.SendFolder)

/**
 * The controls that work between this device and [other]. Both sides count: the
 * other one needs the ability, and so does this one, for example a camera.
 */
fun controlsFor(other: LinkedDevice, ownAbilities: Set<String>): List<Control> {
    if (other.isPaused) return emptyList()
    // Files wait for a device that is away; everything else needs a connection.
    if (!other.isConnected) return listOf(Control.Ring) + if (other.takesFiles) SENDING else emptyList()
    val theirs = other.features
    val isPc = other.peer.kind == DeviceKind.PC
    // Screens and cameras go to the Windows app and to every device that says it can show them.
    val hasViewer = isPc && !other.isOverBluetooth || "viewer" in theirs
    return buildList {
        if ("screen" in theirs) add(Control.MirrorScreen)
        if ("apps" in theirs) add(Control.Apps)
        // Also while the phone does not allow it yet: the control then asks for it.
        if ("calls" in theirs || CallCenter.CALLS_OFF in theirs) add(Control.Calls)
        if ("sms" in theirs) add(Control.Messages)
        if ("browse" in theirs) add(Control.Browse)
        if ("touchpad" in theirs) add(Control.Remote)
        if ("camera" in theirs) add(Control.WatchCamera)
        if ("capture" in theirs) add(Control.TakePhoto)
        add(Control.Ring)
        if ("ping" in theirs) add(Control.Ping)
        if (other.takesFiles) addAll(SENDING)
        if ("clipboard" in theirs) add(Control.SendClipboard)
        if (isPc && "files" in theirs) add(Control.NewPhotos)
        if (hasViewer && "screen" in ownAbilities) add(Control.ShareScreen)
        if (hasViewer && "camera" in ownAbilities) add(Control.ShareCamera)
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
