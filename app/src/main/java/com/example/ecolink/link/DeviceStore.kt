package com.example.ecolink.link

import android.content.Context
import android.util.AtomicFile
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.core.decodePeers
import com.example.ecolink.core.encodePeers
import com.example.ecolink.core.generateIdentity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

/** This device's keys and its paired devices, encrypted on disk. */
@Singleton
class DeviceStore @Inject constructor(
    @ApplicationContext context: Context,
    private val box: KeystoreBox,
) {
    class Saved(val identity: ByteArray, val peers: List<PeerRecord>)

    private val identityFile = AtomicFile(File(context.noBackupFilesDir, "identity"))
    private val peersFile = AtomicFile(File(context.noBackupFilesDir, "peers"))

    /** True once a device has been paired. Cheap: does not decrypt anything. */
    val hasPeers: Boolean get() = peersFile.baseFile.exists()

    fun load(): Saved {
        val identity = read(identityFile)
        if (identity != null) {
            return Saved(identity, read(peersFile)?.let(::decodePeers).orEmpty())
        }
        // First start, or the hardware key was lost. Other devices only know the
        // old identity, so the old list is useless and devices must pair again.
        val created = generateIdentity()
        peersFile.delete()
        write(identityFile, created)
        return Saved(created, emptyList())
    }

    fun savePeers(peers: List<PeerRecord>) {
        if (peers.isEmpty()) peersFile.delete() else write(peersFile, encodePeers(peers))
    }

    private fun read(file: AtomicFile): ByteArray? = try {
        box.open(file.readFully())
    } catch (_: FileNotFoundException) {
        null
    }

    private fun write(file: AtomicFile, plain: ByteArray) {
        val sealed = box.seal(plain)
        val stream = file.startWrite()
        try {
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}
