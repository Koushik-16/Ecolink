package com.example.ecolink

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What happens with the notifications of one app. */
enum class NotificationRule { Show, HideContent, Block }

/** The user's choices. */
@Singleton
class Settings @Inject constructor(@ApplicationContext context: Context) {
    data class Values(
        /** Paired devices may delete files on this device. */
        val allowDeleting: Boolean = false,
        /** Other devices may write to this device's clipboard. */
        val receiveClipboard: Boolean = true,
        /** Apps that have shown a notification: package name to visible name. */
        val notifyingApps: Map<String, String> = emptyMap(),
        /** Only the apps that do not follow [NotificationRule.Show]. */
        val notificationRules: Map<String, NotificationRule> = emptyMap(),
    )

    private val preferences: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _values = MutableStateFlow(read())
    val values = _values.asStateFlow()

    @Synchronized
    fun update(change: (Values) -> Values) {
        val new = change(_values.value)
        if (new == _values.value) return
        preferences.edit {
            putBoolean(ALLOW_DELETING, new.allowDeleting)
            putBoolean(RECEIVE_CLIPBOARD, new.receiveClipboard)
            putStringSet(APPS, new.notifyingApps.map { (id, name) -> "$id $name" }.toSet())
            putStringSet(RULES, new.notificationRules.map { (id, rule) -> "$id ${rule.name}" }.toSet())
        }
        _values.value = new
    }

    private fun read() = Values(
        allowDeleting = preferences.getBoolean(ALLOW_DELETING, false),
        receiveClipboard = preferences.getBoolean(RECEIVE_CLIPBOARD, true),
        notifyingApps = pairs(APPS),
        notificationRules = pairs(RULES).mapNotNull { (id, name) ->
            NotificationRule.entries.find { it.name == name }?.let { id to it }
        }.toMap(),
    )

    // Package names contain no spaces.
    private fun pairs(key: String): Map<String, String> =
        preferences.getStringSet(key, null).orEmpty().associate { it.substringBefore(' ') to it.substringAfter(' ') }

    private companion object {
        const val ALLOW_DELETING = "allow_deleting"
        const val RECEIVE_CLIPBOARD = "receive_clipboard"
        const val APPS = "notifying_apps"
        const val RULES = "notification_rules"
    }
}
