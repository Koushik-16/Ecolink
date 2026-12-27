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
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.ecolink.R
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.IconBadge
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.pageWidth
import com.example.ecolink.ui.theme.BrandAccent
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
fun SetupScreen(onBattery: () -> Unit, onDone: () -> Unit) {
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

    SetupContent(
        listOf(
            SetupStep(
                R.drawable.ic_wifi, R.string.setup_network_title, R.string.setup_network_text,
                R.string.setup_allow, network, askNetwork,
            ),
            SetupStep(
                R.drawable.ic_bell, R.string.setup_notifications_title, R.string.setup_notifications_text,
                R.string.setup_allow, notifications, askNotifications,
            ),
            SetupStep(
                R.drawable.ic_bluetooth, R.string.setup_bluetooth_title, R.string.setup_bluetooth_text,
                R.string.setup_allow, bluetooth, askBluetooth,
            ),
            SetupStep(
                R.drawable.ic_battery, R.string.setup_battery_title, R.string.setup_battery_text,
                R.string.setup_open, battery, onBattery,
            ),
        ),
        canContinue = network, onDone = onDone,
    )
}

internal class SetupStep(
    @param:DrawableRes val icon: Int,
    @param:StringRes val title: Int,
    @param:StringRes val text: Int,
    @param:StringRes val button: Int,
    val done: Boolean,
    val onClick: () -> Unit,
)

@Composable
internal fun SetupContent(steps: List<SetupStep>, canContinue: Boolean, onDone: () -> Unit) {
    Scaffold(
        bottomBar = {
            Button(
                onClick = onDone, enabled = canContinue,
                modifier = Modifier.navigationBarsPadding().pageWidth().padding(20.dp).height(56.dp),
            ) { Text(stringResource(R.string.setup_continue)) }
        },
    ) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).pageWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.padding(top = 32.dp).size(72.dp).clip(MaterialTheme.shapes.large).background(BrandAccent),
                Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_link), null, Modifier.size(44.dp), tint = Color.White) }
            Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.setup_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Group {
                for (step in steps) {
                    Step(
                        step.icon, stringResource(step.title), stringResource(step.text),
                        stringResource(step.button), step.done, step.onClick,
                    )
                }
            }
        }
    }
}

/** Something the user can allow. */
@Composable
internal fun Step(
    @DrawableRes icon: Int,
    title: String,
    text: String,
    button: String,
    done: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Item(
        title, text = text,
        leading = {
            IconBadge(
                icon, container = if (done) colors.tertiaryContainer else colors.secondaryContainer,
                content = if (done) colors.onTertiaryContainer else colors.onSecondaryContainer,
            )
        },
        trailing = {
            if (done) {
                Icon(
                    painterResource(R.drawable.ic_check), stringResource(R.string.setup_allowed),
                    tint = colors.tertiary, modifier = Modifier.padding(horizontal = 12.dp),
                )
            } else {
                FilledTonalButton(onClick = onClick) { Text(button) }
            }
        },
    )
}
