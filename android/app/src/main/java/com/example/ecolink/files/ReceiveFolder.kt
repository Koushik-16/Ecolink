package com.example.ecolink.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import android.webkit.MimeTypeMap
import com.example.ecolink.Settings
import com.example.ecolink.link.receiveFolder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The folder the user has chosen for received files. They always arrive in
 * Downloads/EcoLink and are moved when they are complete, so nothing is lost if
 * the chosen folder is gone, for example with its memory card.
 */
@Singleton
class ReceiveFolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: Settings,
) {
    private val resolver = context.contentResolver

    /** Two files of one new folder must not both create it. */
    private val folders = Mutex()

    private val chosen: Uri?
        get() = settings.values.value.receiveTree?.let(Uri::parse)

    /** Name of the chosen folder; null for Downloads/EcoLink, also if the folder is gone. */
    fun name(): String? = chosen?.let { tree ->
        try {
            resolver.query(rootOf(tree), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: RuntimeException) { // Whatever the app that owns the folder throws.
            Log.i(TAG, "The folder is not available: ${e.javaClass.simpleName}")
            null
        }
    }

    fun choose(tree: Uri) {
        if (tree == chosen) return
        val wasAdded = resolver.persistedUriPermissions.any { it.uri == tree }
        resolver.takePersistableUriPermission(tree, ACCESS)
        forget()
        // Other devices see it only if the user has added it for them as well.
        settings.update { it.copy(receiveTree = tree.toString(), isReceiveTreeShared = wasAdded) }
    }

    /** Back to Downloads/EcoLink. Files that were received stay where they are. */
    fun reset() {
        forget()
        settings.update { it.copy(receiveTree = null, isReceiveTreeShared = false) }
    }

    private fun forget() {
        val old = chosen ?: return
        if (settings.values.value.isReceiveTreeShared) return
        try {
            resolver.releasePersistableUriPermission(old, ACCESS)
        } catch (_: SecurityException) {
            // Already taken away.
        }
    }

    /** Moves a received file and returns its new place, or null if it stays where it is. */
    suspend fun take(file: File): Uri? {
        val tree = chosen ?: return null
        var target: Uri? = null
        try {
            val path = file.relativeTo(receiveFolder).invariantSeparatorsPath.split('/')
            if (".." in path) return null
            val folder = folders.withLock { path.dropLast(1).fold(rootOf(tree), ::subfolder) }
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
            // Another file with this name is not overwritten: Android then adds a number.
            target = DocumentsContract.createDocument(resolver, folder, type ?: "application/octet-stream", file.name)
                ?: throw FileNotFoundException()
            val copied = (resolver.openOutputStream(target) ?: throw FileNotFoundException()).use { output ->
                file.inputStream().use { it.copyTo(output, COPY_BUFFER) }
            }
            if (copied != file.length()) throw IOException("Only a part was copied")
        } catch (e: Exception) {
            if (e !is IOException && e !is RuntimeException) throw e
            Log.w(TAG, "A file stays in Downloads", e)
            target?.let(::discard)
            return null
        }
        removeOriginal(file)
        return target
    }

    private fun discard(target: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, target)
        } catch (e: Exception) {
            Log.w(TAG, "An incomplete copy could not be removed", e)
        }
    }

    /** Also removes the folders that came with it once they are empty. */
    private fun removeOriginal(file: File) {
        if (!file.delete()) return
        var folder = file.parentFile
        while (folder != null && folder != receiveFolder && folder.startsWith(receiveFolder) && folder.delete()) {
            folder = folder.parentFile
        }
    }

    private fun subfolder(parent: Uri, name: String): Uri {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        resolver.query(children, columns, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                if (rows.getString(1) == name && rows.getString(2) == Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(parent, rows.getString(0))
                }
            }
        }
        return DocumentsContract.createDocument(resolver, parent, Document.MIME_TYPE_DIR, name)
            ?: throw FileNotFoundException()
    }

    private fun rootOf(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private companion object {
        const val TAG = "ReceiveFolder"
        const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val COPY_BUFFER = 256 * 1024
    }
}
