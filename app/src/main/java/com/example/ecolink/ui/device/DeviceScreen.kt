package com.example.ecolink.ui.device

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.core.CoreException
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.devices.StatusLines
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

@HiltViewModel
class DeviceViewModel @Inject constructor(
    private val link: LinkManager,
    private val transfers: TransferCenter,
    private val clipboard: ClipboardSync,
    saved: SavedStateHandle,
) : ViewModel() {
    private val id: String = checkNotNull(saved["id"])

    val device = link.state.map { state -> state.devices.find { it.peer.deviceId == id } }

    private val newMessages = Channel<Int>(Channel.CONFLATED)

    /** String resources for short messages. */
    val messages = newMessages.receiveAsFlow()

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
fun DeviceScreen(onClose: () -> Unit, model: DeviceViewModel = hiltViewModel()) {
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

    val pickFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(), model::sendFiles,
    )
    val pickFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(), model::sendFolder,
    )
    var unpairing by rememberSaveable { mutableStateOf(false) }

    val shown = device ?: return
    Scaffold(
        topBar = { BackBar(shown.peer.name, onClose) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())) {
            ListItem(headlineContent = { StatusLines(shown) })
            HorizontalDivider()
            // Files wait for a device that is away.
            Action(R.string.device_send_files, R.string.device_send_files_text) {
                pickFiles.launch(arrayOf("*/*"))
            }
            Action(R.string.device_send_folder) { pickFolder.launch(null) }
            Action(R.string.device_send_clipboard, enabled = shown.isConnected, onClick = model::sendClipboard)
            HorizontalDivider()
            Action(R.string.devices_unpair) { unpairing = true }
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
private fun Action(
    @StringRes title: Int,
    @StringRes text: Int? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
    ListItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = text?.let { { Text(stringResource(it)) } },
        colors = ListItemDefaults.colors(headlineColor = color),
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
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
