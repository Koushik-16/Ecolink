package com.example.ecolink.files

import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.util.Log
import androidx.core.content.edit
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.TransferState
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.Part
import com.example.ecolink.link.backgroundScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/** Sends every photo and video the camera takes from now on to one device. */
@Singleton
class NewPhotos @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val transfers: TransferCenter,
) : Feature {
    private val scope = backgroundScope(Dispatchers.IO.limitedParallelism(1), "NewPhotos")
    private val preferences: SharedPreferences = context.getSharedPreferences("new_photos", Context.MODE_PRIVATE)
    private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1)
    private val _target = MutableStateFlow(preferences.getString(TARGET, null))
    private var isWatching = false

    /** The device that gets new photos, or null. */
    val target = _target.asStateFlow()

    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            changes.tryEmit(Unit)
        }
    }

    init {
        @OptIn(FlowPreview::class)
        // The camera app changes an entry several times while it saves.
        scope.launch { changes.debounce(3000).collect { sendNew() } }
    }

    override fun onStart(node: Node) = watch()

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.PeerRemoved -> if (event.deviceId == target.value) setTarget(null)
            else -> Unit
        }
    }

    override fun onConnected(deviceId: String) {
        if (deviceId == target.value) changes.tryEmit(Unit)
    }

    /** Photos taken before this call are not sent. */
    fun setTarget(deviceId: String?) {
        scope.launch {
            preferences.edit {
                putString(TARGET, deviceId)
                putString(VERSION, MediaStore.getVersion(context))
                putLong(GENERATION, MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL_PRIMARY))
                remove(SENT)
            }
            _target.value = deviceId
            watch()
        }
    }

    private fun watch() {
        if (isWatching || target.value == null) return
        isWatching = true
        context.contentResolver.registerContentObserver(COLLECTION, true, observer)
        changes.tryEmit(Unit)
    }

    private suspend fun sendNew() {
        val device = target.value ?: return
        if (!link.isOn(Part.Files)) return // Continues when the user turns it on again.
        val version = MediaStore.getVersion(context)
        if (version != preferences.getString(VERSION, null)) return setTarget(device) // Android rebuilt its index.
        val sent = preferences.getStringSet(SENT, null).orEmpty().toMutableSet()
        for (photo in newPhotos(preferences.getLong(GENERATION, 0))) {
            if (photo.lastPathSegment in sent) continue
            if (link.state.value.devices.none { it.peer.deviceId == device && it.isConnected }) return
            val result = transfers.sendAndWait(device, photo)
            // Stopped by the connection: the next connection continues here.
            val isGone = link.state.value.devices.none { it.peer.deviceId == device && it.isConnected }
            if (result == TransferState.FAILED && isGone || target.value != device) return
            // Cancelled or unreadable ones are not tried again.
            sent += checkNotNull(photo.lastPathSegment)
            preferences.edit { putStringSet(SENT, sent.toSet()) }
        }
    }

    /** Oldest first. A long video gets its place when recording starts, so ids are remembered too. */
    private fun newPhotos(since: Long): List<Uri> {
        val where = "${FileColumns.GENERATION_ADDED} > ? AND ${FileColumns.RELATIVE_PATH} LIKE ? AND " +
            "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"
        val values = arrayOf("$since", "${Environment.DIRECTORY_DCIM}/%")
        return try {
            context.contentResolver.query(
                COLLECTION, arrayOf(FileColumns._ID), where, values, FileColumns.GENERATION_ADDED,
            )?.use { rows ->
                buildList { while (rows.moveToNext()) add(ContentUris.withAppendedId(COLLECTION, rows.getLong(0))) }
            }.orEmpty()
        } catch (e: SecurityException) {
            Log.w("NewPhotos", "Not allowed to see photos", e)
            emptyList()
        }
    }

    private companion object {
        val COLLECTION: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        const val TARGET = "target"
        const val VERSION = "version"
        const val GENERATION = "generation"
        const val SENT = "sent"
    }
}
