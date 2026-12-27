package com.example.ecolink.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.BuildConfig
import com.example.ecolink.R
import com.example.ecolink.Settings
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.calls.DialerSettings
import com.example.ecolink.files.ReceiveFolder
import com.example.ecolink.files.SharedFiles
import com.example.ecolink.input.RemoteInput
import com.example.ecolink.notifications.NotificationCenter
import com.example.ecolink.sms.SmsCenter
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.Part
import com.example.ecolink.link.isOn
import com.example.ecolink.ui.BackBar
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.SectionTitle
import com.example.ecolink.ui.isNarrow
import com.example.ecolink.ui.live
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.setup.Step
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.ui.setup.rememberPermissionRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    val settings: Settings,
    private val files: SharedFiles,
    val receiveFolder: ReceiveFolder,
    val notifications: NotificationCenter,
    val calls: CallCenter,
    val dialer: DialerSettings,
    val sms: SmsCenter,
    val input: RemoteInput,
    private val link: LinkManager,
) : ViewModel() {
    fun accessChanged() = link.refreshAbilities()

    fun folders() = files.addedFolders()

    fun addFolder(tree: Uri) = files.addFolder(tree)

    fun removeFolder(tree: Uri) = files.removeFolder(tree)
}

private val MEDIA_PERMISSIONS = arrayOf(
    Manifest.permission.READ_MEDIA_IMAGES,
    Manifest.permission.READ_MEDIA_VIDEO,
    Manifest.permission.READ_MEDIA_AUDIO,
    // Lets the user share only some photos.
    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
)

@Composable
fun SettingsScreen(onClose: () -> Unit, onParts: () -> Unit, model: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val values by model.settings.values.collectAsStateWithLifecycle()
    val media = live { context.isGranted(Manifest.permission.READ_MEDIA_IMAGES) }
    var folders by remember { mutableStateOf(model.folders()) }
    LifecycleResumeEffect(Unit) {
        folders = model.folders()
        onPauseOrDispose {}
    }
    val askMedia = rememberPermissionRequest(*MEDIA_PERMISSIONS) {}
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) model.addFolder(it)
        folders = model.folders()
    }

    Scaffold(topBar = { BackBar(stringResource(R.string.settings_title), onClose) }) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).pageWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            Group(Modifier.padding(top = 8.dp)) {
                val off = Part.entries.count { !it.isOn(values.off) }
                Item(
                    stringResource(R.string.parts_title), icon = R.drawable.ic_controls, onClick = onParts,
                    text = if (off == 0) stringResource(R.string.parts_all_on)
                    else pluralStringResource(R.plurals.parts_off, off, off),
                )
            }
            if (model.calls.hasPhone) {
                CallSettings(model.calls)
                DialerOptions(model.dialer, model.calls)
            }
            SectionTitle(R.string.settings_connection)
            Group {
                Toggle(R.drawable.ic_link, R.string.settings_stay_title, R.string.settings_stay_text, values.stayConnected) { on ->
                    model.settings.update { it.copy(stayConnected = on) }
                }
            }
            AccessSettings(model::accessChanged)
            SectionTitle(R.string.settings_files)
            Group {
                ReceiveFolderItem(model.receiveFolder)
                Step(
                    R.drawable.ic_photo,
                    title = stringResource(R.string.settings_media_title),
                    text = stringResource(R.string.settings_media_text),
                    button = stringResource(R.string.setup_allow),
                    done = media,
                    onClick = askMedia,
                )
                Step(
                    R.drawable.ic_folder,
                    title = stringResource(R.string.settings_folder_title),
                    text = stringResource(R.string.settings_folder_text),
                    button = stringResource(R.string.settings_folder_add),
                    done = false,
                    onClick = { pickFolder.launch(null) },
                )
                for ((tree, name) in folders) {
                    Item(
                        name,
                        modifier = Modifier.padding(start = if (isNarrow) 40.dp else 60.dp), isTrailingWide = true,
                        trailing = {
                            TextButton(onClick = {
                                model.removeFolder(tree)
                                folders = model.folders()
                            }) { Text(stringResource(R.string.settings_folder_remove)) }
                        },
                    )
                }
                Toggle(
                    R.drawable.ic_delete, R.string.settings_delete_title, R.string.settings_delete_text,
                    values.allowDeleting,
                ) { on -> model.settings.update { it.copy(allowDeleting = on) } }
            }
            NotificationSettings(model.settings, model.notifications)
            if (model.sms.canText) SmsSettings(model.sms)
            if (model.input.isOffered) InputSettings(model.input)
            SectionTitle(R.string.settings_sharing)
            Group {
                Toggle(
                    R.drawable.ic_headphones, R.string.settings_headphones_title, R.string.settings_headphones_text,
                    values.offerHeadphones,
                ) { on -> model.settings.update { it.copy(offerHeadphones = on) } }
                Toggle(
                    R.drawable.ic_clipboard, R.string.settings_clipboard_title, R.string.settings_clipboard_text,
                    values.receiveClipboard,
                ) { on -> model.settings.update { it.copy(receiveClipboard = on) } }
            }
            SectionTitle(R.string.settings_about)
            Group {
                Item(
                    stringResource(R.string.settings_privacy), text = stringResource(R.string.settings_privacy_text),
                    icon = R.drawable.ic_link,
                    onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, PRIVACY_POLICY.toUri()))
                        } catch (_: ActivityNotFoundException) {
                            // No browser on this device.
                        }
                    },
                )
                Item(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME))
            }
        }
    }
}

private const val PRIVACY_POLICY = "https://github.com/Koushik-16/Ecolink/blob/main/PRIVACY.md"

@Composable
internal fun Toggle(
    @DrawableRes icon: Int,
    @StringRes title: Int,
    @StringRes text: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Item(
        stringResource(title), text = stringResource(text), icon = icon,
        trailing = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
    )
}
