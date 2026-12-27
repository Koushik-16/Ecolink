package com.example.ecolink.files

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Size
import android.webkit.MimeTypeMap
import com.example.ecolink.R
import com.example.ecolink.Settings
import com.example.ecolink.core.FileEntry
import com.example.ecolink.core.FileHandle
import com.example.ecolink.core.FileProvider
import com.example.ecolink.core.FileProviderException
import com.example.ecolink.core.FileSource
import com.example.ecolink.core.FolderPage
import com.example.ecolink.core.Node
import com.example.ecolink.link.Feature
import com.example.ecolink.link.Part
import com.example.ecolink.link.isOn
import com.example.ecolink.link.receiveFolder
import com.example.ecolink.sms.MmsParts
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The photos and files that paired devices can look through. Ids come back from
 * other devices, so every one is checked against what the user has allowed:
 * - `images`, `videos`, `audio`: media collections, items are `images/123`
 * - `path:/storage/...`: received files, and everything in builds with full file access
 * - `doc:<tree>|<document>`: folders the user has added
 * - `mms:123`: pictures in text messages, only with the permission to read those
 */
@Singleton
class SharedFiles @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: Settings,
) : Feature, FileProvider {
    private enum class Collection(val key: String, val uri: Uri, val permission: String, val title: Int,
        /** Only folders with one of these names. */
        val folders: List<String> = emptyList(),
    ) {
        Images(
            "images", MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            Manifest.permission.READ_MEDIA_IMAGES, R.string.browse_photos,
        ),
        Videos(
            "videos", MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            Manifest.permission.READ_MEDIA_VIDEO, R.string.browse_videos,
        ),
        Audio(
            "audio", MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            Manifest.permission.READ_MEDIA_AUDIO, R.string.browse_audio,
        ),

        /** Where the phone apps of the brands save recorded calls. Other apps cannot record calls. */
        Recordings(
            "recordings", MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            Manifest.permission.READ_MEDIA_AUDIO, R.string.browse_recordings,
            listOf("Recordings/Call", "Recordings/Record/Call", "Record/Call", "Call", "CallRecordings", "MIUI/sound_recorder/call_rec"),
        ),
    }

    private val resolver = context.contentResolver

    override val abilities = setOf("browse")

    override fun onStart(node: Node) = node.setFileProvider(this)

    /** The user may have turned it off a moment ago. Pictures of messages belong to the messages. */
    private fun requireOn(id: String) {
        val part = if (id.startsWith(MMS)) Part.Messages else Part.Browse
        if (!part.isOn(settings.values.value.off)) throw FileProviderException.NotAllowed()
    }

    override fun list(folder: String, offset: UInt, limit: UInt): FolderPage = checked {
        requireOn(folder)
        val collection = Collection.entries.find { it.key == folder }
        when {
            folder.isEmpty() -> FolderPage(topLevel(), false)
            collection != null -> media(collection, offset.toInt(), limit.toInt())
            folder.startsWith(PATH) -> page(files(allowedFile(folder)), offset, limit)
            folder.startsWith(DOC) -> page(documents(allowedDocument(folder)), offset, limit)
            else -> throw FileProviderException.NotFound()
        }
    }

    override fun thumbnail(id: String, size: UInt): ByteArray = checked {
        requireOn(id)
        val wanted = Size(size.toInt(), size.toInt())
        val bitmap = if (id.startsWith(PATH)) {
            val file = allowedFile(id)
            when (mimeType(file).substringBefore('/')) {
                "image" -> ThumbnailUtils.createImageThumbnail(file, wanted, null)
                "video" -> ThumbnailUtils.createVideoThumbnail(file, wanted, null)
                "audio" -> ThumbnailUtils.createAudioThumbnail(file, wanted, null)
                else -> throw FileProviderException.NotFound()
            }
        } else if (id.startsWith(MMS)) {
            val source = ImageDecoder.createSource(resolver, uriOf(id))
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                decoder.setTargetSampleSize((longest / wanted.width).coerceAtLeast(1))
            }
        } else {
            resolver.loadThumbnail(uriOf(id), wanted, null)
        }
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    override fun open(id: String): FileSource = checked {
        requireOn(id)
        if (id.startsWith(PATH)) {
            val file = allowedFile(id)
            FileSource(FileHandle.Path(file.path), file.name, file.lastModified())
        } else {
            val uri = uriOf(id)
            val entry = describe(uri)
            val opened = resolver.openFileDescriptor(uri, "r") ?: throw FileProviderException.NotFound()
            FileSource(FileHandle.Descriptor(opened.detachFd()), entry.first, entry.second)
        }
    }

    override fun delete(id: String): Unit = checked {
        requireOn(id)
        if (!settings.values.value.allowDeleting) throw FileProviderException.NotAllowed()
        val deleted = when {
            id.startsWith(PATH) -> allowedFile(id).let { it.isFile && it.delete() }
            id.startsWith(DOC) -> DocumentsContract.deleteDocument(resolver, uriOf(id))
            else -> resolver.delete(uriOf(id), null, null) > 0
        }
        if (!deleted) throw FileProviderException.NotAllowed()
    }

    override fun read(id: String, offset: ULong, length: UInt): ByteArray = checked {
        requireOn(id)
        val opened = if (id.startsWith(PATH)) {
            ParcelFileDescriptor.open(allowedFile(id), ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            resolver.openFileDescriptor(uriOf(id), "r") ?: throw FileProviderException.NotFound()
        }
        opened.use {
            val data = ByteArray(length.toInt())
            var done = 0
            try {
                while (done < data.size) {
                    val read = Os.pread(it.fileDescriptor, data, done, data.size - done, offset.toLong() + done)
                    if (read <= 0) break
                    done += read
                }
            } catch (_: ErrnoException) {
                // Some cloud apps only offer a stream, which has no positions.
                throw FileProviderException.Unsupported()
            }
            data.copyOf(done)
        }
    }

    /** Folders the user added in the settings, without those that are gone. */
    fun addedFolders(): List<Pair<Uri, String>> = resolver.persistedUriPermissions
        .filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) && isShared(it.uri) }
        .mapNotNull { permission ->
            try {
                permission.uri to describe(rootOf(permission.uri)).first
            } catch (_: FileProviderException) {
                null
            } catch (_: RuntimeException) { // Whatever the app that owns the folder throws.
                null
            }
        }

    /** Choosing a folder for received files does not show it to other devices. */
    private fun isShared(tree: Uri): Boolean =
        settings.values.value.let { it.receiveTree != tree.toString() || it.isReceiveTreeShared }

    fun addFolder(tree: Uri) {
        resolver.takePersistableUriPermission(tree, ACCESS)
        if (settings.values.value.receiveTree == tree.toString()) {
            settings.update { it.copy(isReceiveTreeShared = true) }
        }
    }

    fun removeFolder(tree: Uri) {
        if (settings.values.value.receiveTree == tree.toString()) {
            settings.update { it.copy(isReceiveTreeShared = false) }
        } else {
            resolver.releasePersistableUriPermission(tree, ACCESS)
        }
    }

    private fun topLevel(): List<FileEntry> = buildList {
        for (collection in Collection.entries) {
            if (collection == Collection.Recordings && !hasRecordings()) continue
            if (canRead(collection)) add(folderEntry(collection.key, context.getString(collection.title)))
        }
        add(folderEntry(PATH + receiveFolder.path, context.getString(R.string.browse_received)))
        if (Environment.isExternalStorageManager()) {
            val root = Environment.getExternalStorageDirectory()
            add(folderEntry(PATH + root.path, context.getString(R.string.browse_everything)))
        }
        for ((tree, name) in addedFolders()) {
            add(folderEntry("$DOC$tree|${DocumentsContract.getTreeDocumentId(tree)}", name))
        }
    }

    private fun canRead(collection: Collection): Boolean =
        context.isGranted(collection.permission) || collection in setOf(Collection.Images, Collection.Videos) &&
            context.isGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    private fun hasRecordings(): Boolean =
        canRead(Collection.Recordings) && media(Collection.Recordings, 0, 1).entries.isNotEmpty()

    // ---- Photos, videos and music ----

    private fun media(collection: Collection, offset: Int, limit: Int): FolderPage {
        if (!canRead(collection)) throw FileProviderException.NotAllowed()
        val columns = arrayOf(
            MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.SIZE,
            MediaColumns.DATE_MODIFIED, MediaColumns.MIME_TYPE,
        )
        val query = Bundle().apply {
            if (collection.folders.isNotEmpty()) {
                val column = MediaColumns.RELATIVE_PATH
                putString(
                    ContentResolver.QUERY_ARG_SQL_SELECTION, collection.folders.joinToString(" OR ") { "$column LIKE ?" },
                )
                putStringArray(
                    ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, collection.folders.map { "$it/%" }.toTypedArray(),
                )
            }
            // QUERY_ARG_SORT_DIRECTION would only apply to the last of several columns.
            putString(
                ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "${MediaColumns.DATE_MODIFIED} DESC, ${MediaColumns._ID} DESC",
            )
            // One more than wanted shows whether there is another page.
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit + 1)
            putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
        }
        val entries = resolver.query(collection.uri, columns, query, null)?.use { rows ->
            rows.map {
                FileEntry(
                    id = "${collection.key}/${getLong(0)}",
                    name = getString(1).orEmpty(),
                    isFolder = false,
                    size = getLong(2).coerceAtLeast(0).toULong(),
                    modifiedMs = getLong(3) * 1000,
                    mimeType = getString(4).orEmpty(),
                )
            }
        }.orEmpty()
        return FolderPage(entries.take(limit), entries.size > limit)
    }

    // ---- Plain files ----

    private fun allowedFile(id: String): File {
        val file = File(id.removePrefix(PATH)).canonicalFile
        val root = if (Environment.isExternalStorageManager()) {
            Environment.getExternalStorageDirectory()
        } else {
            receiveFolder
        }
        if (!file.startsWith(root.canonicalFile)) throw FileProviderException.NotAllowed()
        return file
    }

    private fun files(folder: File): List<FileEntry> =
        folder.listFiles().orEmpty().filterNot { it.isHidden }.map {
            FileEntry(
                PATH + it.path, it.name, it.isDirectory, it.length().toULong(), it.lastModified(),
                if (it.isDirectory) "" else mimeType(it),
            )
        }

    private fun mimeType(file: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"

    // ---- Added folders ----

    private fun rootOf(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** Android itself checks that the document is inside the tree. */
    private fun allowedDocument(id: String): Uri {
        val (tree, document) = id.removePrefix(DOC).split('|', limit = 2)
            .takeIf { it.size == 2 } ?: throw FileProviderException.NotFound()
        val added = addedFolders().find { it.first.toString() == tree }
            ?: throw FileProviderException.NotAllowed()
        return DocumentsContract.buildDocumentUriUsingTree(added.first, document)
    }

    private fun documents(folder: Uri): List<FileEntry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            folder, DocumentsContract.getDocumentId(folder),
        )
        val tree = DocumentsContract.buildTreeDocumentUri(
            folder.authority, DocumentsContract.getTreeDocumentId(folder),
        )
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
        return resolver.query(children, columns, null, null)?.use { rows ->
            rows.map {
                val isFolder = getString(2) == Document.MIME_TYPE_DIR
                FileEntry(
                    "$DOC$tree|${getString(0)}", getString(1).orEmpty(), isFolder, getLong(3).toULong(),
                    getLong(4), if (isFolder) "" else getString(2).orEmpty(),
                )
            }
        }.orEmpty()
    }

    // ---- Helpers ----

    private fun uriOf(id: String): Uri {
        if (id.startsWith(DOC)) return allowedDocument(id)
        if (id.startsWith(MMS)) {
            if (!context.isGranted(Manifest.permission.READ_SMS)) throw FileProviderException.NotAllowed()
            val part = id.removePrefix(MMS).toLongOrNull() ?: throw FileProviderException.NotFound()
            return ContentUris.withAppendedId(MmsParts.URI, part)
        }
        val collection = Collection.entries.find { it.key == id.substringBefore('/') }
        val number = id.substringAfter('/', "").toLongOrNull()
        if (collection == null || number == null) throw FileProviderException.NotFound()
        if (!canRead(collection)) throw FileProviderException.NotAllowed()
        return ContentUris.withAppendedId(collection.uri, number)
    }

    private fun describe(uri: Uri): Pair<String, Long> {
        if (uri.authority == MmsParts.URI.authority) return MmsParts.nameOf(resolver, uri) to 0
        val isDocument = DocumentsContract.isDocumentUri(context, uri)
        // Documents and media use the same column for the name, but not for the time.
        val time = if (isDocument) Document.COLUMN_LAST_MODIFIED else MediaColumns.DATE_MODIFIED
        return resolver.query(uri, arrayOf(MediaColumns.DISPLAY_NAME, time), null, null)?.use { row ->
            if (row.moveToFirst()) row.getString(0) to row.getLong(1) * (if (isDocument) 1 else 1000) else null
        } ?: throw FileProviderException.NotFound()
    }

    private fun folderEntry(id: String, name: String) = FileEntry(id, name, true, 0u, 0, "")

    private fun page(all: List<FileEntry>, offset: UInt, limit: UInt): FolderPage {
        val sorted = all.sortedWith(
            compareByDescending<FileEntry> { it.isFolder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )
        val end = (offset + limit).toInt()
        return FolderPage(sorted.drop(offset.toInt()).take(limit.toInt()), sorted.size > end)
    }

    private inline fun <T> Cursor.map(row: Cursor.() -> T): List<T> = buildList {
        while (moveToNext()) add(row())
    }

    /** Turns Android's exceptions into the ones the other device understands. */
    private inline fun <T> checked(action: () -> T): T = try {
        action()
    } catch (e: FileProviderException) {
        throw e
    } catch (_: SecurityException) { // Includes RecoverableSecurityException.
        throw FileProviderException.NotAllowed()
    } catch (_: IOException) {
        throw FileProviderException.NotFound()
    } catch (e: RuntimeException) {
        throw FileProviderException.Failed(e.javaClass.simpleName)
    }

    private companion object {
        const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val PATH = "path:"
        const val DOC = "doc:"
        const val MMS = MmsParts.PREFIX
    }
}
