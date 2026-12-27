package com.example.ecolink.ui.browse

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import com.example.ecolink.decodePicture
import com.example.ecolink.files.FolderSync
import com.example.ecolink.files.SyncedFolder
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.ListRow
import com.example.ecolink.ui.Preview
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.rememberPicture
import com.example.ecolink.ui.shortTime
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
    private val sync: FolderSync,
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

    val synced = sync.folders

    /** Keeps a copy of the open folder on this device, or stops that. */
    fun toggleSync() {
        val (id, name) = _state.value.path.lastOrNull() ?: return
        val folder = SyncedFolder(deviceId, id, name)
        if (isSynced(sync.folders.value, id)) {
            sync.remove(folder)
            newMessages.trySend(R.string.sync_stopped)
        } else {
            sync.add(folder)
            newMessages.trySend(R.string.sync_started)
        }
    }

    fun isSynced(folders: List<SyncedFolder>, id: String?) =
        folders.any { it.deviceId == deviceId && it.folderId == id }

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

    /** Differs between devices, and when the file has changed. */
    fun pictureKey(file: FileEntry): String? =
        "$deviceId/${file.id}/${file.modifiedMs}".takeIf { file.mimeType.substringBefore('/') in WITH_PICTURE }

    suspend fun thumbnail(file: FileEntry): Bitmap? = try {
        link.withNode { node ->
            val data = node.thumbnail(deviceId, file.id, 320u)
            decodePicture(data, 320)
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
                // The list needs different ids, also if a file has moved to the next page meanwhile.
                val all = (known + page.entries).distinctBy { it.id }
                _state.value = BrowseState(path, all, page.hasMore && all.size > known.size, loading = false)
            } catch (_: CoreException) {
                _state.update { it.copy(loading = false, failed = true) }
            }
        }
    }

    private companion object {
        val PAGE = 100u
        val WITH_PICTURE = setOf("image", "video", "audio")
    }
}

/** Looks through the files another device shares. */
@Composable
fun BrowseScreen(onClose: () -> Unit, model: BrowseViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val synced by model.synced.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(model) { model.messages.collect { snackbar.showSnackbar(resources.getString(it)) } }
    BackHandler(enabled = state.path.isNotEmpty(), onBack = model::up)
    Scaffold(
        topBar = {
            BackBar(
                state.path.lastOrNull()?.second ?: stringResource(R.string.device_browse),
                onBack = { if (state.path.isEmpty()) onClose() else model.up() },
            ) {
                if (state.path.isEmpty()) return@BackBar
                val isOn = model.isSynced(synced, state.path.last().first)
                FilledIconToggleButton(checked = isOn, onCheckedChange = { model.toggleSync() }) {
                    Icon(painterResource(R.drawable.ic_sync), stringResource(R.string.sync_add))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        if (state.entries.isNotEmpty() && state.entries.all { it.isVisual }) {
            Gallery(state, model, Modifier.fillMaxSize().padding(insets))
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(insets).pageWidth(), contentPadding = PaddingValues(16.dp)) {
            itemsIndexed(state.entries, key = { _, it -> it.id }) { index, entry ->
                ListRow(index, state.entries.size) {
                    EntryRow(entry, model) { if (entry.isFolder) model.enter(entry) else model.download(entry) }
                }
            }
            item {
                when {
                    !state.failed && !state.loading && state.entries.isEmpty() ->
                        EmptyState(R.drawable.ic_folder, R.string.browse_empty)
                    else -> ListEnd(state, model)
                }
            }
        }
    }
}

/** Loads the next part when the user scrolls here. */
@Composable
private fun ListEnd(state: BrowseState, model: BrowseViewModel) {
    when {
        state.failed -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyState(R.drawable.ic_folder, R.string.browse_failed)
            Button(onClick = model::retry) { Text(stringResource(R.string.browse_retry)) }
        }
        state.loading -> Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
            CircularProgressIndicator()
        }
        state.hasMore -> LaunchedEffect(state.entries.size) { model.loadMore() }
    }
}

private val FileEntry.isVideo get() = mimeType.startsWith("video/")
private val FileEntry.isVisual get() = isVideo || mimeType.startsWith("image/")

/** Photos and videos next to each other. */
@Composable
private fun Gallery(state: BrowseState, model: BrowseViewModel, modifier: Modifier) {
    LazyVerticalGrid(
        GridCells.Adaptive(112.dp), modifier, contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(state.entries, key = { it.id }) { entry ->
            GalleryTile(entry, rememberPicture(model.pictureKey(entry)) { model.thumbnail(entry) }) {
                model.download(entry)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { ListEnd(state, model) }
    }
}

@Composable
internal fun GalleryTile(entry: FileEntry, picture: ImageBitmap?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.small).background(colors.surfaceContainerHigh)
            .clickable(onClickLabel = stringResource(R.string.browse_download), onClick = onClick),
    ) {
        if (picture == null) {
            Icon(painterResource(R.drawable.ic_photo), entry.name, Modifier.align(Alignment.Center), colors.outline)
        } else {
            Image(picture, entry.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (entry.isVideo) {
            Icon(
                painterResource(R.drawable.ic_play), contentDescription = null, tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp).size(16.dp),
            )
        }
    }
}

@Composable
private fun EntryRow(entry: FileEntry, model: BrowseViewModel, onClick: () -> Unit) {
    val picture = rememberPicture(model.pictureKey(entry)) { model.thumbnail(entry) }
    val details = if (entry.isFolder) null else {
        val size = Formatter.formatShortFileSize(LocalContext.current, entry.size.toLong())
        "$size · ${shortTime(entry.modifiedMs)}"
    }
    Item(
        entry.name, titleLines = 1, titleOverflow = TextOverflow.MiddleEllipsis, text = details,
        leading = {
            Preview(picture) {
                IconBadge(if (entry.isFolder) R.drawable.ic_folder else R.drawable.ic_file, size = 48.dp)
            }
        },
        trailing = {
            Icon(
                painterResource(if (entry.isFolder) R.drawable.ic_forward else R.drawable.ic_download),
                contentDescription = null, tint = MaterialTheme.colorScheme.outline,
            )
        },
        onClick = onClick,
    )
}
