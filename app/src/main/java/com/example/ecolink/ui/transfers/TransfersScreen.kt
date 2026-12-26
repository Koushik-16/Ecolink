package com.example.ecolink.ui.transfers

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.files.isFinished
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.Hint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class TransfersViewModel @Inject constructor(
    val center: TransferCenter,
    private val link: LinkManager,
) : ViewModel() {
    fun deviceName(id: String): String =
        link.state.value.devices.find { it.peer.deviceId == id }?.peer?.name.orEmpty()
}

@Composable
fun TransfersScreen(onClose: () -> Unit, model: TransfersViewModel = hiltViewModel()) {
    val transfers by model.center.transfers.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.transfers_title), onClose) {
                if (transfers.any { it.state.isFinished }) {
                    TextButton(onClick = model.center::clearFinished) { Text(stringResource(R.string.clear)) }
                }
            }
        },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets)) {
            if (transfers.isEmpty()) item { Hint(R.string.transfers_empty) }
            items(transfers, key = { it.id }) { TransferRow(it, model.deviceName(it.deviceId), model.center) }
        }
    }
}

@Composable
private fun TransferRow(transfer: Transfer, device: String, center: TransferCenter) {
    val context = LocalContext.current
    fun size(bytes: ULong) = Formatter.formatShortFileSize(context, bytes.toLong())
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(transfer.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        val direction = if (transfer.outgoing) R.string.transfers_to else R.string.transfers_from
        val state = when (transfer.state) {
            TransferState.WAITING -> stringResource(R.string.transfers_waiting)
            TransferState.RUNNING ->
                stringResource(R.string.transfers_progress, size(transfer.transferred), size(transfer.size))
            TransferState.PAUSED -> stringResource(R.string.transfers_paused)
            TransferState.DONE -> size(transfer.size)
            TransferState.CANCELLED -> stringResource(R.string.transfers_cancelled)
            TransferState.FAILED -> stringResource(R.string.transfers_failed, transfer.error.orEmpty())
        }
        Text(
            "${stringResource(direction, device)} · $state",
            style = MaterialTheme.typography.bodyMedium,
            color = if (transfer.state == TransferState.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (transfer.state.isFinished) return@Column
        val progress =
            if (transfer.size > 0u) transfer.transferred.toFloat() / transfer.size.toFloat() else 0f
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            if (transfer.outgoing && transfer.state == TransferState.PAUSED) {
                TextButton(onClick = { center.resume(transfer.id) }) { Text(stringResource(R.string.resume)) }
            } else if (transfer.outgoing) {
                TextButton(onClick = { center.pause(transfer.id) }) { Text(stringResource(R.string.pause)) }
            }
            TextButton(onClick = { center.cancel(transfer.id) }) { Text(stringResource(R.string.cancel)) }
        }
    }
}
