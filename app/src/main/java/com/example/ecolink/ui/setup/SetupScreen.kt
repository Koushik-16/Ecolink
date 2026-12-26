package com.example.ecolink.ui.setup

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.ecolink.R
import com.example.ecolink.wake.WakeRadio

/** Before Android 17 every app with internet access may use the local network. */
fun Context.canUseLocalNetwork(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
        isGranted(Manifest.permission.ACCESS_LOCAL_NETWORK)

fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/**
 * Returns a function that asks for [permissions], which Android shows as one question. When Android no longer shows its
 * dialog because the user refused before, the app's settings page opens instead.
 */
@Composable
fun rememberPermissionRequest(
    vararg permissions: String,
    onResult: (Boolean) -> Unit,
): () -> Unit {
    val activity = LocalActivity.current
    fun canExplain() =
        permissions.any { activity?.shouldShowRequestPermissionRationale(it) == true }
    var couldExplain by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = permissions.all { results[it] == true }
        if (!granted && !couldExplain && !canExplain()) activity?.openAppSettings()
        onResult(granted)
    }
    return {
        couldExplain = canExplain()
        launcher.launch(arrayOf(*permissions))
    }
}

private fun Activity.openAppSettings() {
    val uri = Uri.fromParts("package", packageName, null)
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
}

// Before Android 17 the local network step is already done and never asks.
@SuppressLint("InlinedApi")
@Composable
fun SetupScreen(onDone: () -> Unit) {
    val activity = LocalActivity.current ?: return
    fun ignoresBattery() = activity.getSystemService(PowerManager::class.java)
        .isIgnoringBatteryOptimizations(activity.packageName)

    var network by remember { mutableStateOf(activity.canUseLocalNetwork()) }
    var notifications by remember {
        mutableStateOf(activity.isGranted(Manifest.permission.POST_NOTIFICATIONS))
    }
    var bluetooth by remember { mutableStateOf(WakeRadio.PERMISSIONS.all(activity::isGranted)) }
    var battery by remember { mutableStateOf(ignoresBattery()) }
    // The user can also change these in the system settings and come back.
    LifecycleResumeEffect(Unit) {
        network = activity.canUseLocalNetwork()
        notifications = activity.isGranted(Manifest.permission.POST_NOTIFICATIONS)
        bluetooth = WakeRadio.PERMISSIONS.all(activity::isGranted)
        battery = ignoresBattery()
        onPauseOrDispose {}
    }
    val askNetwork =
        rememberPermissionRequest(Manifest.permission.ACCESS_LOCAL_NETWORK) { network = it }
    val askNotifications =
        rememberPermissionRequest(Manifest.permission.POST_NOTIFICATIONS) { notifications = it }
    val askBluetooth =
        rememberPermissionRequest(*WakeRadio.PERMISSIONS.toTypedArray()) { bluetooth = it }

    Scaffold { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.setup_intro))
            Step(
                title = stringResource(R.string.setup_network_title),
                text = stringResource(R.string.setup_network_text),
                button = stringResource(R.string.setup_allow),
                done = network,
                onClick = askNetwork,
            )
            Step(
                title = stringResource(R.string.setup_notifications_title),
                text = stringResource(R.string.setup_notifications_text),
                button = stringResource(R.string.setup_allow),
                done = notifications,
                onClick = askNotifications,
            )
            Step(
                title = stringResource(R.string.setup_bluetooth_title),
                text = stringResource(R.string.setup_bluetooth_text),
                button = stringResource(R.string.setup_allow),
                done = bluetooth,
                onClick = askBluetooth,
            )
            Step(
                title = stringResource(R.string.setup_battery_title),
                text = stringResource(R.string.setup_battery_text),
                button = stringResource(R.string.setup_open),
                done = battery,
                onClick = {
                    activity.startActivity(
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    )
                },
            )
            Button(onClick = onDone, enabled = network, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.setup_continue))
            }
        }
    }
}

@Composable
internal fun Step(title: String, text: String, button: String, done: Boolean, onClick: () -> Unit) {
    Card {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            if (done) {
                Text(
                    stringResource(R.string.setup_allowed),
                    color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.labelLarge,
                )
            } else {
                OutlinedButton(onClick = onClick) { Text(button) }
            }
        }
    }
}
