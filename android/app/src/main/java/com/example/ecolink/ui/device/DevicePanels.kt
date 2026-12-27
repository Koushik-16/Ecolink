package com.example.ecolink.ui.device

import android.content.Intent
import android.graphics.BitmapFactory
import android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.core.AppInfo
import com.example.ecolink.core.DeviceStatus
import com.example.ecolink.files.SyncProgress
import com.example.ecolink.files.SyncedFolder
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.streams.HeadphoneSwitch
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.SectionTitle
import com.example.ecolink.ui.live
import com.example.ecolink.ui.textScale
import com.example.ecolink.ui.textWidth

/** Large buttons for what can be done with the other device. */
@Composable
internal fun ControlTiles(controls: List<ControlState>, onClick: (ControlState) -> Unit) {
    if (controls.isEmpty()) return
    SectionTitle(ControlGroup.Use.title)
    val tile = 92.dp * textScale
    BoxWithConstraints {
        val columns = (maxWidth / tile).toInt().coerceIn(2, 7)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in controls.chunked(columns)) {
                Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                    for (state in row) Tile(state.control, Modifier.weight(1f).fillMaxHeight()) { onClick(state) }
                    repeat(columns - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun Tile(control: Control, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val isMain = control == Control.MirrorScreen
    Surface(
        onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.large,
        color = if (isMain) colors.primary else colors.surfaceContainerLow,
        contentColor = if (isMain) colors.onPrimary else colors.onSurface,
    ) {
        Column(
            Modifier.heightIn(min = 104.dp).padding(horizontal = 6.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconBadge(
                control.icon,
                container = if (isMain) colors.onPrimary.copy(alpha = 0.18f) else colors.secondaryContainer,
                content = if (isMain) colors.onPrimary else colors.onSecondaryContainer,
            )
            Text(
                stringResource(control.title), style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The first apps of the device. Tapping one opens it there and mirrors it here. */
@Composable
internal fun AppStrip(apps: List<AppInfo>, onOpen: (AppInfo) -> Unit, onAll: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(R.string.control_apps, Modifier.weight(1f))
        TextButton(onClick = onAll, modifier = Modifier.padding(top = 12.dp)) {
            Text(stringResource(R.string.apps_all))
        }
    }
    Group {
        LazyRow(
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(apps.take(24), key = { it.id }) { AppIcon(it, Modifier.width(76.dp * textScale)) { onOpen(it) } }
        }
    }
}

@Composable
internal fun AppIcon(app: AppInfo, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val picture = remember(app.id) {
        BitmapFactory.decodeByteArray(app.iconPng, 0, app.iconPng.size)?.asImageBitmap()
    }
    Column(
        modifier.clip(MaterialTheme.shapes.medium).clickable(onClick = onClick).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (picture != null) Image(picture, null, Modifier.size(48.dp).clip(MaterialTheme.shapes.small))
        else IconBadge(R.drawable.ic_apps, size = 48.dp)
        Text(
            app.name, style = MaterialTheme.typography.labelSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

private enum class Ringer(val value: String, @param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    Normal("normal", R.string.sound_ring, R.drawable.ic_bell),
    Vibrate("vibrate", R.string.sound_vibrate, R.drawable.ic_vibrate),
    Silent("silent", R.string.sound_silent, R.drawable.ic_volume_off),
}

/** Volume, ringer and "do not disturb" of the other device. */
@Composable
internal fun SoundPanel(status: DeviceStatus, features: Set<String>, onChange: (String, String) -> Unit) {
    if ("sound_settings" !in features) return
    SectionTitle(R.string.sound_title)
    Group {
        status.volumePercent?.let {
            Volume(it.toInt(), status.muted, onMute = { on -> onChange("mute", if (on) "on" else "off") }) { percent ->
                onChange("volume", "$percent")
            }
        }
        // With one output there is nothing to choose.
        if (status.outputs.size > 1) {
            for (output in status.outputs) {
                Item(
                    output.name, icon = R.drawable.ic_headphones,
                    trailing = { RadioButton(selected = output.active, onClick = null) },
                    modifier = Modifier.selectable(output.active, role = Role.RadioButton) { onChange("output", output.id) },
                )
            }
        }
        // Without this permission Android only lets the phone app switch between ringing and vibrating.
        val choices = if ("do_not_disturb" in features) Ringer.entries else Ringer.entries - Ringer.Silent
        if (status.ringer.isNotEmpty()) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                choices.forEachIndexed { index, ringer ->
                    SegmentedButton(
                        selected = status.ringer == ringer.value,
                        onClick = { onChange("ringer", ringer.value) },
                        shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                        icon = { if (textWidth >= 380.dp) Icon(painterResource(ringer.icon), null, Modifier.size(18.dp)) },
                    ) { Text(stringResource(ringer.title), maxLines = 1) }
                }
            }
        }
        if ("do_not_disturb" in features) {
            Item(
                stringResource(R.string.sound_dnd), icon = R.drawable.ic_moon,
                trailing = { Switch(checked = status.doNotDisturb, onCheckedChange = null) },
                modifier = Modifier.toggleable(status.doNotDisturb, role = Role.Switch) {
                    onChange("do_not_disturb", if (it) "on" else "off")
                },
            )
        }
    }
}

@Composable
private fun Volume(percent: Int, isMuted: Boolean, onMute: (Boolean) -> Unit, onChange: (Int) -> Unit) {
    // Follows the finger, and otherwise what the device reports.
    var shown by remember(percent) { mutableFloatStateOf(percent.toFloat()) }
    val title = stringResource(R.string.sound_volume)
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconToggleButton(checked = isMuted, onCheckedChange = onMute) {
            Icon(
                painterResource(if (isMuted) R.drawable.ic_volume_off else R.drawable.ic_volume),
                stringResource(R.string.sound_mute),
            )
        }
        @Suppress("DEPRECATION") // The replacement has another state object without a benefit here.
        Slider(
            value = shown, onValueChange = { shown = it }, valueRange = 0f..100f,
            onValueChangeFinished = { onChange(shown.toInt()) },
            modifier = Modifier.weight(1f).semantics { contentDescription = title },
        )
    }
}

/** Folders of the device that have a copy here. */
@Composable
internal fun SyncedFolders(
    folders: List<Pair<SyncedFolder, SyncProgress?>>,
    onSync: () -> Unit,
    onRemove: (SyncedFolder) -> Unit,
    onAdd: () -> Unit,
) {
    SectionTitle(R.string.sync_title)
    Group {
        for ((folder, progress) in folders) {
            val text = when {
                progress == null -> stringResource(R.string.sync_waiting)
                progress.isRunning && progress.open == 0 -> stringResource(R.string.sync_checking)
                progress.isRunning ->
                    pluralStringResource(R.plurals.sync_open, progress.open, progress.open)
                progress.failed -> stringResource(R.string.sync_failed)
                else -> stringResource(R.string.sync_done)
            }
            Item(
                folder.name, text = text, icon = R.drawable.ic_folder,
                isTrailingWide = progress?.isRunning != true,
                trailing = {
                    if (progress?.isRunning == true) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    } else {
                        Row {
                            IconButton(onClick = onSync) {
                                Icon(painterResource(R.drawable.ic_sync), stringResource(R.string.sync_now))
                            }
                            IconButton(onClick = { onRemove(folder) }) {
                                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.sync_stop))
                            }
                        }
                    }
                },
            )
        }
        Item(
            stringResource(R.string.sync_add), text = stringResource(R.string.sync_add_text),
            icon = R.drawable.ic_sync, onClick = onAdd,
        )
    }
}

/** Bluetooth headphones that are connected to the other device, or could move there. */
@Composable
internal fun HeadphonesPanel(device: LinkedDevice, switch: HeadphoneSwitch, onListenHere: () -> Unit) {
    val context = LocalContext.current
    val name = device.status?.headphones.orEmpty()
    val canSwitch = HeadphoneSwitch.SWITCH in device.features
    val hasOwn = live { switch.hasOwn() }
    if (!device.isConnected || device.isOverBluetooth || name.isEmpty() && !(hasOwn && canSwitch)) return
    SectionTitle(R.string.headphones_title)
    Group {
        if (name.isEmpty()) {
            Item(
                stringResource(R.string.headphones_give, device.label), icon = R.drawable.ic_headphones,
                text = stringResource(R.string.headphones_give_text), onClick = { switch.giveTo(device.peer.deviceId) },
            )
            return@Group
        }
        Item(
            stringResource(R.string.headphones_here), icon = R.drawable.ic_headphones,
            text = stringResource(R.string.headphones_here_text, device.label), onClick = onListenHere,
        )
        Item(
            stringResource(R.string.headphones_move), icon = R.drawable.ic_bluetooth,
            text = stringResource(R.string.headphones_move_text),
            onClick = {
                if (canSwitch) switch.takeFrom(device.peer.deviceId)
                context.startActivity(Intent(ACTION_BLUETOOTH_SETTINGS))
            },
        )
    }
}
