package com.example.ecolink.link

import com.example.ecolink.apps.AppCenter
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.calls.FloatingCall
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.files.FolderSync
import com.example.ecolink.files.NewPhotos
import com.example.ecolink.files.SharedFiles
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.input.RemoteInput
import com.example.ecolink.notifications.NotificationCenter
import com.example.ecolink.notifications.Player
import com.example.ecolink.remote.DeviceAlerts
import com.example.ecolink.remote.PcRemote
import com.example.ecolink.sms.SmsCenter
import com.example.ecolink.streams.HeadphoneSwitch
import com.example.ecolink.streams.StreamCenter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/** A part of the app that works with other devices. */
interface Feature {
    /** What this device can do for others; see `NodeConfig.features` in the core. */
    val abilities: Set<String> get() = emptySet()

    /** Called every time the link starts, before any event. */
    fun onStart(node: Node) {}

    /** Called every few seconds. Finds changes that Android does not announce, such as permissions. */
    fun onCheck() {}

    /** Called for one event after the other in the background. Must not wait for anything. */
    fun onEvent(event: NodeEvent) {}

    /**
     * A device is connected, or it and this one can do more together than before. Time
     * to send how things are, because it has missed what was sent earlier.
     */
    fun onConnected(deviceId: String) {}

    /**
     * The connection to a device has broken off just now. Most often it is back within a few
     * seconds. If not, the event `SessionDown` follows, after which it counts as away.
     */
    fun onLost(deviceId: String) {}

    /** A connected device stopped offering [gone], or the user turned it off here. */
    fun onGone(deviceId: String, gone: Set<String>) {}

    /** The user has turned [parts] off on this device. */
    fun onTurnedOff(parts: Set<Part>) {}
}

@Module
@InstallIn(SingletonComponent::class)
abstract class FeatureModule {
    @Binds @IntoSet abstract fun floatingCall(feature: FloatingCall): Feature
    @Binds @IntoSet abstract fun headphones(feature: HeadphoneSwitch): Feature
    @Binds @IntoSet abstract fun transfers(feature: TransferCenter): Feature
    @Binds @IntoSet abstract fun sharedFiles(feature: SharedFiles): Feature
    @Binds @IntoSet abstract fun clipboard(feature: ClipboardSync): Feature
    @Binds @IntoSet abstract fun activityLog(feature: ActivityLog): Feature
    @Binds @IntoSet abstract fun notifications(feature: NotificationCenter): Feature
    @Binds @IntoSet abstract fun player(feature: Player): Feature
    @Binds @IntoSet abstract fun calls(feature: CallCenter): Feature
    @Binds @IntoSet abstract fun newPhotos(feature: NewPhotos): Feature
    @Binds @IntoSet abstract fun remoteInput(feature: RemoteInput): Feature
    @Binds @IntoSet abstract fun sms(feature: SmsCenter): Feature
    @Binds @IntoSet abstract fun streams(feature: StreamCenter): Feature
    @Binds @IntoSet abstract fun apps(feature: AppCenter): Feature
    @Binds @IntoSet abstract fun soundSettings(feature: SoundSettings): Feature
    @Binds @IntoSet abstract fun folderSync(feature: FolderSync): Feature
    @Binds @IntoSet abstract fun pcRemote(feature: PcRemote): Feature
    @Binds @IntoSet abstract fun problems(feature: ProblemFinder): Feature
    @Binds @IntoSet abstract fun alerts(feature: DeviceAlerts): Feature
}
