package com.example.ecolink.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.Settings
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.files.SharedFiles
import com.example.ecolink.input.RemoteInput
import com.example.ecolink.notifications.NotificationCenter
import com.example.ecolink.sms.SmsCenter
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.setup.Step
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.ui.setup.rememberPermissionRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val settings: Settings,
    private val files: SharedFiles,
    val notifications: NotificationCenter,
    val calls: CallCenter,
    val sms: SmsCenter,
    val input: RemoteInput,
) : ViewModel() {
    fun folders() = files.addedFolders()

    fun addFolder(tree: Uri) {
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(tree, access)
    }

    fun removeFolder(tree: Uri) {
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.releasePersistableUriPermission(tree, access)
    }
}

private val MEDIA_PERMISSIONS = arrayOf(
    Manifest.permission.READ_MEDIA_IMAGES,
    Manifest.permission.READ_MEDIA_VIDEO,
    Manifest.permission.READ_MEDIA_AUDIO,
    // Lets the user share only some photos.
    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
)

@Composable
fun SettingsScreen(onClose: () -> Unit, model: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val values by model.settings.values.collectAsStateWithLifecycle()
    var media by remember { mutableStateOf(false) }
    var folders by remember { mutableStateOf(model.folders()) }
    LifecycleResumeEffect(Unit) {
        media = context.isGranted(Manifest.permission.READ_MEDIA_IMAGES)
        folders = model.folders()
        onPauseOrDispose {}
    }
    val askMedia = rememberPermissionRequest(*MEDIA_PERMISSIONS) {
        media = context.isGranted(Manifest.permission.READ_MEDIA_IMAGES)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) model.addFolder(it)
        folders = model.folders()
    }

    Scaffold(topBar = { BackBar(stringResource(R.string.settings_title), onClose) }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Section(R.string.settings_files)
            Step(
                title = stringResource(R.string.settings_media_title),
                text = stringResource(R.string.settings_media_text),
                button = stringResource(R.string.setup_allow),
                done = media,
                onClick = askMedia,
            )
            Step(
                title = stringResource(R.string.settings_folder_title),
                text = stringResource(R.string.settings_folder_text),
                button = stringResource(R.string.settings_folder_add),
                done = false,
                onClick = { pickFolder.launch(null) },
            )
            for ((tree, name) in folders) {
                ListItem(
                    headlineContent = { Text(name) },
                    trailingContent = {
                        TextButton(onClick = {
                            model.removeFolder(tree)
                            folders = model.folders()
                        }) { Text(stringResource(R.string.settings_folder_remove)) }
                    },
                )
            }
            Toggle(R.string.settings_delete_title, R.string.settings_delete_text, values.allowDeleting) { on ->
                model.settings.update { it.copy(allowDeleting = on) }
            }
            NotificationSettings(model.settings, model.notifications)
            if (model.calls.hasPhone) CallSettings(model.calls)
            if (model.sms.isOffered) SmsSettings(model.sms)
            if (model.input.isOffered) InputSettings(model.input)
            Section(R.string.clipboard_title)
            Toggle(
                R.string.settings_clipboard_title, R.string.settings_clipboard_text, values.receiveClipboard,
            ) { on -> model.settings.update { it.copy(receiveClipboard = on) } }
        }
    }
}

@Composable
internal fun Section(@StringRes title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp),
    )
}

@Composable
private fun Toggle(
    @StringRes title: Int,
    @StringRes text: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(text)) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = checked, onValueChange = onChange),
    )
}
