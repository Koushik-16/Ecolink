package com.example.ecolink.ui.history

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.history.ActivityKind
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.Hint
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
        LazyColumn(Modifier.fillMaxSize().padding(insets)) {
            item { Hint(if (activities.isNullOrEmpty()) R.string.activity_empty else R.string.activity_hint) }
            items(activities.orEmpty(), key = { it.id }) { activity ->
                val details = listOfNotNull(
                    activity.device.ifEmpty { null },
                    Formatter.formatShortFileSize(context, activity.bytes).takeIf { activity.bytes > 0 },
                    DateUtils.formatElapsedTime(activity.seconds).takeIf { activity.seconds > 0 },
                )
                ListItem(
                    headlineContent = { Text(stringResource(activity.kind.title)) },
                    supportingContent = { Text(details.joinToString(" · ")) },
                    trailingContent = {
                        Text(DateUtils.getRelativeTimeSpanString(activity.at.toEpochMilli()).toString())
                    },
                )
            }
        }
    }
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
