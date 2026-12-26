package com.example.ecolink.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.PeerRecord
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkState
import com.example.ecolink.link.LinkStatus
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.link.WakeProgress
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
class DevicesViewModel @Inject constructor(private val link: LinkManager) : ViewModel() {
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

    fun unpair(deviceId: String) {
        viewModelScope.launch {
            try {
                link.unpair(deviceId)
            } catch (_: CoreException.Stopped) {
                // The device stays in the list, so the user can try again.
            }
        }
    }
}

@Composable
fun DevicesScreen(
    onScan: () -> Unit,
    onShowCode: () -> Unit,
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
    DevicesContent(state, messages, onScan, onShowCode, model::wake, model::unpair)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DevicesContent(
    state: LinkState,
    messages: SnackbarHostState,
    onScan: () -> Unit,
    onShowCode: () -> Unit,
    onWake: (PeerRecord) -> Unit,
    onUnpair: (String) -> Unit,
) {
    var unpairing by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = { CenterAlignedTopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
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
            items(state.devices, key = { it.peer.deviceId }) { device ->
                DeviceCard(
                    device,
                    onWake = { onWake(device.peer) },
                    onUnpair = { unpairing = device.peer.deviceId },
                )
            }
        }
    }
    state.devices.find { it.peer.deviceId == unpairing }?.let { device ->
        UnpairDialog(
            name = device.peer.name,
            onConfirm = {
                unpairing = null
                onUnpair(device.peer.deviceId)
            },
            onDismiss = { unpairing = null },
        )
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

@Composable
private fun DeviceCard(device: LinkedDevice, onWake: () -> Unit, onUnpair: () -> Unit) {
    Card {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(device.peer.kind.icon), contentDescription = null)
            Column(Modifier.weight(1f)) {
                Text(device.peer.name, style = MaterialTheme.typography.titleMedium)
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
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onUnpair) { Text(stringResource(R.string.devices_unpair)) }
            TextButton(onClick = onWake) { Text(stringResource(R.string.devices_wake)) }
        }
    }
}

@Composable
private fun UnpairDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.devices_unpair_title, name)) },
        text = { Text(stringResource(R.string.devices_unpair_text)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.devices_unpair)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Preview
@Composable
private fun DevicesPreview() {
    fun peer(id: String, name: String, kind: DeviceKind) =
        PeerRecord(id, name, kind, "", ByteArray(32), ByteArray(32), emptyList(), 0, emptyList())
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
            onWake = {},
            onUnpair = {},
        )
    }
}
