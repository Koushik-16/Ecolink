package com.example.ecolink.ui.devices

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.ecolink.R
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.link.Part
import com.example.ecolink.link.Problem
import com.example.ecolink.link.isOn
import com.example.ecolink.ui.setup.rememberPermissionRequest

/** A problem, its possible causes, and the buttons that help. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Notice(
    title: String,
    text: String,
    button: String?,
    modifier: Modifier = Modifier,
    isSerious: Boolean = true,
    onHide: (() -> Unit)? = null,
    onClick: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier, color = if (isSerious) colors.errorContainer else colors.secondaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (button != null || onHide != null) FlowRow(
                Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (button != null) Button(
                    onClick = onClick,
                    colors = if (!isSerious) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(
                        containerColor = colors.error, contentColor = colors.onError,
                    ),
                ) { Text(button) }
                if (onHide != null) TextButton(
                    onHide, colors = ButtonDefaults.textButtonColors(
                        contentColor = if (isSerious) colors.onErrorContainer else colors.onSecondaryContainer,
                    ),
                ) { Text(stringResource(R.string.problem_hide)) }
            }
        }
    }
}

@Composable
internal fun ProblemNotice(problem: Problem, onHide: () -> Unit, onFix: () -> Unit) = Notice(
    stringResource(problem.title), stringResource(problem.text), stringResource(problem.fix),
    isSerious = problem == Problem.NoNetwork || problem == Problem.StopsWhenLocked,
    onHide = onHide, onClick = onFix,
)

/** What the button of a [Problem] does. Android lets an app only ask for most of it, or open the right page. */
@Composable
internal fun rememberFix(onStayOnline: () -> Unit): (Problem) -> Unit {
    val context = LocalContext.current
    val askNearby = rememberPermissionRequest(
        Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
    ) {}
    return { problem ->
        when (problem) {
            Problem.NoNetwork -> context.openFirst(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS)
            Problem.StopsWhenLocked -> onStayOnline()
            Problem.BluetoothNotAllowed -> askNearby()
            Problem.BluetoothOff ->
                if (context.isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
                    context.openFirst(BluetoothAdapter.ACTION_REQUEST_ENABLE, Settings.ACTION_BLUETOOTH_SETTINGS)
                } else {
                    context.openFirst(Settings.ACTION_BLUETOOTH_SETTINGS)
                }
            Problem.Unstable -> context.openFirst(Settings.ACTION_WIFI_SETTINGS)
            Problem.Vpn -> context.openFirst(Settings.ACTION_VPN_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS)
            Problem.StorageFull -> context.openFirst(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            Problem.NoNotifications -> context.openFirst(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        }
    }
}

/** Opens the first of the system's pages that this device has. */
internal fun Context.openFirst(vararg actions: String) {
    for (action in actions) {
        try {
            return startActivity(Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (_: ActivityNotFoundException) {
            // Not every brand has every page.
        } catch (_: SecurityException) {
            // The permission was withdrawn at this moment.
        }
    }
}

/** Slower than this feels slow while a screen is shown or a pointer is moved. */
private const val SLOW_MS = 400

/** Why something does not work with this device now, and what helps. */
@Composable
internal fun DeviceHelp(device: LinkedDevice, onCall: () -> Unit, onTurnOn: (Set<Part>) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val openWifi = { context.openFirst(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS) }
    @Composable
    fun Help(@StringRes title: Int, text: String, @StringRes button: Int, onClick: () -> Unit) =
        Notice(stringResource(title), text, stringResource(button), modifier, isSerious = false, onClick = onClick)
    when {
        device.isPaused -> Unit // The user wants it, and the button to connect is above.
        !device.isConnected ->
            Help(R.string.help_offline, stringResource(R.string.help_offline_text), R.string.help_call, onCall)
        device.isOverBluetooth ->
            Help(R.string.help_bluetooth, stringResource(R.string.help_bluetooth_text), R.string.problem_network_fix, openWifi)
        !device.isQuiet && (device.latencyMs ?: 0) > SLOW_MS ->
            Help(R.string.help_slow, stringResource(R.string.help_slow_text), R.string.problem_unstable_fix, openWifi)
    }
    val off = Part.entries.filter { part -> !part.isOn(device.off) && part.features.any { it in device.offered } }
    if (off.isNotEmpty() && device.isConnected) {
        val names = off.map { stringResource(it.title) }.joinToString(", ")
        Help(R.string.help_off, names, R.string.help_turn_on) { onTurnOn(off.toSet()) }
    }
}
