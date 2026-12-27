package com.example.ecolink.ui.settings

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.ecolink.R
import com.example.ecolink.link.Front
import com.example.ecolink.ui.Group
import com.example.ecolink.ui.SectionTitle
import com.example.ecolink.ui.setup.Step

/** What paired devices may open and change here. Both are pages of Android's own settings. */
@Composable
internal fun AccessSettings(onChanged: () -> Unit) {
    val context = LocalContext.current
    fun read() = Settings.canDrawOverlays(context) to
        context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
    var allowed by remember { mutableStateOf(read()) }
    LifecycleResumeEffect(Unit) {
        allowed = read()
        // Other devices then show or hide the controls at once.
        onChanged()
        onPauseOrDispose {}
    }
    SectionTitle(R.string.settings_apps_section)
    if (!allowed.first) RestrictedHint()
    Group {
        Step(
            R.drawable.ic_apps,
            title = stringResource(R.string.settings_apps_title),
            text = stringResource(R.string.settings_apps_text),
            button = stringResource(R.string.setup_open),
            done = allowed.first,
            onClick = { context.open(Front.settings(context)) },
        )
        Step(
            R.drawable.ic_moon,
            title = stringResource(R.string.settings_dnd_title),
            text = stringResource(R.string.settings_dnd_text),
            button = stringResource(R.string.setup_open),
            done = allowed.second,
            onClick = { context.open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
        )
        Step(
            R.drawable.ic_bluetooth,
            title = stringResource(R.string.settings_bluetooth_title),
            text = stringResource(R.string.settings_bluetooth_text),
            button = stringResource(R.string.setup_open),
            done = false,
            onClick = { context.open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        )
    }
}

private fun Context.open(page: Intent) {
    try {
        startActivity(page)
    } catch (_: ActivityNotFoundException) {
        // Not every device has every page.
    }
}
