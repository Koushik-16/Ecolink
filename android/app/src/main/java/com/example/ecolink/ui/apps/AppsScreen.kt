package com.example.ecolink.ui.apps

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.core.AppInfo
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.EmptyState
import com.example.ecolink.ui.device.AppIcon
import com.example.ecolink.ui.device.deviceViewModel
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.textScale

/** All apps of another device. */
@Composable
fun AppsScreen(id: String, onClose: () -> Unit) {
    val model = deviceViewModel(id)
    val apps by model.remoteApps.collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(model) { model.loadApps() }
    AppsContent(apps, model::mirror, onClose)
}

@Composable
internal fun AppsContent(apps: List<AppInfo>, onOpen: (AppInfo) -> Unit, onClose: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    Scaffold(topBar = { BackBar(stringResource(R.string.control_apps), onClose) }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).pageWidth(960.dp)) {
            TextField(
                value = search, onValueChange = { search = it }, singleLine = true, shape = CircleShape,
                placeholder = { Text(stringResource(R.string.apps_search)) },
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (apps.isEmpty()) EmptyState(R.drawable.ic_apps, R.string.apps_loading)
            LazyVerticalGrid(GridCells.Adaptive(88.dp * textScale), contentPadding = PaddingValues(16.dp)) {
                items(apps.filter { it.name.contains(search.trim(), ignoreCase = true) }, key = { it.id }) {
                    AppIcon(it) { onOpen(it) }
                }
            }
        }
    }
}
