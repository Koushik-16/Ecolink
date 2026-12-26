package com.example.ecolink.link

import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.files.SharedFiles
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.history.ActivityLog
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

    /** Called for one event after the other in the background. Must not wait for anything. */
    fun onEvent(event: NodeEvent) {}
}

@Module
@InstallIn(SingletonComponent::class)
abstract class FeatureModule {
    @Binds @IntoSet abstract fun transfers(feature: TransferCenter): Feature
    @Binds @IntoSet abstract fun sharedFiles(feature: SharedFiles): Feature
    @Binds @IntoSet abstract fun clipboard(feature: ClipboardSync): Feature
    @Binds @IntoSet abstract fun activityLog(feature: ActivityLog): Feature
}
