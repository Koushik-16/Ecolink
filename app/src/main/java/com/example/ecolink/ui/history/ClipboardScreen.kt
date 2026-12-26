package com.example.ecolink.ui.history

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.clipboard.ClipHistory
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.Hint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ClipboardViewModel @Inject constructor(
    val history: ClipHistory,
    val clipboard: ClipboardSync,
) : ViewModel()

@Composable
fun ClipboardScreen(onClose: () -> Unit, model: ClipboardViewModel = hiltViewModel()) {
    val clips by model.history.clips.collectAsStateWithLifecycle(initialValue = null)
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.clipboard_title), onClose) {
                if (!clips.isNullOrEmpty()) {
                    TextButton(onClick = { model.history.clear() }) { Text(stringResource(R.string.clear)) }
                }
            }
        },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets)) {
            item { Hint(if (clips.isNullOrEmpty()) R.string.clipboard_none else R.string.clipboard_hint) }
            items(clips.orEmpty(), key = { it.id }) { clip ->
                val source = clip.source.ifEmpty { stringResource(R.string.clipboard_this_device) }
                ListItem(
                    headlineContent = { Text(clip.text, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text("$source · ${DateUtils.getRelativeTimeSpanString(clip.at.toEpochMilli())}")
                    },
                    trailingContent = {
                        TextButton(onClick = { model.history.delete(clip.id) }) {
                            Text(stringResource(R.string.delete))
                        }
                    },
                    modifier = Modifier.clickable { model.clipboard.copy(clip) },
                )
            }
        }
    }
}
