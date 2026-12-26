package com.example.ecolink.ui.devices

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.link.Background
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkState
import com.example.ecolink.link.LinkStatus
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.link.WakeProgress
import com.example.ecolink.ui.Page
import com.example.ecolink.ui.device.DeviceControls
import com.example.ecolink.ui.device.DevicePages
import com.example.ecolink.ui.device.deviceViewModel
import com.example.ecolink.ui.icon
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** A short message about one device. */
data class DeviceMessage(@param:StringRes val text: Int, val deviceName: String)

@HiltViewModel
class DevicesViewModel @Inject constructor(
    private val link: LinkManager,
    val background: Background,
) : ViewModel() {
    val state = link.state

    // Kept until the list is visible again after pairing.
    private val newMessages = Channel<DeviceMessage>(Channel.CONFLATED)
    val messages = newMessages.receiveAsFlow()

    init {
        viewModelScope.launch {
            link.paired.collect { newMessages.send(DeviceMessage(R.string.devices_paired, it.name)) }
        }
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
            newMessages.send(DeviceMessage(text, peer.name))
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
    val wasFrozen by model.background.wasFrozen.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        allowed = model.background.isAllowed
        onPauseOrDispose {}
    }
    val context = LocalContext.current
    var controlled by rememberSaveable { mutableStateOf<String?>(null) }
    DevicesContent(
        state, messages, onScan, onShowCode, onOpen, onDevice, model::wake, onControls = { controlled = it },
        // Allowed but frozen all the same: some brands have a second switch.
        staysOnline = allowed && !wasFrozen, onStayOnline = { model.background.ask(context) },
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
                device.peer.name,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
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
                    onTransfers = {
                        onDismiss()
                        pages.onTransfers()
                    },
                ),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DevicesContent(
    state: LinkState,
    messages: SnackbarHostState,
    onScan: () -> Unit,
    onShowCode: () -> Unit,
    onOpen: (Page) -> Unit,
    onDevice: (String) -> Unit,
    onWake: (PeerRecord) -> Unit,
    onControls: (String) -> Unit,
    staysOnline: Boolean,
    onStayOnline: () -> Unit,
) {
    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = { MoreMenu(onOpen) },
            )
        },
        snackbarHost = { SnackbarHost(messages) },
        bottomBar = { PairButtons(onScan, onShowCode) },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.status == LinkStatus.Failed) {
                item {
                    Text(
                        stringResource(R.string.devices_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else if (state.devices.isEmpty()) {
                item { EmptyHint() }
            }
            if (!staysOnline && state.devices.isNotEmpty()) item { BackgroundHint(onStayOnline) }
            items(state.devices, key = { it.peer.deviceId }) { device ->
                DeviceCard(
                    device,
                    onWake = { onWake(device.peer) },
                    onControls = { onControls(device.peer.deviceId) },
                    onClick = { onDevice(device.peer.deviceId) },
                )
            }
        }
    }
}

@Composable
private fun EmptyHint() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.devices_empty_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(stringResource(R.string.devices_empty_text))
    }
}

/** Explains why other devices see this one as offline, and how to change that. */
@Composable
private fun BackgroundHint(onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.background_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.background_text), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onClick, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(R.string.background_fix))
            }
        }
    }
}

@Composable
private fun PairButtons(onScan: () -> Unit, onShowCode: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp)) {
        Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.devices_scan))
        }
        OutlinedButton(onClick = onShowCode, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.devices_show))
        }
    }
}

/** Connection, battery, storage and headphones of a device. */
@Composable
fun StatusLines(device: LinkedDevice) {
    Column {
        Text(
            text = when {
                !device.isConnected -> stringResource(R.string.devices_offline)
                device.latencyMs == null -> stringResource(R.string.devices_connected)
                else -> stringResource(R.string.devices_connected_latency, device.latencyMs)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (device.isConnected) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        val battery = device.status?.batteryPercent?.toInt()
        if (battery != null) {
            val text =
                if (device.status.charging) R.string.devices_charging else R.string.devices_battery
            Text(stringResource(text, battery), style = MaterialTheme.typography.bodyMedium)
        }
        val storage = device.status?.takeIf { it.storageTotal > 0u }
        if (storage != null) {
            val free = Formatter.formatShortFileSize(LocalContext.current, storage.storageFree.toLong())
            Text(stringResource(R.string.devices_storage, free), style = MaterialTheme.typography.bodyMedium)
        }
        if (!device.status?.headphones.isNullOrEmpty()) {
            Text(
                stringResource(R.string.devices_headphones, device.status.headphones),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun MoreMenu(onOpen: (Page) -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        for (page in Page.entries) {
            DropdownMenuItem(
                text = { Text(stringResource(page.title)) },
                onClick = {
                    open = false
                    onOpen(page)
                },
            )
        }
    }
}

@Composable
private fun DeviceCard(
    device: LinkedDevice,
    onWake: () -> Unit,
    onControls: () -> Unit,
    onClick: () -> Unit,
) {
    Card(onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(device.peer.kind.icon), contentDescription = null)
            Column(Modifier.weight(1f)) {
                Text(device.peer.name, style = MaterialTheme.typography.titleMedium)
                StatusLines(device)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onWake) { Text(stringResource(R.string.devices_wake)) }
            TextButton(onClick = onControls) {
                Icon(painterResource(R.drawable.ic_controls), null, Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.devices_controls))
            }
        }
    }
}

@Preview
@Composable
private fun DevicesPreview() {
    fun peer(id: String, name: String, kind: DeviceKind) =
        PeerRecord(id, name, kind, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList(), emptyList())
    EcolinkTheme {
        DevicesContent(
            state = LinkState(
                LinkStatus.Running,
                listOf(
                    LinkedDevice(peer("1", "Desk", DeviceKind.PC), "192.168.1.5:47800", 4),
                    LinkedDevice(peer("2", "Living room tablet", DeviceKind.TABLET)),
                ),
            ),
            messages = remember { SnackbarHostState() },
            onScan = {},
            onShowCode = {},
            onOpen = {},
            onDevice = {},
            onWake = {},
            onControls = {},
            staysOnline = false,
            onStayOnline = {},
        )
    }
}
