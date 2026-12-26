package com.example.ecolink.ui.settings

import android.Manifest
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS
import android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.NotificationRule
import com.example.ecolink.R
import com.example.ecolink.Settings
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.input.RemoteInput
import com.example.ecolink.notifications.NotificationCenter
import com.example.ecolink.notifications.NotificationMirror
import com.example.ecolink.sms.SmsCenter
import com.example.ecolink.ui.setup.Step
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.ui.setup.rememberPermissionRequest

@get:StringRes
private val NotificationRule.title: Int
    get() = when (this) {
        NotificationRule.Show -> R.string.settings_rule_show
        NotificationRule.HideContent -> R.string.settings_rule_hide
        NotificationRule.Block -> R.string.settings_rule_block
    }

/** Access to notifications, and a rule for every app that has shown one. */
@Composable
internal fun NotificationSettings(settings: Settings, center: NotificationCenter) {
    val context = LocalContext.current
    val values by settings.values.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(center.isAllowed) }
    LifecycleResumeEffect(Unit) {
        allowed = center.isAllowed
        onPauseOrDispose {}
    }
    Section(R.string.settings_notifications)
    Step(
        title = stringResource(R.string.settings_notifications_title),
        text = stringResource(R.string.settings_notifications_text),
        button = stringResource(R.string.setup_open),
        done = allowed,
        onClick = {
            val component = ComponentName(context, NotificationMirror::class.java).flattenToString()
            context.startActivity(
                Intent(ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
            )
        },
    )
    if (!allowed) return
    for ((id, name) in values.notifyingApps.toList().sortedBy { it.second.lowercase() }) {
        AppRule(name, values.notificationRules[id] ?: NotificationRule.Show) { rule ->
            settings.update {
                val others = it.notificationRules - id
                it.copy(
                    notificationRules = if (rule == NotificationRule.Show) others else others + (id to rule)
                )
            }
        }
    }
}

@Composable
private fun AppRule(name: String, rule: NotificationRule, onChange: (NotificationRule) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(name) },
        trailingContent = {
            Box {
                Text(stringResource(rule.title))
                DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                    for (option in NotificationRule.entries) {
                        DropdownMenuItem(
                            text = { Text(stringResource(option.title)) },
                            onClick = {
                                choosing = false
                                onChange(option)
                            },
                        )
                    }
                }
            }
        },
        modifier = Modifier.clickable { choosing = true },
    )
}

/** Only shown on devices that can make calls. */
@Composable
internal fun CallSettings(center: CallCenter) {
    val context = LocalContext.current
    var calls by remember { mutableStateOf(center.canCall) }
    var contacts by remember { mutableStateOf(context.isGranted(Manifest.permission.READ_CONTACTS)) }
    var phoneApp by remember { mutableStateOf(center.isPhoneApp) }
    fun refresh() {
        calls = center.canCall
        contacts = context.isGranted(Manifest.permission.READ_CONTACTS)
        phoneApp = center.isPhoneApp
        center.permissionsChanged()
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose {}
    }
    val askCalls = rememberPermissionRequest(*CallCenter.PERMISSIONS.toTypedArray()) { refresh() }
    val askContacts = rememberPermissionRequest(Manifest.permission.READ_CONTACTS) { refresh() }
    // Android grants the call list together with the role.
    val askRole = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh()
    }
    Section(R.string.settings_calls)
    Step(
        title = stringResource(R.string.settings_calls_title),
        text = stringResource(R.string.settings_calls_text),
        button = stringResource(R.string.setup_allow),
        done = calls,
        onClick = askCalls,
    )
    Step(
        title = stringResource(R.string.settings_contacts_title),
        text = stringResource(R.string.settings_contacts_text),
        button = stringResource(R.string.setup_allow),
        done = contacts,
        onClick = askContacts,
    )
    Step(
        title = stringResource(R.string.settings_phone_title),
        text = stringResource(R.string.settings_phone_text),
        button = stringResource(R.string.setup_open),
        done = phoneApp,
        onClick = {
            val roles = context.getSystemService(RoleManager::class.java)
            askRole.launch(roles.createRequestRoleIntent(RoleManager.ROLE_DIALER))
        },
    )
}

/** Only shown in editions that may read text messages. */
@Composable
internal fun SmsSettings(center: SmsCenter) {
    var allowed by remember { mutableStateOf(center.isAllowed) }
    fun refresh() {
        allowed = center.isAllowed
        center.permissionsChanged()
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose {}
    }
    val ask = rememberPermissionRequest(*SmsCenter.PERMISSIONS.toTypedArray()) { refresh() }
    Step(
        title = stringResource(R.string.settings_sms_title),
        text = stringResource(R.string.settings_sms_text),
        button = stringResource(R.string.setup_allow),
        done = allowed,
        onClick = ask,
    )
}

/** Only shown in editions that contain the service. */
@Composable
internal fun InputSettings(input: RemoteInput) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(input.isAllowed) }
    LifecycleResumeEffect(Unit) {
        allowed = input.isAllowed
        onPauseOrDispose {}
    }
    Section(R.string.settings_input)
    Step(
        title = stringResource(R.string.settings_input_title),
        text = stringResource(R.string.settings_input_text),
        button = stringResource(R.string.setup_open),
        done = allowed,
        onClick = { context.startActivity(Intent(ACTION_ACCESSIBILITY_SETTINGS)) },
    )
}
