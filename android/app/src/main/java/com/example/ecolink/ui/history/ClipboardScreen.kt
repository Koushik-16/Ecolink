package com.example.ecolink.ui.history

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.clipboard.ClipHistory
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.Hint
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.ListRow
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.shortTime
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
        val all = clips.orEmpty()
        LazyColumn(Modifier.fillMaxSize().padding(insets).pageWidth(), contentPadding = PaddingValues(16.dp)) {
            item {
                if (all.isEmpty()) EmptyState(R.drawable.ic_clipboard, R.string.clipboard_none)
                else Hint(R.string.clipboard_hint)
            }
            itemsIndexed(all, key = { _, it -> it.id }) { index, clip ->
                val source = clip.source.ifEmpty { stringResource(R.string.clipboard_this_device) }
                ListRow(index, all.size, Modifier.animateItem()) {
                    Item(
                        clip.text, titleLines = 3,
                        text = "$source · ${shortTime(clip.at.toEpochMilli())}",
                        trailing = {
                            IconButton(onClick = { model.history.delete(clip.id) }) {
                                Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete))
                            }
                        },
                        onClick = { model.clipboard.copy(clip) },
                    )
                }
            }
        }
    }
}
