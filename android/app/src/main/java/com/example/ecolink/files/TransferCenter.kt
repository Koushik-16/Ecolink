package com.example.ecolink.files

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.util.Log
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.FileEntry
import com.example.ecolink.core.FileHandle
import com.example.ecolink.core.FileSource
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkState
import com.example.ecolink.link.backgroundScope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

val TransferState.isFinished: Boolean
    get() = this == TransferState.DONE || this == TransferState.CANCELLED || this == TransferState.FAILED

/** Replaces the entry with the same id or puts a new one first. Forgets the oldest finished ones. */
fun List<Transfer>.with(transfer: Transfer): List<Transfer> {
    if (any { it.id == transfer.id }) return map { if (it.id == transfer.id) transfer else it }
    var finished = 0
    return listOf(transfer) + filter { !it.state.isFinished || ++finished < MAX_FINISHED }
}

private const val MAX_FINISHED = 200

/** How many transfers are not finished, and how much of them has arrived, from 0 to 1. */
fun List<Transfer>.progress(): Pair<Int, Float> {
    val open = filterNot { it.state.isFinished }
    val size = open.sumOf { it.size.toDouble() }
    return open.size to if (size > 0) (open.sumOf { it.transferred.toDouble() } / size).toFloat() else 0f
}

/** Sends files and keeps track of transfers in both directions. */
@Singleton
class TransferCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val notification: TransferNotification,
    private val receiveFolder: ReceiveFolder,
) : Feature {
    /** A file that was chosen, but not opened yet. */
    private class Chosen(val uri: Uri, val name: String, val modifiedMs: Long)

    private val scope = backgroundScope(Dispatchers.IO, "TransferCenter")
    private val resolver = context.contentResolver

    private val _transfers = MutableStateFlow(emptyList<Transfer>())

    /** Newest first. */
    val transfers = _transfers.asStateFlow()

    private val meter = SpeedMeter(SystemClock::elapsedRealtime)
    private val _speeds = MutableStateFlow(emptyMap<String, Speed>())

    /** How fast the running transfers are, by their ids. */
    val speeds = _speeds.asStateFlow()
    private var measuring: Job? = null

    private val _received = MutableStateFlow(emptyMap<String, Uri>())

    /** Where received files can be opened, by the id of their transfer. */
    val received = _received.asStateFlow()

    private val _sent = MutableStateFlow(emptyMap<String, Uri>())

    /** What is or was sent, by the id of its transfer. */
    val sent = _sent.asStateFlow()

    /** A file that this app itself has asked for. */
    private class Fetching(val deviceId: String, val entry: FileEntry) {
        @Volatile
        var transferId: String? = null
        val result = CompletableDeferred<File?>()
    }

    private val fetchLock = Mutex()

    @Volatile
    private var fetching: Fetching? = null

    override val abilities = setOf("files")

    override fun onEvent(event: NodeEvent) {
        val transfer = (event as? NodeEvent.Transfer)?.transfer ?: return
        // First, because [fetch] looks at the result as soon as the list changes.
        val isFetched = !transfer.outgoing && isFetched(transfer)
        _transfers.update { it.with(transfer) }
        if (!isFetched) measure(transfer)
        notification.show(_transfers.value, speeds.value)
        if (transfer.state == TransferState.DONE && !transfer.outgoing && !isFetched) received(transfer)
    }

    @Synchronized
    private fun measure(transfer: Transfer) {
        meter.update(transfer)
        _speeds.value = meter.speeds()
        if (meter.isEmpty || measuring?.isActive == true) return
        // A transfer that stands still reports nothing, and its speed has to fall all the same.
        measuring = scope.launch {
            while (measureAgain()) delay(1000)
        }
    }

    @Synchronized
    private fun measureAgain(): Boolean {
        _speeds.value = meter.speeds()
        if (meter.isEmpty) measuring = null
        return !meter.isEmpty
    }

    /**
     * Fetches a file from another device without a notification and returns where
     * it was saved, or null. One at a time, because the transfer does not say why it comes.
     */
    suspend fun fetch(deviceId: String, entry: FileEntry): File? = fetchLock.withLock {
        val request = Fetching(deviceId, entry)
        fetching = request
        try {
            link.withNode { it.fetchFile(deviceId, entry.id) }
            // It has to begin soon, and may then take as long as it wants.
            withTimeoutOrNull(START_MS) { transfers.first { request.transferId != null } } ?: return@withLock null
            coroutineScope {
                val watch = launch {
                    waitUntilGone(deviceId)
                    request.result.complete(null)
                }
                request.result.await().also { watch.cancel() }
            }
        } finally {
            fetching = null
        }
    }

    /** Returns when the device has been away for a minute. Shorter breaks do not end a transfer. */
    private suspend fun waitUntilGone(deviceId: String) {
        fun LinkState.has() = devices.any { it.peer.deviceId == deviceId && it.isConnected }
        do link.state.first { !it.has() }
        while (withTimeoutOrNull(60_000) { link.state.first { it.has() } } != null)
    }

    /** Whether the transfer brings the file that [fetch] waits for. */
    private fun isFetched(transfer: Transfer): Boolean {
        val request = fetching ?: return false
        if (request.deviceId != transfer.deviceId) return false
        if (request.transferId == null) {
            val sameName = transfer.name == request.entry.name
            val sameFile = transfer.size == request.entry.size &&
                transfer.name.substringAfterLast('.') == request.entry.name.substringAfterLast('.')
            if (sameName || sameFile) request.transferId = transfer.id
        }
        if (request.transferId != transfer.id) return false
        if (transfer.state.isFinished) {
            request.result.complete(transfer.path?.takeIf { transfer.state == TransferState.DONE }?.let(::File))
        }
        return true
    }

    /** The returned job ends when all files are open, so that their permission may expire. */
    fun send(deviceId: String, uris: List<Uri>): Job =
        scope.launch {
            sendAll(deviceId, uris.asSequence().map { uri ->
                val (name, modified) = describe(uri)
                Chosen(uri, name, modified)
            })
        }

    /** Sends one file and returns how it ended. */
    suspend fun sendAndWait(deviceId: String, uri: Uri): TransferState = try {
        val (name, modified) = describe(uri)
        val id = send(deviceId, Chosen(uri, name, modified))
        transfers.mapNotNull { all -> all.find { it.id == id } }.first { it.state.isFinished }.state
    } catch (e: IOException) {
        Log.w(TAG, "A file could not be sent", e)
        TransferState.CANCELLED
    } catch (e: SecurityException) {
        Log.w(TAG, "A file could not be sent", e)
        TransferState.CANCELLED
    } catch (e: CoreException) {
        Log.w(TAG, "A file could not be sent", e)
        TransferState.FAILED
    }

    /** Sends everything inside a folder chosen in Android's file picker. */
    fun sendFolder(deviceId: String, tree: Uri) {
        scope.launch {
            val root = DocumentsContract.getTreeDocumentId(tree)
            val name = describe(DocumentsContract.buildDocumentUriUsingTree(tree, root)).first
            sendAll(deviceId, filesIn(tree, root, name))
        }
    }

    fun cancel(id: String) = control { it.cancelTransfer(id) }
    fun pause(id: String) = control { it.pauseTransfer(id) }
    fun resume(id: String) = control { it.resumeTransfer(id) }
    fun clearFinished() {
        _transfers.update { all -> all.filterNot { it.state.isFinished } }
        _received.value = emptyMap()
        _sent.update { sent -> sent.filterKeys { id -> transfers.value.any { it.id == id } } }
    }

    private fun control(action: (Node) -> Unit) {
        scope.launch { link.current?.let(action) }
    }

    private suspend fun sendAll(deviceId: String, files: Sequence<Chosen>) {
        for (file in files) {
            // Every waiting file stays open, and Android limits open files.
            transfers.first { all -> all.count { it.outgoing && !it.state.isFinished } < MAX_OPEN }
            try {
                send(deviceId, file)
            } catch (e: Exception) {
                if (e is CoreException.NotPaired) return
                Log.w(TAG, "A file could not be sent", e)
                notification.showUnreadable(file.name)
            }
        }
    }

    private suspend fun send(deviceId: String, file: Chosen): String {
        val opened = resolver.openFileDescriptor(file.uri, "r") ?: throw IOException("Not available")
        return if (opened.statSize < 0) {
            // A stream without a size, for example from a cloud app.
            val copy = File.createTempFile("send", null, context.cacheDir)
            try {
                ParcelFileDescriptor.AutoCloseInputStream(opened).use { input ->
                    copy.outputStream().use(input::copyTo)
                }
                ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY).use {
                    queue(deviceId, it, file)
                }
            } finally {
                // The open file stays readable until it is closed.
                copy.delete()
            }
        } else {
            opened.use { queue(deviceId, it, file) }
        }
    }

    /** Returns the id of the transfer. */
    private suspend fun queue(deviceId: String, opened: ParcelFileDescriptor, file: Chosen): String =
        // The core closes its own duplicate, unless it refuses the file at once.
        link.withNode { node ->
            val descriptor = opened.dup().detachFd()
            try {
                node.sendFile(
                    deviceId, FileSource(FileHandle.Descriptor(descriptor), file.name, file.modifiedMs),
                ).also { id -> _sent.update { it + (id to file.uri) } }
            } catch (e: CoreException) {
                if (e !is CoreException.File) ParcelFileDescriptor.adoptFd(descriptor).close()
                throw e
            }
        }

    private fun describe(uri: Uri): Pair<String, Long> {
        var name: String? = null
        var modified = 0L
        try {
            resolver.query(uri, null, null, null, null)?.use { row ->
                if (row.moveToFirst()) {
                    row.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = row.getString(it) }
                    row.getColumnIndex(Document.COLUMN_LAST_MODIFIED).takeIf { it >= 0 }
                        ?.let { modified = row.getLong(it) }
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "A provider did not describe its file", e)
        }
        return (name ?: uri.lastPathSegment ?: "file").replace('/', '_') to modified
    }

    private fun filesIn(tree: Uri, folder: String, path: String): Sequence<Chosen> = sequence {
        val folders = mutableListOf<Pair<String, String>>()
        val files = mutableListOf<Chosen>()
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED,
        )
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
        resolver.query(children, columns, null, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                val childPath = "$path/${rows.getString(1).replace('/', '_')}"
                if (rows.getString(2) == Document.MIME_TYPE_DIR) {
                    folders += rows.getString(0) to childPath
                } else {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))
                    files += Chosen(uri, childPath, rows.getLong(3))
                }
            }
        }
        yieldAll(files)
        for ((id, childPath) in folders) yieldAll(filesIn(tree, id, childPath))
    }

    private fun received(transfer: Transfer) {
        val path = transfer.path ?: return
        scope.launch {
            val moved = receiveFolder.take(File(path))
            if (moved != null) return@launch received(transfer, moved)
            // Makes the file visible in gallery and file apps.
            MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, uri: Uri? -> received(transfer, uri) }
        }
    }

    private fun received(transfer: Transfer, uri: Uri?) {
        if (uri != null) _received.update { it + (transfer.id to uri) }
        notification.showReceived(transfer, uri)
    }

    private companion object {
        const val TAG = "TransferCenter"
        const val MAX_OPEN = 500
        const val START_MS = 30_000L
    }
}
