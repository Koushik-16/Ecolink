package com.example.ecolink.link

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException

/** A small file that is encrypted with the hardware-backed key and never backed up. */
class SecretFile(context: Context, private val box: KeystoreBox, name: String) {
    private val file = AtomicFile(File(context.noBackupFilesDir, name))

    val exists: Boolean get() = file.baseFile.exists()

    /** Null when the file does not exist or can never be read again. */
    fun read(): ByteArray? = try {
        box.open(file.readFully())
    } catch (_: FileNotFoundException) {
        null
    }

    fun write(plain: ByteArray) {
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

    fun delete() = file.delete()
}
