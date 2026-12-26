package com.example.ecolink.ui.browse

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.ecolink.R
import com.example.ecolink.core.CoreException
import com.example.ecolink.core.FileEntry
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.Hint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BrowseState(
    /** Open folders from the top level down, as id and name. */
    val path: List<Pair<String, String>> = emptyList(),
    val entries: List<FileEntry> = emptyList(),
    val hasMore: Boolean = false,
    val loading: Boolean = true,
    val failed: Boolean = false,
)

@HiltViewModel
class BrowseViewModel @Inject constructor(
    private val link: LinkManager,
    saved: SavedStateHandle,
) : ViewModel() {
    private val deviceId: String = checkNotNull(saved["id"])
    private val _state = MutableStateFlow(BrowseState())
    val state = _state.asStateFlow()
    private val newMessages = Channel<Int>(Channel.CONFLATED)
    val messages = newMessages.receiveAsFlow()
    private var loading: Job? = null

    init {
        open(emptyList())
    }

    fun enter(folder: FileEntry) = open(_state.value.path + (folder.id to folder.name))
    fun up() = open(_state.value.path.dropLast(1))
    fun retry() = open(_state.value.path)

    fun loadMore() {
        val now = _state.value
        if (now.hasMore && !now.loading) load(now.path, now.entries)
    }

    fun download(file: FileEntry) {
        viewModelScope.launch {
            val text = try {
                link.withNode { it.fetchFile(deviceId, file.id) }
                R.string.browse_downloading
            } catch (_: CoreException) {
                R.string.browse_download_failed
            }
            newMessages.trySend(text)
        }
    }

    suspend fun thumbnail(file: FileEntry): ImageBitmap? = try {
        link.withNode { node ->
            val data = node.thumbnail(deviceId, file.id, 160u)
            BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()
        }
    } catch (_: CoreException) {
        null
    }

    private fun open(path: List<Pair<String, String>>) = load(path, emptyList())

    private fun load(path: List<Pair<String, String>>, known: List<FileEntry>) {
        loading?.cancel()
        _state.value = BrowseState(path, known)
        loading = viewModelScope.launch {
            try {
                val folder = path.lastOrNull()?.first.orEmpty()
                val page = link.withNode { it.browseFolder(deviceId, folder, known.size.toUInt(), PAGE) }
                _state.value = BrowseState(path, known + page.entries, page.hasMore, loading = false)
            } catch (_: CoreException) {
                _state.update { it.copy(loading = false, failed = true) }
            }
        }
    }

    private companion object {
        val PAGE = 100u
    }
}

/** Looks through the files another device shares. */
@Composable
fun BrowseScreen(onClose: () -> Unit, model: BrowseViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(model) { model.messages.collect { snackbar.showSnackbar(resources.getString(it)) } }
    BackHandler(enabled = state.path.isNotEmpty(), onBack = model::up)
    Scaffold(
        topBar = {
            BackBar(
                state.path.lastOrNull()?.second ?: stringResource(R.string.device_browse),
                onBack = { if (state.path.isEmpty()) onClose() else model.up() },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets)) {
            items(state.entries, key = { it.id }) { entry ->
                EntryRow(entry, model) { if (entry.isFolder) model.enter(entry) else model.download(entry) }
            }
            item {
                when {
                    state.failed -> ListItem(
                        headlineContent = { Text(stringResource(R.string.browse_failed)) },
                        modifier = Modifier.clickable(onClick = model::retry),
                    )
                    state.loading -> Box(Modifier.fillParentMaxWidth().padding(24.dp), Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    state.entries.isEmpty() -> Hint(R.string.browse_empty)
                    // Reached by scrolling to the end.
                    state.hasMore -> LaunchedEffect(state.entries.size) { model.loadMore() }
                }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: FileEntry, model: BrowseViewModel, onClick: () -> Unit) {
    val hasPicture = entry.mimeType.startsWith("image/") || entry.mimeType.startsWith("video/")
    val picture by produceState<ImageBitmap?>(null, entry.id) {
        if (hasPicture) value = model.thumbnail(entry)
    }
    ListItem(
        leadingContent = {
            Box(Modifier.size(48.dp), Alignment.Center) {
                val shown = picture
                if (shown != null) {
                    Image(shown, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    val icon = if (entry.isFolder) R.drawable.ic_folder else R.drawable.ic_file
                    Icon(painterResource(icon), contentDescription = null)
                }
            }
        },
        headlineContent = { Text(entry.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
        supportingContent = if (entry.isFolder) null else {
            {
                val size = Formatter.formatShortFileSize(LocalContext.current, entry.size.toLong())
                Text("$size · ${DateUtils.getRelativeTimeSpanString(entry.modifiedMs)}")
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}
