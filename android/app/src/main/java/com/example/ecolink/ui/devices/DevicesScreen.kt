package com.example.ecolink.ui.devices

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.calls.CallActivity
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.core.StreamKind
import com.example.ecolink.files.Speed
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.files.progress
import com.example.ecolink.files.total
import com.example.ecolink.link.Background
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkState
import com.example.ecolink.link.LinkStatus
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.link.Problem
import com.example.ecolink.link.ProblemFinder
import com.example.ecolink.link.WakeProgress
import com.example.ecolink.streams.StreamCenter
import com.example.ecolink.ui.Dot
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.Page
import com.example.ecolink.ui.device.DeviceControls
import com.example.ecolink.ui.device.DevicePages
import com.example.ecolink.ui.device.Progress
import com.example.ecolink.ui.device.deviceViewModel
import com.example.ecolink.ui.icon
import com.example.ecolink.ui.isNarrow
import com.example.ecolink.ui.isShort
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.ui.textScale
import com.example.ecolink.ui.textWidth
import com.example.ecolink.ui.theme.BrandGradient
import com.example.ecolink.wake.WakeRadio
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** A short message about one device. */
data class DeviceMessage(@param:StringRes val text: Int, val deviceName: String)

@HiltViewModel
class DevicesViewModel @Inject constructor(
    private val link: LinkManager,
    private val transfers: TransferCenter,
    private val streams: StreamCenter,
    private val calls: CallCenter,
    val background: Background,
    val problems: ProblemFinder,
) : ViewModel() {
    val state = link.shown
    val ownKind get() = link.ownKind
    val progress = transfers.transfers.map { it.progress() }
    val speed = combine(transfers.transfers, transfers.speeds) { all, speeds -> speeds.total(all) }
    internal val traffic = combine(transfers.transfers, streams.running, streams.pictures) { files, running, pictures ->
        trafficOf(files, running.keys + pictures.keys)
    }.distinctUntilChanged()

    fun canCall(state: LinkState) =
        calls.hasPhone || state.devices.any { it.isConnected && "calls" in it.features }

    fun checkProblems() {
        viewModelScope.launch(Dispatchers.IO) { problems.check() }
    }

    fun permissionsChanged() {
        link.listenForCalls()
        calls.permissionsChanged()
    }

    fun connect(id: String) {
        viewModelScope.launch {
            try {
                link.setPaused(id, false)
            } catch (_: CoreException) {
                // The link has stopped; the choice is saved for its next start.
            }
        }
    }

    fun mirror(id: String) = streams.watch(id, StreamKind.SCREEN)

    /** Returns false if the phone does not allow calls yet; it then asks its user. */
    fun mayCall(device: LinkedDevice): Boolean {
        if ("calls" in device.features) return true
        calls.askToAllow(device.peer.deviceId)
        newMessages.trySend(DeviceMessage(R.string.devices_calls_asked, device.label))
        return false
    }

    // Kept until the list is visible again after pairing.
    private val newMessages = Channel<DeviceMessage>(Channel.CONFLATED)
    val messages = newMessages.receiveAsFlow()

    init {
        viewModelScope.launch {
            link.paired.collect { newMessages.send(DeviceMessage(R.string.devices_paired, it.name)) }
        }
    }

    private fun labelOf(peer: PeerRecord) =
        state.value.devices.find { it.peer.deviceId == peer.deviceId }?.label ?: peer.name

    fun sendFiles(peer: PeerRecord, files: List<Uri>) {
        if (files.isEmpty()) return
        transfers.send(peer.deviceId, files)
        newMessages.trySend(DeviceMessage(R.string.devices_sending, labelOf(peer)))
    }

    fun wake(peer: PeerRecord) {
        viewModelScope.launch {
            val text = try {
                val progress = link.wake(peer.deviceId)
                when {
                    progress == WakeProgress.Connected -> R.string.devices_wake_connected
                    // A PC is woken over the network, so Bluetooth does not matter.
                    peer.kind == DeviceKind.PC -> R.string.devices_wake_calling_pc
                    progress == WakeProgress.Calling -> R.string.devices_wake_calling
                    else -> R.string.devices_wake_bluetooth
                }
            } catch (_: CoreException) {
                return@launch // Unpaired or stopped at this moment; the list shows it.
            }
            newMessages.send(DeviceMessage(text, labelOf(peer)))
        }
    }
}

@Composable
fun DevicesScreen(
    onScan: () -> Unit,
    onShowCode: () -> Unit,
    onOpen: (Page) -> Unit,
    onDevice: (String) -> Unit,
    pages: DevicePages,
    model: DevicesViewModel = hiltViewModel(),
) {
    val state by model.state.collectAsStateWithLifecycle()
    val messages = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(model) {
        model.messages.collect {
            messages.showSnackbar(resources.getString(it.text, it.deviceName))
        }
    }
    val progress by model.progress.collectAsStateWithLifecycle(0 to 0f)
    val speed by model.speed.collectAsStateWithLifecycle(null)
    val traffic by model.traffic.collectAsStateWithLifecycle(emptyMap())
    val problems by model.problems.problems.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        // The user may come back from the page that solves one.
        model.checkProblems()
        onPauseOrDispose {}
    }
    val context = LocalContext.current
    // New versions may need more of what the user has already allowed. Android grants that without a question.
    val askMore = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        model.permissionsChanged()
    }
    LaunchedEffect(Unit) {
        val missing = BELONG_TOGETHER.filter { all -> all.any(context::isGranted) }.flatten()
            .filterNot(context::isGranted)
        if (missing.isNotEmpty()) askMore.launch(missing.toTypedArray())
    }
    var controlled by rememberSaveable { mutableStateOf<String?>(null) }
    var sendingTo by rememberSaveable { mutableStateOf<String?>(null) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        state.devices.find { it.peer.deviceId == sendingTo }?.let { model.sendFiles(it.peer, files) }
    }
    val actions = DeviceActions(
        onOpen = onDevice,
        onControls = { controlled = it },
        onSend = {
            sendingTo = it
            pickFiles.launch(arrayOf("*/*"))
        },
        onBrowse = pages.onBrowse,
        onCalls = { id ->
            val device = state.devices.find { it.peer.deviceId == id }
            if (device != null && model.mayCall(device)) pages.onCalls(id)
        },
        onWake = model::wake,
        onMirror = model::mirror,
        onConnect = model::connect,
    )
    DevicesContent(
        state, model.ownKind, messages, onScan, onShowCode, onOpen, actions,
        problems, onHide = model.problems::hide, onFix = rememberFix { model.background.ask(context) },
        progress = progress, speed = speed,
        traffic = traffic,
        onPhone = { context.startActivity(CallActivity.dialer(context)) }.takeIf { model.canCall(state) },
    )
    val device = state.devices.find { it.peer.deviceId == controlled }
    if (device != null) {
        ControlsMenu(device, pages, messages, onDismiss = { controlled = null })
    }
}

/** What can be done with one device now. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ControlsMenu(
    device: LinkedDevice,
    pages: DevicePages,
    messages: SnackbarHostState,
    onDismiss: () -> Unit,
) {
    val model = deviceViewModel(device.peer.deviceId)
    val resources = LocalResources.current
    LaunchedEffect(model) {
        model.messages.collect {
            // The menu would cover the message.
            onDismiss()
            messages.showSnackbar(resources.getString(it))
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                device.label,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            DeviceControls(
                device, model,
                DevicePages(
                    onBrowse = {
                        onDismiss()
                        pages.onBrowse(it)
                    },
                    onCalls = {
                        onDismiss()
                        pages.onCalls(it)
                    },
                    onMessages = {
                        onDismiss()
                        pages.onMessages(it)
                    },
                    onApps = {
                        onDismiss()
                        pages.onApps(it)
                    },
                    onRemote = {
                        onDismiss()
                        pages.onRemote(it)
                    },
                    onTransfers = {
                        onDismiss()
                        pages.onTransfers()
                    },
                ),
            )
            }
        }
    }
}

/** What the buttons on a device card do. */
class DeviceActions(
    val onOpen: (String) -> Unit = {},
    val onControls: (String) -> Unit = {},
    val onSend: (String) -> Unit = {},
    val onBrowse: (String) -> Unit = {},
    val onCalls: (String) -> Unit = {},
    val onWake: (PeerRecord) -> Unit = {},
    val onMirror: (String) -> Unit = {},
    val onConnect: (String) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DevicesContent(
    state: LinkState,
    ownKind: DeviceKind,
    messages: SnackbarHostState,
    onScan: () -> Unit,
    onShowCode: () -> Unit,
    onOpen: (Page) -> Unit,
    actions: DeviceActions,
    problems: List<Problem> = emptyList(),
    onHide: (Problem) -> Unit = {},
    onFix: (Problem) -> Unit = {},
    progress: Pair<Int, Float> = 0 to 0f,
    speed: Speed? = null,
    traffic: Map<String, Traffic> = emptyMap(),
    /** Opens the phone app, if this device or a connected one can call. */
    onPhone: (() -> Unit)? = null,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_link), contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp),
                        )
                        Text(
                            stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall,
                            maxLines = 1, softWrap = false,
                        )
                    }
                },
                actions = {
                    onPhone?.let {
                        IconButton(onClick = it) {
                            Icon(painterResource(R.drawable.ic_call), stringResource(R.string.calls_title))
                        }
                    }
                    // What does not fit next to the name goes into a menu.
                    val room = textWidth
                    val direct = when {
                        room >= 440.dp -> Page.entries.size
                        room >= 340.dp -> 1
                        else -> 0
                    }
                    for (page in Page.entries.take(direct)) {
                        IconButton(onClick = { onOpen(page) }) {
                            Icon(painterResource(page.icon), stringResource(page.title))
                        }
                    }
                    if (direct < Page.entries.size) MorePages(Page.entries.drop(direct), onOpen)
                },
            )
        },
        snackbarHost = { SnackbarHost(messages) },
        floatingActionButton = {
            if (state.devices.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    text = { Text(stringResource(R.string.devices_add)) },
                    icon = { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.devices_add)) },
                    onClick = { adding = true },
                    // Otherwise it would cover half of the page.
                    expanded = !isNarrow && !isShort,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                )
            }
        },
    ) { insets ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(350.dp * textScale),
            modifier = Modifier.fillMaxSize().padding(insets).pageWidth(1100.dp),
            // Leaves room for the button.
            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val whole: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
            when {
                state.status == LinkStatus.Failed -> item(span = whole) {
                    Notice(stringResource(R.string.devices_failed_title), stringResource(R.string.devices_failed), null)
                }
                state.devices.isEmpty() -> item(span = whole) { Welcome(onScan, onShowCode) }
                else -> item(span = whole) { DeviceMap(state, ownKind, traffic = traffic) }
            }
            items(problems, key = { it.name }, span = { GridItemSpan(maxLineSpan) }) { problem ->
                ProblemNotice(problem, onHide = { onHide(problem) }, onFix = { onFix(problem) })
            }
            if (progress.first > 0) {
                item(span = whole) {
                    Group { Progress(progress.first, progress.second, speed) { onOpen(Page.Transfers) } }
                }
            }
            items(state.devices, key = { it.peer.deviceId }) { DeviceCard(it, actions) }
        }
    }
    if (adding) AddDevice(onScan, onShowCode, onDismiss = { adding = false })
}

@Composable
private fun MorePages(pages: List<Page>, onOpen: (Page) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (page in pages) {
                DropdownMenuItem(
                    text = { Text(stringResource(page.title)) },
                    leadingIcon = { Icon(painterResource(page.icon), contentDescription = null) },
                    onClick = {
                        open = false
                        onOpen(page)
                    },
                )
            }
        }
    }
}

/** The first thing a new user sees. */
@Composable
private fun Welcome(onScan: () -> Unit, onShowCode: () -> Unit) {
    Column(
        Modifier.clip(MaterialTheme.shapes.extraLarge).background(BrandGradient).padding(if (isNarrow) 20.dp else 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_link), contentDescription = null, tint = Color.White,
            modifier = Modifier.padding(vertical = if (isShort) 0.dp else 20.dp).size(if (isShort) 56.dp else 96.dp),
        )
        Text(
            stringResource(R.string.devices_empty_title), color = Color.White,
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.devices_empty_text), color = Color.White.copy(alpha = 0.9f),
            textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp),
        )
        Button(
            onClick = onScan, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF12419C)),
        ) {
            Icon(painterResource(R.drawable.ic_camera), null, Modifier.padding(end = 8.dp))
            Text(stringResource(R.string.devices_scan))
        }
        OutlinedButton(
            onClick = onShowCode, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.7f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
        ) {
            Icon(painterResource(R.drawable.ic_qr), null, Modifier.padding(end = 8.dp))
            Text(stringResource(R.string.devices_show))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddDevice(onScan: () -> Unit, onShowCode: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            stringResource(R.string.devices_add), style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        Item(
            stringResource(R.string.devices_scan), text = stringResource(R.string.devices_scan_text),
            icon = R.drawable.ic_camera, modifier = Modifier.padding(horizontal = 8.dp),
            onClick = {
                onDismiss()
                onScan()
            },
        )
        Item(
            stringResource(R.string.devices_show), text = stringResource(R.string.devices_show_text),
            icon = R.drawable.ic_qr, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 16.dp),
            onClick = {
                onDismiss()
                onShowCode()
            },
        )
    }
}

/** "Connected" with the delay, or "Not connected". */
@Composable
internal fun ConnectionLine(device: LinkedDevice) {
    val works = device.isConnected && !device.isQuiet
    // Changes every few seconds. On one line, so that the page does not jump.
    val through = device.through
    val showsLatency =
        works && !device.isPaused && !device.isOverBluetooth && through == null && device.latencyMs != null
    val size = MaterialTheme.typography.bodyMedium.fontSize
    val color =
        if (works) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(if (works) color else MaterialTheme.colorScheme.outlineVariant)
        Text(
            when {
                device.isPaused -> stringResource(R.string.devices_paused)
                !device.isConnected -> stringResource(R.string.devices_offline)
                device.isQuiet -> stringResource(R.string.devices_quiet)
                device.isOverBluetooth && through != null ->
                    stringResource(R.string.devices_connected_through_bluetooth, through)
                device.isOverBluetooth -> stringResource(R.string.devices_connected_bluetooth)
                through != null && device.latencyMs != null ->
                    stringResource(R.string.devices_connected_through_latency, through, device.latencyMs)
                through != null -> stringResource(R.string.devices_connected_through, through)
                device.latencyMs == null -> stringResource(R.string.devices_connected)
                else -> stringResource(R.string.devices_connected_latency, device.latencyMs)
            },
            style = MaterialTheme.typography.bodyMedium, color = color,
            autoSize = if (showsLatency) TextAutoSize.StepBased(size * 0.75f, size, 0.5.sp) else null,
            maxLines = if (showsLatency) 1 else 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Battery(percent: Int, charging: Boolean) {
    val low = percent <= 15 && !charging
    val content = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val description = stringResource(if (charging) R.string.devices_charging else R.string.devices_battery, percent)
    Row(
        Modifier.background(MaterialTheme.colorScheme.surfaceContainer, CircleShape)
            .padding(start = 8.dp, top = 5.dp, end = 10.dp, bottom = 5.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = if (charging) R.drawable.ic_bolt else R.drawable.ic_battery
        Icon(painterResource(icon), null, Modifier.size(16.dp), tint = content)
        Text("$percent%", style = MaterialTheme.typography.labelMedium, color = content)
    }
}

@Composable
private fun DeviceCard(device: LinkedDevice, actions: DeviceActions) {
    val id = device.peer.deviceId
    Surface(
        onClick = { actions.onOpen(id) },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        val narrow = isNarrow
        val battery: @Composable () -> Unit = {
            device.status?.batteryPercent?.let { Battery(it.toInt(), device.status.charging) }
        }
        Column(Modifier.padding(if (narrow) 12.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val colors = MaterialTheme.colorScheme
                IconBadge(
                    device.peer.kind.icon, size = if (narrow) 44.dp else 52.dp,
                    container = if (device.isConnected) colors.tertiaryContainer else colors.surfaceVariant,
                    content = if (device.isConnected) colors.onTertiaryContainer else colors.onSurfaceVariant,
                )
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(
                        device.label, style = MaterialTheme.typography.titleMedium,
                        maxLines = if (narrow) 2 else 1, overflow = TextOverflow.Ellipsis,
                    )
                    ConnectionLine(device)
                    if (narrow) Box(Modifier.padding(top = 4.dp)) { battery() }
                }
                if (!narrow) battery()
                IconButton(onClick = { actions.onControls(id) }) {
                    Icon(painterResource(R.drawable.ic_controls), stringResource(R.string.devices_controls))
                }
            }
            Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                for ((index, action) in quickActions(device).withIndex()) {
                    QuickAction(action, isMain = index == 0, Modifier.weight(1f).fillMaxHeight()) {
                        when (action) {
                            Quick.Mirror -> actions.onMirror(id)
                            Quick.Calls -> actions.onCalls(id)
                            Quick.Files -> actions.onBrowse(id)
                            Quick.Send -> actions.onSend(id)
                            Quick.Connect -> actions.onConnect(id)
                            Quick.Ring, Quick.Wake -> actions.onWake(device.peer)
                        }
                    }
                }
            }
        }
    }
}

/** What people do most often with a device, without opening it. */
internal enum class Quick(@param:DrawableRes val icon: Int, @param:StringRes val title: Int) {
    Mirror(R.drawable.ic_mirror, R.string.control_mirror),
    Calls(R.drawable.ic_call, R.string.device_calls),
    Files(R.drawable.ic_folder, R.string.devices_files),
    Send(R.drawable.ic_upload, R.string.devices_send),
    Ring(R.drawable.ic_bell, R.string.control_ring),
    Wake(R.drawable.ic_bell, R.string.devices_wake),
    Connect(R.drawable.ic_link, R.string.device_connect),
}

/** At most four, so that they fit in one row; the most useful one first. */
internal fun quickActions(device: LinkedDevice): List<Quick> {
    if (device.isPaused) return listOf(Quick.Connect)
    if (!device.isConnected) return listOfNotNull(Quick.Wake, Quick.Send.takeIf { device.takesFiles })
    return listOfNotNull(
        Quick.Mirror.takeIf { "screen" in device.features },
        Quick.Calls.takeIf { "calls" in device.features || CallCenter.CALLS_OFF in device.features },
        Quick.Files.takeIf { "browse" in device.features },
        Quick.Send.takeIf { device.takesFiles },
        Quick.Ring,
    ).take(4)
}

@Composable
private fun QuickAction(action: Quick, isMain: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.medium,
        color = if (isMain) colors.primary else colors.secondaryContainer,
        contentColor = if (isMain) colors.onPrimary else colors.onSecondaryContainer,
    ) {
        Column(
            Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(painterResource(action.icon), contentDescription = null, modifier = Modifier.size(20.dp))
            Text(stringResource(action.title), style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** Permissions that Android shows as one. */
private val BELONG_TOGETHER = listOf(
    WakeRadio.PERMISSIONS,
    listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS),
    listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG),
)
