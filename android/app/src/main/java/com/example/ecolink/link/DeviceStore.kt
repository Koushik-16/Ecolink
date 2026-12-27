package com.example.ecolink.link

import android.content.Context
import androidx.core.content.edit
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.core.decodePeers
import com.example.ecolink.core.encodePeers
import com.example.ecolink.core.generateIdentity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** This device's keys and its paired devices, encrypted on disk. */
@Singleton
class DeviceStore @Inject constructor(
    @ApplicationContext context: Context,
    box: KeystoreBox,
) {
    class Saved(val identity: ByteArray, val peers: List<PeerRecord>)

    private val identityFile = SecretFile(context, box, "identity")
    private val peersFile = SecretFile(context, box, "peers")

    /** True once a device has been paired. Cheap: does not decrypt anything. */
    val hasPeers: Boolean get() = peersFile.exists

    private val preferences = context.getSharedPreferences("devices", Context.MODE_PRIVATE)

    /** Ids of devices the user has disconnected. */
    var paused: Set<String>
        get() = preferences.getStringSet(PAUSED, null).orEmpty().toSet()
        set(ids) = preferences.edit { putStringSet(PAUSED, ids) }

    fun load(): Saved {
        val identity = identityFile.read()
        if (identity != null) {
            return Saved(identity, peersFile.read()?.let(::decodePeers).orEmpty())
        }
        // First start, or the hardware key was lost. Other devices only know the
        // old identity, so the old list is useless and devices must pair again.
        val created = generateIdentity()
        peersFile.delete()
        identityFile.write(created)
        return Saved(created, emptyList())
    }

    fun savePeers(peers: List<PeerRecord>) {
        if (peers.isEmpty()) peersFile.delete() else peersFile.write(encodePeers(peers))
    }

    private companion object {
        const val PAUSED = "paused"
    }
}
