package com.example.ecolink.ui.device

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import com.example.ecolink.Settings
import com.example.ecolink.apps.AppCenter
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.core.AppInfo
import com.example.ecolink.core.CommandInfo
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.PointerInput
import com.example.ecolink.core.StreamKind
import com.example.ecolink.files.FolderSync
import com.example.ecolink.files.NewPhotos
import com.example.ecolink.files.Speed
import com.example.ecolink.files.SyncedFolder
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.files.progress
import com.example.ecolink.files.text
import com.example.ecolink.files.total
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.link.Part
import com.example.ecolink.link.SoundSettings
import com.example.ecolink.link.WakeProgress
import com.example.ecolink.notifications.Player
import com.example.ecolink.remote.DeviceAlerts
import com.example.ecolink.remote.PcRemote
import com.example.ecolink.streams.HeadphoneSwitch
import com.example.ecolink.streams.StreamCenter
import com.example.ecolink.streams.StreamKey
import com.example.ecolink.streams.StreamState
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.Hint
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.SectionTitle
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
    private val calls: CallCenter,
    private val apps: AppCenter,
    private val sound: SoundSettings,
    private val sync: FolderSync,
    private val remote: PcRemote,
    private val alerts: DeviceAlerts,
    private val settings: Settings,
    val headphones: HeadphoneSwitch,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(id: String): DeviceViewModel
    }

    val device = link.shown.map { state -> state.devices.find { it.peer.deviceId == id } }
    val nowPlaying = player.others.map { it[id] }

    /** Apps of the device; empty until they have arrived. */
    val remoteApps = apps.others.map { it[id].orEmpty() }

    val syncedFolders = combine(sync.folders, sync.progress) { folders, progress ->
        folders.filter { it.deviceId == id }.map { it to progress[it] }
    }

    /** What can be started on this PC. */
    val commands = remote.commands.map { it[id].orEmpty() }

    fun run(command: CommandInfo) {
        newMessages.trySend(if (remote.run(id, command.id)) R.string.commands_sent else R.string.device_away)
    }

    fun sendInput(input: PointerInput) {
        remote.send(id, input)
    }

    fun ping() {
        newMessages.trySend(if (alerts.ping(id)) R.string.control_pinged else R.string.device_away)
    }

    fun askForPhoto() {
        newMessages.trySend(if (alerts.askForPhoto(id)) R.string.control_asked else R.string.device_away)
    }

    fun loadApps() = apps.load(id)

    /** The question about the screen follows the app, so that it is visible above it. */
    fun mirror(app: AppInfo) {
        apps.open(id, app.id)
        streams.watch(id, StreamKind.SCREEN)
    }

    fun watch(kind: StreamKind) = streams.watch(id, kind)

    fun setSound(setting: String, value: String) {
        sound.change(id, setting, value)
    }

    fun syncNow() = sync.syncNow(id)
    fun stopSync(folder: SyncedFolder) = sync.remove(folder)

    /** Calls a device that is not connected, also over Bluetooth if it sleeps. */
    fun call() {
        viewModelScope.launch {
            val progress = try {
                link.wake(id)
            } catch (_: CoreException) {
                return@launch
            }
            newMessages.trySend(
                when (progress) {
                    WakeProgress.Connected -> R.string.help_connected
                    WakeProgress.Calling -> R.string.control_calling
                    WakeProgress.BluetoothUnavailable -> R.string.control_no_bluetooth
                }
            )
        }
    }

    fun turnOn(parts: Set<Part>) = settings.update { it.copy(off = it.off - parts) }

    fun ring() {
        viewModelScope.launch {
            val progress = try {
                link.wake(id)
            } catch (_: CoreException) {
                return@launch
            }
            newMessages.trySend(
                when (progress) {
                    WakeProgress.Connected -> R.string.control_ringing
                    WakeProgress.Calling -> R.string.control_calling
                    WakeProgress.BluetoothUnavailable -> R.string.control_no_bluetooth
                }
            )
        }
    }

    /** The controls that work now. */
    val controls = combine(
        device, streams.running, streams.prepared, photos.target,
    ) { device, running, _, photoTarget ->
        if (device == null) return@combine emptyList()
        controlsFor(device, link.abilities().toSet()).map { control ->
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
    val progress = transfers.transfers.map { all -> all.filter { it.deviceId == id }.progress() }

    /** How fast these files move. */
    val speed = combine(transfers.transfers, transfers.speeds) { all, speeds ->
        speeds.total(all.filter { it.deviceId == id })
    }

    private val newMessages = Channel<Int>(Channel.CONFLATED)

    /** String resources for short messages. */
    val messages = newMessages.receiveAsFlow()

    private val Control.key: StreamKey?
        get() = stream?.let { (kind, incoming) -> StreamKey(id, kind, incoming) }

    /** The phone shows its user where to allow calls. */
    fun askForCalls() {
        calls.askToAllow(id)
        newMessages.trySend(R.string.control_calls_asked)
    }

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

    fun choosePlayer(playerId: String) = player.control(id, "select", 0, playerId)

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

    fun shareSound() = streams.share(id, StreamKind.SYSTEM_AUDIO)

    fun setPaused(paused: Boolean) {
        viewModelScope.launch {
            try {
                link.setPaused(id, paused)
            } catch (_: CoreException) {
                // The link has stopped; the choice is saved for its next start.
            }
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
    val onMessages: (String) -> Unit,
    val onApps: (String) -> Unit,
    val onRemote: (String) -> Unit,
    val onTransfers: () -> Unit,
)

/** The list of controls for one device, used in its menu and on its page; in two columns if it [isWide]. */
@Composable
fun DeviceControls(device: LinkedDevice, model: DeviceViewModel, pages: DevicePages, isWide: Boolean = false) {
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
    val speed by model.speed.collectAsStateWithLifecycle(null)
    val apps by model.remoteApps.collectAsStateWithLifecycle(emptyList())
    val folders by model.syncedFolders.collectAsStateWithLifecycle(emptyList())
    val commands by model.commands.collectAsStateWithLifecycle(emptyList())
    val hasApps = "apps" in device.features
    LaunchedEffect(hasApps) { if (hasApps) model.loadApps() }
    val id = device.peer.deviceId
    val onClick: (ControlState) -> Unit = { state ->
        when (state.control) {
            Control.MirrorScreen -> model.watch(StreamKind.SCREEN)
            Control.WatchCamera -> model.watch(StreamKind.CAMERA)
            Control.Apps -> pages.onApps(id)
            Control.Messages -> pages.onMessages(id)
            Control.Calls -> if ("calls" in device.features) pages.onCalls(id) else model.askForCalls()
            Control.Ring -> model.ring()
            Control.Ping -> model.ping()
            Control.TakePhoto -> model.askForPhoto()
            Control.Remote -> pages.onRemote(id)
            Control.SendPhotos -> pickPhotos.launch(PickVisualMediaRequest())
            Control.SendFiles -> pickFiles.launch(arrayOf("*/*"))
            Control.SendFolder -> pickFolder.launch(null)
            Control.SendClipboard -> model.sendClipboard()
            Control.Browse -> pages.onBrowse(id)
            Control.NewPhotos -> if (state.isOn) model.sendNewPhotos(false) else allowPhotos()
            else -> model.toggle(state)
        }
    }
    val first: @Composable () -> Unit = {
        ControlTiles(controls.filter { it.control.group == ControlGroup.Use }, onClick)
        if (apps.isNotEmpty()) AppStrip(apps, model::mirror) { pages.onApps(id) }
        device.status?.let { SoundPanel(it, device.features, model::setSound) }
        HeadphonesPanel(device, model.headphones) { model.shareSound() }
        nowPlaying?.let { Group(Modifier.padding(top = 16.dp)) { PlayerPanel(it, model::play, model::choosePlayer) } }
        if ("commands" in device.features) CommandsPanel(commands, model::run)
    }
    val second: @Composable () -> Unit = {
        if (progress.first > 0) {
            Group(Modifier.padding(top = 16.dp)) {
                Progress(progress.first, progress.second, speed, pages.onTransfers)
            }
        }
        if (folders.isNotEmpty() || "browse" in device.features) {
            SyncedFolders(folders, model::syncNow, model::stopSync) { pages.onBrowse(id) }
        }
        ControlGroups(controls.filter { it.control.group != ControlGroup.Use }, model::change, onClick)
    }
    Column(Modifier.fillMaxWidth()) {
        if (!device.isConnected) Hint(if (device.isPaused) R.string.control_paused else R.string.control_offline)
        Columns(isWide, first, second)
    }
}

/** Both parts next to each other, or one after the other. */
@Composable
internal fun Columns(isWide: Boolean, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    if (isWide) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f)) { first() }
            Column(Modifier.weight(1f)) { second() }
        }
    } else {
        first()
        second()
    }
}

/** One card for each kind of control. */
@Composable
internal fun ControlGroups(
    controls: List<ControlState>,
    onChange: (StreamKey, StreamState) -> Unit,
    onClick: (ControlState) -> Unit,
) {
    for ((group, members) in controls.groupBy { it.control.group }) {
        SectionTitle(group.title)
        Group {
            for (state in members) ControlRow(state, state.control.explanation, onChange) { onClick(state) }
        }
    }
}

@Composable
internal fun Progress(count: Int, part: Float, speed: Speed?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp)) {
        Text(pluralStringResource(R.plurals.control_transfers, count, count))
        Text(
            speed?.text(LocalContext.current).orEmpty(), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary, maxLines = 1,
        )
        LinearProgressIndicator({ part }, Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

@get:StringRes
internal val ControlGroup.title: Int
    get() = when (this) {
        ControlGroup.Use -> R.string.control_group_use
        ControlGroup.Share -> R.string.control_group_share
        ControlGroup.Live -> R.string.control_group_live
        ControlGroup.Sound -> R.string.control_group_sound
    }

@get:StringRes
internal val Control.title: Int
    get() = when (this) {
        Control.MirrorScreen -> R.string.control_mirror
        Control.Apps -> R.string.control_apps
        Control.Messages -> R.string.control_messages
        Control.WatchCamera -> R.string.control_watch_camera
        Control.Ring -> R.string.control_ring
        Control.Ping -> R.string.control_ping
        Control.TakePhoto -> R.string.control_take_photo
        Control.Remote -> R.string.control_remote
        Control.SendPhotos -> R.string.control_send_photos
        Control.NewPhotos -> R.string.control_new_photos
        Control.SendFiles -> R.string.device_send_files
        Control.SendFolder -> R.string.device_send_folder
        Control.SendClipboard -> R.string.device_send_clipboard
        Control.Browse -> R.string.devices_files
        Control.Calls -> R.string.device_calls
        Control.ShareScreen -> R.string.control_share_screen
        Control.ShareCamera -> R.string.control_share_camera
        Control.ShareSound -> R.string.control_share_sound
        Control.ShareMicrophone -> R.string.control_share_microphone
        Control.PlaySound -> R.string.control_play_sound
        Control.Listen -> R.string.control_listen
    }

@get:DrawableRes
internal val Control.icon: Int
    get() = when (this) {
        Control.MirrorScreen -> R.drawable.ic_mirror
        Control.Apps -> R.drawable.ic_apps
        Control.Messages -> R.drawable.ic_chat
        Control.Ring -> R.drawable.ic_bell
        Control.Ping -> R.drawable.ic_send
        Control.TakePhoto -> R.drawable.ic_photo
        Control.Remote -> R.drawable.ic_mouse
        Control.SendPhotos, Control.NewPhotos -> R.drawable.ic_photo
        Control.SendFiles -> R.drawable.ic_file
        Control.SendFolder, Control.Browse -> R.drawable.ic_folder
        Control.SendClipboard -> R.drawable.ic_clipboard
        Control.Calls -> R.drawable.ic_call
        Control.ShareScreen -> R.drawable.ic_pc
        Control.ShareCamera, Control.WatchCamera -> R.drawable.ic_camera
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
        Control.ShareMicrophone -> R.string.control_share_microphone_text
        else -> null
    }

@Composable
private fun ControlRow(
    state: ControlState,
    @StringRes text: Int?,
    onChange: (StreamKey, StreamState) -> Unit,
    onClick: () -> Unit,
) {
    val (control, isOn, key, stream) = state
    val isSwitch = key != null || control == Control.NewPhotos
    val isVideo = key?.kind == StreamKind.SCREEN || key?.kind == StreamKind.CAMERA
    var open by rememberSaveable { mutableStateOf(false) }
    Item(
        stringResource(control.title),
        text = text?.let { stringResource(it) },
        leading = {
            val colors = MaterialTheme.colorScheme
            IconBadge(
                control.icon,
                container = if (isOn) colors.tertiary else colors.secondaryContainer,
                content = if (isOn) colors.onTertiary else colors.onSecondaryContainer,
            )
        },
        trailing = {
            if (isSwitch) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isVideo) {
                        IconButton(onClick = { open = !open }) {
                            Icon(painterResource(R.drawable.ic_controls), stringResource(R.string.control_options))
                        }
                    }
                    Switch(checked = isOn, onCheckedChange = null)
                }
            } else {
                Icon(
                    painterResource(R.drawable.ic_forward), contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                )
            }
        },
        modifier = if (isSwitch) Modifier.toggleable(isOn, role = Role.Switch) { onClick() } else Modifier,
        onClick = if (isSwitch) null else onClick,
    )
    // Pictures can be set up before they start; sound only has something to set while it runs.
    if (key != null && stream != null && (isVideo && open || !isVideo && isOn)) {
        StreamOptionsPanel(key, stream, isOn) { onChange(key, it) }
    }
}
