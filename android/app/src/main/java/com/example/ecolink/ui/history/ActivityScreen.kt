package com.example.ecolink.ui.history

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.history.ActivityKind
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.Hint
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.ListRow
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.shortTime
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@HiltViewModel
class ActivityViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val log: ActivityLog,
) : ViewModel() {
    fun export(target: Uri?) {
        if (target == null) return
        viewModelScope.launch(Dispatchers.IO) {
            val csv = log.exportCsv().toByteArray()
            context.contentResolver.openOutputStream(target, "wt")?.use { it.write(csv) }
        }
    }
}

@Composable
fun ActivityScreen(onClose: () -> Unit, model: ActivityViewModel = hiltViewModel()) {
    val activities by model.log.recent.collectAsStateWithLifecycle(initialValue = null)
    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"), model::export,
    )
    val context = LocalContext.current
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.activity_title), onClose) {
                if (!activities.isNullOrEmpty()) {
                    TextButton(onClick = { export.launch("ecolink-activity.csv") }) {
                        Text(stringResource(R.string.export))
                    }
                    TextButton(onClick = model.log::clear) { Text(stringResource(R.string.clear)) }
                }
            }
        },
    ) { insets ->
        val all = activities.orEmpty()
        LazyColumn(Modifier.fillMaxSize().padding(insets).pageWidth(), contentPadding = PaddingValues(16.dp)) {
            item {
                if (all.isEmpty()) EmptyState(R.drawable.ic_history, R.string.activity_empty)
                else Hint(R.string.activity_hint)
            }
            itemsIndexed(all, key = { _, it -> it.id }) { index, activity ->
                val details = listOfNotNull(
                    activity.device.ifEmpty { null },
                    Formatter.formatShortFileSize(context, activity.bytes).takeIf { activity.bytes > 0 },
                    DateUtils.formatElapsedTime(activity.seconds).takeIf { activity.seconds > 0 },
                )
                ListRow(index, all.size) {
                    Item(
                        stringResource(activity.kind.title), text = details.joinToString(" · "),
                        icon = activity.kind.icon,
                        trailing = {
                            Text(
                                shortTime(activity.at.toEpochMilli()),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }
        }
    }
}

private val ActivityKind.icon: Int
    get() = when (this) {
        ActivityKind.PAIRED, ActivityKind.CONNECTED -> R.drawable.ic_link
        ActivityKind.UNPAIRED, ActivityKind.DISCONNECTED, ActivityKind.FILE_FAILED -> R.drawable.ic_close
        ActivityKind.FILE_SENT -> R.drawable.ic_upload
        ActivityKind.FILE_RECEIVED -> R.drawable.ic_download
        ActivityKind.WAKE_UP -> R.drawable.ic_bell
        ActivityKind.CALL -> R.drawable.ic_call
        ActivityKind.STREAM -> R.drawable.ic_play
    }

private val ActivityKind.title: Int
    get() = when (this) {
        ActivityKind.PAIRED -> R.string.activity_paired
        ActivityKind.UNPAIRED -> R.string.activity_unpaired
        ActivityKind.CONNECTED -> R.string.activity_connected
        ActivityKind.DISCONNECTED -> R.string.activity_disconnected
        ActivityKind.FILE_SENT -> R.string.activity_file_sent
        ActivityKind.FILE_RECEIVED -> R.string.activity_file_received
        ActivityKind.FILE_FAILED -> R.string.activity_file_failed
        ActivityKind.WAKE_UP -> R.string.activity_wake_up
        ActivityKind.CALL -> R.string.activity_call
        ActivityKind.STREAM -> R.string.activity_stream
    }
