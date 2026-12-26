package com.example.ecolink.ui.device

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.NowPlayingInfo
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.notifications.Player
import com.example.ecolink.streams.StreamCenter
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.ui.Hint
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = DeviceViewModel.Factory::class)
class DeviceViewModel @AssistedInject constructor(
    @Assisted private val id: String,
    private val link: LinkManager,
    private val transfers: TransferCenter,
    private val clipboard: ClipboardSync,
    private val player: Player,
    private val streams: StreamCenter,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(id: String): DeviceViewModel
    }

    val device = link.state.map { state -> state.devices.find { it.peer.deviceId == id } }
    val nowPlaying = player.others.map { it[id] }

    /** The controls that work now, each with whether it is running. */
    val controls = combine(device, streams.running) { device, running ->
        if (device == null) return@combine emptyList()
        controlsFor(device, link.abilities().toSet(), link.ownKind).map { control ->
            control to (control.key in running)
        }
    }

    private val newMessages = Channel<Int>(Channel.CONFLATED)

    /** String resources for short messages. */
    val messages = newMessages.receiveAsFlow()

    private val Control.key: StreamKey?
        get() = stream?.let { (kind, incoming) -> StreamKey(id, kind, incoming) }

    /** Starts a live stream, or stops it if it is [running]. */
    fun toggle(control: Control, running: Boolean) {
        val key = control.key ?: return
        when {
            running -> streams.stop(key)
            key.incoming -> {
                streams.listenTo(id, key.kind)
                // The other device may have to be unlocked first.
                newMessages.trySend(R.string.control_asked)
            }
            else -> streams.share(id, key.kind)
        }
    }

    fun play(action: String) = player.control(id, action)

    fun sendFiles(files: List<Uri>) {
        if (files.isEmpty()) return
        transfers.send(id, files)
        newMessages.trySend(R.string.device_files_queued)
    }

    fun sendFolder(tree: Uri?) {
        if (tree == null) return
        transfers.sendFolder(id, tree)
        newMessages.trySend(R.string.device_files_queued)
    }

    fun sendClipboard() {
        viewModelScope.launch {
            val item = clipboard.read()
            newMessages.trySend(
                when {
                    item == null -> R.string.clipboard_empty
                    clipboard.send(item, id) > 0 -> R.string.clipboard_sent
                    else -> R.string.clipboard_nobody
                }
            )
        }
    }

    fun unpair() {
        viewModelScope.launch {
            try {
                link.unpair(id)
            } catch (_: CoreException.Stopped) {
                // The device stays, so the user can try again.
            }
        }
    }
}

@Composable
fun deviceViewModel(id: String): DeviceViewModel =
    hiltViewModel<DeviceViewModel, DeviceViewModel.Factory>(key = id) { it.create(id) }

/** Pages about one device. */
class DevicePages(val onBrowse: (String) -> Unit, val onCalls: (String) -> Unit)

/** The list of controls for one device, used in its menu and on its page. */
@Composable
fun DeviceControls(device: LinkedDevice, model: DeviceViewModel, pages: DevicePages) {
    val controls by model.controls.collectAsStateWithLifecycle(emptyList())
    val nowPlaying by model.nowPlaying.collectAsStateWithLifecycle(null)
    val pickFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(), model::sendFiles,
    )
    val pickFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(), model::sendFolder,
    )
    Column {
        nowPlaying?.let { NowPlaying(it, model::play) }
        for ((group, members) in controls.groupBy { (control) -> control.group }) {
            Text(
                stringResource(group.title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp),
            )
            for ((control, running) in members) {
                ControlRow(control, running) {
                    when (control) {
                        Control.SendFiles -> pickFiles.launch(arrayOf("*/*"))
                        Control.SendFolder -> pickFolder.launch(null)
                        Control.SendClipboard -> model.sendClipboard()
                        Control.Browse -> pages.onBrowse(device.peer.deviceId)
                        Control.Calls -> pages.onCalls(device.peer.deviceId)
                        else -> model.toggle(control, running)
                    }
                }
            }
        }
        if (!device.isConnected) Hint(R.string.control_offline)
    }
}

@Composable
private fun NowPlaying(info: NowPlayingInfo, onAction: (String) -> Unit) {
    ListItem(
        // The menu and the page have different backgrounds.
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        overlineContent = { Text(info.appName) },
        headlineContent = { Text(info.title) },
        supportingContent = {
            Column {
                if (info.artist.isNotEmpty()) Text(info.artist)
                Row {
                    TextButton(onClick = { onAction("previous") }) {
                        Text(stringResource(R.string.player_previous))
                    }
                    TextButton(onClick = { onAction(if (info.playing) "pause" else "play") }) {
                        Text(stringResource(if (info.playing) R.string.player_pause else R.string.player_play))
                    }
                    TextButton(onClick = { onAction("next") }) { Text(stringResource(R.string.player_next)) }
                }
            }
        },
    )
    HorizontalDivider()
}

@get:StringRes
private val ControlGroup.title: Int
    get() = when (this) {
        ControlGroup.Share -> R.string.control_group_share
        ControlGroup.Live -> R.string.control_group_live
        ControlGroup.Sound -> R.string.control_group_sound
    }

@get:StringRes
private val Control.title: Int
    get() = when (this) {
        Control.SendFiles -> R.string.device_send_files
        Control.SendFolder -> R.string.device_send_folder
        Control.SendClipboard -> R.string.device_send_clipboard
        Control.Browse -> R.string.device_browse
        Control.Calls -> R.string.device_calls
        Control.ShareScreen -> R.string.control_share_screen
        Control.ShareCamera -> R.string.control_share_camera
        Control.ShareSound -> R.string.control_share_sound
        Control.ShareMicrophone -> R.string.control_share_microphone
        Control.PlaySound -> R.string.control_play_sound
        Control.Listen -> R.string.control_listen
    }

@Composable
private fun ControlRow(control: Control, running: Boolean, onClick: () -> Unit) {
    ListItem(
        // The menu and the page have different backgrounds.
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(stringResource(control.title)) },
        trailingContent = if (!running) null else {
            { Text(stringResource(R.string.link_stop), color = MaterialTheme.colorScheme.error) }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
