package com.example.ecolink.ui.device

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.StreamKind
import com.example.ecolink.files.NewPhotos
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.files.isFinished
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.notifications.Player
import com.example.ecolink.streams.StreamCenter
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.streams.StreamState
import com.example.ecolink.ui.Hint
import com.example.ecolink.ui.setup.rememberPermissionRequest
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** One line of the controls menu. */
data class ControlState(val control: Control, val isOn: Boolean, val key: StreamKey?, val stream: StreamState?)

@HiltViewModel(assistedFactory = DeviceViewModel.Factory::class)
class DeviceViewModel @AssistedInject constructor(
    @Assisted private val id: String,
    private val link: LinkManager,
    private val transfers: TransferCenter,
    private val clipboard: ClipboardSync,
    private val player: Player,
    private val streams: StreamCenter,
    private val photos: NewPhotos,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(id: String): DeviceViewModel
    }

    val device = link.state.map { state -> state.devices.find { it.peer.deviceId == id } }
    val nowPlaying = player.others.map { it[id] }

    /** The controls that work now. */
    val controls = combine(
        device, streams.running, streams.prepared, photos.target,
    ) { device, running, _, photoTarget ->
        if (device == null) return@combine emptyList()
        controlsFor(device, link.abilities().toSet(), link.ownKind).map { control ->
            val key = control.key
            ControlState(
                control,
                isOn = if (control == Control.NewPhotos) photoTarget == id else key != null && key in running,
                key = key,
                stream = key?.let { running[it] ?: streams.initial(it) },
            )
        }
    }

    /** Files on their way to or from the device: how many, and how much of them has arrived. */
    val progress = transfers.transfers.map { all ->
        val open = all.filter { it.deviceId == id && !it.state.isFinished }
        val size = open.sumOf { it.size.toDouble() }
        open.size to if (size > 0) (open.sumOf { it.transferred.toDouble() } / size).toFloat() else 0f
    }

    private val newMessages = Channel<Int>(Channel.CONFLATED)

    /** String resources for short messages. */
    val messages = newMessages.receiveAsFlow()

    private val Control.key: StreamKey?
        get() = stream?.let { (kind, incoming) -> StreamKey(id, kind, incoming) }

    fun sendNewPhotos(on: Boolean) = photos.setTarget(if (on) id else null)

    fun change(key: StreamKey, state: StreamState) = streams.change(key, state)

    /** Starts a live stream, or stops it if it is running. */
    fun toggle(control: ControlState) {
        val key = control.key ?: return
        when {
            control.isOn -> streams.stop(key)
            key.incoming -> {
                streams.listenTo(id, key.kind)
                // The other device may have to be unlocked first.
                newMessages.trySend(R.string.control_asked)
            }
            else -> streams.share(id, key.kind)
        }
    }

    fun play(action: String, positionMs: Long) = player.control(id, action, positionMs)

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
class DevicePages(
    val onBrowse: (String) -> Unit,
    val onCalls: (String) -> Unit,
    val onTransfers: () -> Unit,
)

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
    val pickPhotos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(), model::sendFiles,
    )
    val allowPhotos = rememberPermissionRequest(
        Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
    ) { granted -> if (granted) model.sendNewPhotos(true) }
    val progress by model.progress.collectAsStateWithLifecycle(0 to 0f)
    Column {
        nowPlaying?.let { PlayerPanel(it, model::play) }
        if (progress.first > 0) Progress(progress.first, progress.second, pages.onTransfers)
        for ((group, members) in controls.groupBy { it.control.group }) {
            Text(
                stringResource(group.title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp),
            )
            for (state in members) {
                ControlRow(state, onChange = model::change) {
                    when (state.control) {
                        Control.SendPhotos -> pickPhotos.launch(PickVisualMediaRequest())
                        Control.SendFiles -> pickFiles.launch(arrayOf("*/*"))
                        Control.SendFolder -> pickFolder.launch(null)
                        Control.SendClipboard -> model.sendClipboard()
                        Control.Browse -> pages.onBrowse(device.peer.deviceId)
                        Control.Calls -> pages.onCalls(device.peer.deviceId)
                        Control.NewPhotos -> if (state.isOn) model.sendNewPhotos(false) else allowPhotos()
                        else -> model.toggle(state)
                    }
                }
            }
        }
        if (!device.isConnected) Hint(R.string.control_offline)
    }
}

@Composable
private fun Progress(count: Int, part: Float, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp)) {
        Text(pluralStringResource(R.plurals.control_transfers, count, count))
        LinearProgressIndicator({ part }, Modifier.fillMaxWidth().padding(top = 8.dp))
    }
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
        Control.SendPhotos -> R.string.control_send_photos
        Control.NewPhotos -> R.string.control_new_photos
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

@get:DrawableRes
private val Control.icon: Int
    get() = when (this) {
        Control.SendPhotos, Control.NewPhotos -> R.drawable.ic_photo
        Control.SendFiles -> R.drawable.ic_file
        Control.SendFolder, Control.Browse -> R.drawable.ic_folder
        Control.SendClipboard -> R.drawable.ic_clipboard
        Control.Calls -> R.drawable.ic_call
        Control.ShareScreen -> R.drawable.ic_pc
        Control.ShareCamera -> R.drawable.ic_camera
        Control.ShareSound -> R.drawable.ic_volume
        Control.ShareMicrophone, Control.Listen -> R.drawable.ic_mic
        Control.PlaySound -> R.drawable.ic_headphones
    }

/** Says what happens, where the title alone does not. */
@get:StringRes
private val Control.explanation: Int?
    get() = when (this) {
        Control.NewPhotos -> R.string.control_new_photos_text
        Control.ShareScreen -> R.string.control_share_screen_text
        Control.ShareCamera -> R.string.control_share_camera_text
        Control.PlaySound -> R.string.control_play_sound_text
        else -> null
    }

@Composable
private fun ControlRow(
    state: ControlState,
    onChange: (StreamKey, StreamState) -> Unit,
    onClick: () -> Unit,
) {
    val (control, isOn, key, stream) = state
    val isSwitch = key != null || control == Control.NewPhotos
    val isVideo = key?.kind == StreamKind.SCREEN || key?.kind == StreamKind.CAMERA
    var open by rememberSaveable { mutableStateOf(false) }
    val action = Modifier.let {
        if (isSwitch) it.toggleable(isOn, role = Role.Switch) { onClick() } else it.clickable(onClick = onClick)
    }
    ListItem(
        leadingContent = { Icon(painterResource(control.icon), contentDescription = null) },
        headlineContent = { Text(stringResource(control.title)) },
        supportingContent = control.explanation?.let { { Text(stringResource(it)) } },
        trailingContent = if (!isSwitch) null else {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isVideo) {
                        IconButton(onClick = { open = !open }) {
                            Icon(painterResource(R.drawable.ic_controls), stringResource(R.string.control_options))
                        }
                    }
                    Switch(checked = isOn, onCheckedChange = null)
                }
            }
        },
        // The menu and the page have different backgrounds.
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = action,
    )
    // Pictures can be set up before they start; sound only has something to set while it runs.
    if (key != null && stream != null && (isVideo && open || !isVideo && isOn)) {
        StreamOptionsPanel(key, stream, isOn) { onChange(key, it) }
    }
}
