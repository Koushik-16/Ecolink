package com.example.ecolink.ui.device

import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.devices.ConnectionLine
import com.example.ecolink.ui.devices.DeviceHelp
import com.example.ecolink.ui.icon
import com.example.ecolink.ui.isNarrow
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.textWidth

@Composable
fun DeviceScreen(id: String, pages: DevicePages, onClose: () -> Unit) {
    val model = deviceViewModel(id)
    val device by model.device.collectAsStateWithLifecycle(initialValue = null)
    var wasShown by remember { mutableStateOf(false) }
    LaunchedEffect(device) {
        // Unpaired here or by the other device.
        if (device == null && wasShown) onClose()
        wasShown = device != null
    }
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(model) { model.messages.collect { snackbar.showSnackbar(resources.getString(it)) } }
    var unpairing by rememberSaveable { mutableStateOf(false) }

    val shown = device ?: return
    val scroll = rememberScrollState()
    // The large name has moved out of sight.
    val isScrolled by remember { derivedStateOf { scroll.value > 220 } }
    Scaffold(
        topBar = {
            BackBar(if (isScrolled) shown.label else "", onClose) {
                ConnectButton(shown.isPaused) { model.setPaused(!shown.isPaused) }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        val isWide = textWidth >= 960.dp
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(scroll).pageWidth(if (isWide) 1200.dp else 720.dp)
                .padding(16.dp),
        ) {
            DeviceHeader(shown)
            DeviceHelp(shown, onCall = model::call, onTurnOn = model::turnOn, Modifier.padding(top = 16.dp))
            DeviceControls(shown, model, pages, isWide)
            Group(Modifier.padding(top = 20.dp)) {
                Item(
                    stringResource(R.string.devices_unpair), text = stringResource(R.string.devices_unpair_hint),
                    leading = {
                        IconBadge(
                            R.drawable.ic_close, container = MaterialTheme.colorScheme.errorContainer,
                            content = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    },
                    onClick = { unpairing = true },
                )
            }
        }
    }
    if (unpairing) {
        UnpairDialog(
            name = shown.label,
            onConfirm = {
                unpairing = false
                model.unpair()
            },
            onDismiss = { unpairing = false },
        )
    }
}

/** Ends the connection until the user wants it again. The devices stay paired. */
@Composable
internal fun ConnectButton(isPaused: Boolean, onClick: () -> Unit) {
    val content: @Composable RowScope.() -> Unit = {
        Icon(
            painterResource(if (isPaused) R.drawable.ic_link else R.drawable.ic_close), contentDescription = null,
            modifier = Modifier.padding(end = 8.dp).size(18.dp),
        )
        Text(stringResource(if (isPaused) R.string.device_connect else R.string.device_disconnect))
    }
    val modifier = Modifier.padding(end = 12.dp)
    if (isPaused) Button(onClick, modifier, content = content) else FilledTonalButton(onClick, modifier, content = content)
}

/** The device, its connection, and what it reports about itself. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceHeader(device: LinkedDevice) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(
            device.peer.kind.icon, size = if (isNarrow) 60.dp else 76.dp,
            container = if (device.isConnected) colors.tertiaryContainer else colors.surfaceVariant,
            content = if (device.isConnected) colors.onTertiaryContainer else colors.onSurfaceVariant,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(device.label, style = MaterialTheme.typography.headlineSmall)
            ConnectionLine(device)
            if (device.peer.model.isNotEmpty()) {
                Text(device.peer.model, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
    val status = device.status ?: return
    FlowRow(
        Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        status.batteryPercent?.toInt()?.let {
            val icon = if (status.charging) R.drawable.ic_bolt else R.drawable.ic_battery
            Fact(icon, stringResource(if (status.charging) R.string.devices_charging else R.string.devices_battery, it))
        }
        val (network, signal) = when (status.network) {
            "wifi" -> R.string.network_wifi to status.wifiSignal
            "mobile" -> R.string.network_mobile to status.mobileSignal
            "ethernet" -> R.string.network_ethernet to null
            else -> 0 to null
        }
        if (network != 0) {
            val name = stringResource(network)
            Fact(R.drawable.ic_wifi, signal?.let { stringResource(R.string.network_signal, name, it.toInt()) } ?: name)
        }
        if (status.storageTotal > 0u) {
            val free = Formatter.formatShortFileSize(LocalContext.current, status.storageFree.toLong())
            Fact(R.drawable.ic_storage, stringResource(R.string.devices_storage, free))
        }
        if (status.headphones.isNotEmpty()) {
            Fact(R.drawable.ic_headphones, stringResource(R.string.devices_headphones, status.headphones))
        }
    }
}

@Composable
private fun Fact(@DrawableRes icon: Int, text: String) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.padding(start = 12.dp, top = 8.dp, end = 16.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(text, style = MaterialTheme.typography.labelLarge)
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
