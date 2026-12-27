package com.example.ecolink.files

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaScannerConnection
import android.util.Log
import androidx.core.content.edit
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.FileEntry
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.backgroundScope
import com.example.ecolink.link.receiveFolder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A folder of another device that has a copy here. */
data class SyncedFolder(
    val deviceId: String,
    val folderId: String,
    val name: String,
    /** Where the copy is inside the folder for received files. Stays the same when the device gets another name. */
    val place: String = "",
)

/** A place that no other folder uses, also if two phones or two folders have the same name. */
fun placeFor(device: String, folder: String, used: Collection<String>): String {
    val wanted = "${safeName(device.ifEmpty { "Device" })}/${safeName(folder)}"
    return generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted ($it)" }
        .first { place -> used.none { it.equals(place, ignoreCase = true) } }
}

/** How a copy is doing. [open] files are still missing or old. */
data class SyncProgress(val isRunning: Boolean, val open: Int = 0, val failed: Boolean = false)

/**
 * Keeps copies of folders of other devices up to date: new and changed files are
 * fetched, and files that are deleted there stay here. For both directions, both
 * devices keep a copy.
 */
@Singleton
class FolderSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val transfers: TransferCenter,
) : Feature {
    private val scope = backgroundScope(Dispatchers.IO, "FolderSync")
    private val preferences: SharedPreferences =
        context.getSharedPreferences("synced_folders", Context.MODE_PRIVATE)
    private val _folders = MutableStateFlow(load())
    val folders = _folders.asStateFlow()
    private val _progress = MutableStateFlow(emptyMap<SyncedFolder, SyncProgress>())
    val progress = _progress.asStateFlow()

    /** Devices to look at. One worker, so a folder is never synchronised twice at once. */
    private val wanted = Channel<String>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (deviceId in wanted) {
                for (folder in folders.value.filter { it.deviceId == deviceId }) {
                    if (isConnected(deviceId)) sync(folder)
                }
            }
        }
        scope.launch {
            while (true) {
                delay(INTERVAL_MS)
                folders.value.map { it.deviceId }.distinct().filter(::isConnected).forEach { wanted.trySend(it) }
            }
        }
    }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.PeerRemoved -> change { all -> all.filterNot { it.deviceId == event.deviceId } }
            else -> Unit
        }
    }

    override fun onConnected(deviceId: String) = syncNow(deviceId)

    fun syncNow(deviceId: String) {
        if (folders.value.any { it.deviceId == deviceId }) wanted.trySend(deviceId)
    }

    fun add(folder: SyncedFolder) {
        change { all ->
            val others = all.filterNot { it.isSame(folder) }
            others + folder.copy(place = placeFor(nameOf(folder.deviceId), folder.name, others.map { it.place }))
        }
        wanted.trySend(folder.deviceId)
    }

    /** The files that were copied stay. */
    fun remove(folder: SyncedFolder) = change { all -> all.filterNot { it.isSame(folder) } }

    /** Where the copy is. */
    fun target(folder: SyncedFolder): File =
        File(receiveFolder, folder.place.ifEmpty { placeFor(nameOf(folder.deviceId), folder.name, emptyList()) })

    private fun nameOf(deviceId: String): String =
        link.state.value.devices.find { it.peer.deviceId == deviceId }?.label.orEmpty()

    private fun SyncedFolder.isSame(other: SyncedFolder) =
        deviceId == other.deviceId && folderId == other.folderId

    private fun isConnected(deviceId: String) =
        link.state.value.devices.any { it.peer.deviceId == deviceId && it.isConnected && "browse" in it.features }

    private suspend fun sync(folder: SyncedFolder) {
        _progress.update { it + (folder to SyncProgress(isRunning = true)) }
        var failed = 0
        try {
            val outdated = outdated(folder)
            for ((done, file) in outdated.withIndex()) {
                if (folders.value.none { it.isSame(folder) } || !isConnected(folder.deviceId)) break
                _progress.update { it + (folder to SyncProgress(isRunning = true, open = outdated.size - done)) }
                if (!fetch(folder.deviceId, file)) failed++
            }
        } catch (e: CoreException) {
            Log.i(TAG, "The folder could not be read: ${e.javaClass.simpleName}")
            failed++
        }
        _progress.update { it + (folder to SyncProgress(isRunning = false, open = failed, failed = failed > 0)) }
    }

    private suspend fun outdated(folder: SyncedFolder): List<Wanted> {
        val result = mutableListOf<Wanted>()
        val waiting = ArrayDeque(listOf(folder.folderId to target(folder)))
        // A folder may lead back to itself.
        val seen = mutableSetOf<String>()
        while (waiting.isNotEmpty() && result.size < MAX_FILES && seen.size < MAX_FILES) {
            val (id, place) = waiting.removeFirst()
            if (!seen.add(id)) continue
            for ((entry, name) in withUniqueNames(list(folder.deviceId, id))) {
                val local = File(place, name)
                if (entry.isFolder) waiting += entry.id to local
                else if (isOutdated(entry, local.length(), local.lastModified())) result += Wanted(entry, local)
            }
        }
        return result
    }

    private suspend fun list(deviceId: String, folder: String): List<FileEntry> {
        val all = mutableListOf<FileEntry>()
        while (all.size < MAX_FILES) {
            val page = link.withNode { it.browseFolder(deviceId, folder, all.size.toUInt(), PAGE) }
            all += page.entries
            if (!page.hasMore || page.entries.isEmpty()) break
        }
        return all
    }

    private suspend fun fetch(deviceId: String, file: Wanted): Boolean {
        try {
            val arrived = transfers.fetch(deviceId, file.entry) ?: return false
            file.local.parentFile?.mkdirs()
            Files.move(arrived.toPath(), file.local.toPath(), StandardCopyOption.REPLACE_EXISTING)
            MediaScannerConnection.scanFile(context, arrayOf(arrived.path, file.local.path), null, null)
            return true
        } catch (e: IOException) {
            Log.w(TAG, "A copied file could not be moved", e)
        } catch (e: CoreException) {
            Log.i(TAG, "A file could not be fetched: ${e.javaClass.simpleName}")
        }
        return false
    }

    private class Wanted(val entry: FileEntry, val local: File)

    private fun change(action: (List<SyncedFolder>) -> List<SyncedFolder>) {
        _folders.update(action)
        val saved = JSONArray(
            folders.value.map {
                JSONObject().put(DEVICE, it.deviceId).put(FOLDER, it.folderId).put(NAME, it.name).put(PLACE, it.place)
            }
        )
        preferences.edit { putString(FOLDERS, saved.toString()) }
    }

    private fun load(): List<SyncedFolder> = try {
        val saved = JSONArray(preferences.getString(FOLDERS, null) ?: "[]")
        List(saved.length()) {
            val folder = saved.getJSONObject(it)
            SyncedFolder(
                folder.getString(DEVICE), folder.getString(FOLDER), folder.getString(NAME), folder.optString(PLACE),
            )
        }
    } catch (e: JSONException) {
        Log.e(TAG, "The list of folders is broken", e)
        emptyList()
    }

    private companion object {
        const val TAG = "FolderSync"
        const val FOLDERS = "folders"
        const val DEVICE = "device"
        const val FOLDER = "folder"
        const val NAME = "name"
        const val PLACE = "place"
        const val INTERVAL_MS = 15 * 60_000L
        const val MAX_FILES = 20_000
        val PAGE = 200u
    }
}

/** True if the copy is missing, or older than the file it was made from. */
fun isOutdated(entry: FileEntry, localSize: Long, localModifiedMs: Long): Boolean = when {
    localModifiedMs == 0L -> true
    localSize == entry.size.toLong() && localModifiedMs >= entry.modifiedMs - 2000 -> false
    // The user has changed the copy later: keep it. File systems round times to 2 s.
    else -> entry.modifiedMs > localModifiedMs + 2000
}

/** Two photos in different albums can have the same name, but the copies are in one folder. */
fun withUniqueNames(entries: List<FileEntry>): List<Pair<FileEntry, String>> {
    val counts = entries.groupingBy { safeName(it.name).lowercase() }.eachCount()
    return entries.map { entry ->
        val name = safeName(entry.name)
        if (counts.getValue(name.lowercase()) == 1) return@map entry to name
        val number = Integer.toHexString(entry.id.hashCode())
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        entry to "${name.substring(0, dot)} ($number)${name.substring(dot)}"
    }
}

/** A name from another device must not lead out of its folder. */
fun safeName(name: String): String =
    name.map { if (it in "/\\:*?\"<>|" || it.isISOControl()) '_' else it }.joinToString("")
        .trim().trim('.').take(120).ifEmpty { "_" }
