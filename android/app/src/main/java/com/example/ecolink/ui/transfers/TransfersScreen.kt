package com.example.ecolink.ui.transfers

import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.core.Transfer
import com.example.ecolink.core.TransferState
import com.example.ecolink.files.ReceiveFolder
import com.example.ecolink.files.Speed
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.files.isFinished
import com.example.ecolink.files.text
import com.example.ecolink.files.viewer
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.ListRow
import com.example.ecolink.ui.Preview
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.preview
import com.example.ecolink.ui.rememberPicture
import com.example.ecolink.ui.settings.ReceiveFolderItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class TransfersViewModel @Inject constructor(
    val center: TransferCenter,
    val receiveFolder: ReceiveFolder,
    private val link: LinkManager,
) : ViewModel() {
    fun deviceName(id: String): String =
        link.state.value.devices.find { it.peer.deviceId == id }?.label.orEmpty()
}

@Composable
fun TransfersScreen(onClose: () -> Unit, model: TransfersViewModel = hiltViewModel()) {
    val transfers by model.center.transfers.collectAsStateWithLifecycle()
    val speeds by model.center.speeds.collectAsStateWithLifecycle()
    val received by model.center.received.collectAsStateWithLifecycle()
    val sent by model.center.sent.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.transfers_title), onClose) {
                if (transfers.any { it.state.isFinished }) {
                    TextButton(onClick = model.center::clearFinished) { Text(stringResource(R.string.clear)) }
                }
            }
        },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets).pageWidth(), contentPadding = PaddingValues(16.dp)) {
            item { Group(Modifier.padding(bottom = 16.dp)) { ReceiveFolderItem(model.receiveFolder) } }
            if (transfers.isEmpty()) item { EmptyState(R.drawable.ic_transfers, R.string.transfers_empty) }
            itemsIndexed(transfers, key = { _, it -> it.id }) { index, transfer ->
                ListRow(index, transfers.size, Modifier.animateItem()) {
                    TransferRow(
                        transfer, model.deviceName(transfer.deviceId), model.center, speed = speeds[transfer.id],
                        file = received[transfer.id] ?: sent[transfer.id],
                        onOpen = received[transfer.id]?.let { uri ->
                            { context.startActivity(viewer(context, uri, transfer.name)) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun TransferRow(
    transfer: Transfer,
    device: String,
    center: TransferCenter?,
    speed: Speed? = null,
    file: Uri? = null,
    onOpen: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    fun size(bytes: ULong) = Formatter.formatShortFileSize(context, bytes.toLong())
    val picture = rememberPicture(file?.toString()) { file?.let(context.contentResolver::preview) }
    val direction = if (transfer.outgoing) R.string.transfers_to else R.string.transfers_from
    val state = when (transfer.state) {
        TransferState.WAITING -> stringResource(R.string.transfers_waiting)
        TransferState.RUNNING ->
            stringResource(R.string.transfers_progress, size(transfer.transferred), size(transfer.size))
        TransferState.PAUSED -> stringResource(R.string.transfers_paused)
        TransferState.DONE -> size(transfer.size)
        TransferState.CANCELLED -> stringResource(R.string.transfers_cancelled)
        TransferState.FAILED -> transfer.error?.ifEmpty { null }?.let { stringResource(R.string.transfers_failed, it) }
            ?: stringResource(R.string.transfers_failed_unknown)
    }
    val colors = MaterialTheme.colorScheme
    val failed = transfer.state == TransferState.FAILED
    val done = transfer.state == TransferState.DONE
    Column {
        Item(
            transfer.name, onClick = onOpen, titleLines = 1, titleOverflow = TextOverflow.MiddleEllipsis,
            text = "${stringResource(direction, device)} · $state",
            leading = {
                Preview(picture, 44.dp) { IconBadge(
                    if (transfer.outgoing) R.drawable.ic_upload else R.drawable.ic_download,
                    container = when {
                        failed -> colors.errorContainer
                        done -> colors.tertiaryContainer
                        else -> colors.secondaryContainer
                    },
                    content = when {
                        failed -> colors.onErrorContainer
                        done -> colors.onTertiaryContainer
                        else -> colors.onSecondaryContainer
                    },
                ) }
            },
        )
        if (transfer.state.isFinished) return@Column
        val progress =
            if (transfer.size > 0u) transfer.transferred.toFloat() / transfer.size.toFloat() else 0f
        // Always there while it runs, so that nothing moves when the speed becomes known.
        if (transfer.state == TransferState.RUNNING) {
            Text(
                speed?.text(context).orEmpty(), Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1,
            )
        }
        // The buttons are here, because the name needs the whole width above.
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.weight(1f).padding(end = 8.dp))
            if (transfer.outgoing && transfer.state == TransferState.PAUSED) {
                IconButton(onClick = { center?.resume(transfer.id) }) {
                    Icon(painterResource(R.drawable.ic_play), stringResource(R.string.resume))
                }
            } else if (transfer.outgoing) {
                IconButton(onClick = { center?.pause(transfer.id) }) {
                    Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause))
                }
            }
            IconButton(onClick = { center?.cancel(transfer.id) }) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel))
            }
        }
    }
}
