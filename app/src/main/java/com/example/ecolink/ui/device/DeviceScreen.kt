package com.example.ecolink.ui.device

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.devices.StatusLines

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
    Scaffold(
        topBar = { BackBar(shown.peer.name, onClose) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())) {
            ListItem(headlineContent = { StatusLines(shown) })
            HorizontalDivider()
            DeviceControls(shown, model, pages)
            HorizontalDivider()
            ListItem(
                headlineContent = { Text(stringResource(R.string.devices_unpair)) },
                modifier = Modifier.clickable { unpairing = true },
            )
        }
    }
    if (unpairing) {
        UnpairDialog(
            name = shown.peer.name,
            onConfirm = {
                unpairing = false
                model.unpair()
            },
            onDismiss = { unpairing = false },
        )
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
