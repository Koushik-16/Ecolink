package com.example.ecolink

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.ecolink.link.Part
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
        /** Keeps the connections while the screen is off, at the cost of some battery. */
        val stayConnected: Boolean = true,
        /** Offers to play sound through headphones that are connected to another device. */
        val offerHeadphones: Boolean = true,
        /** What this device neither offers to others nor uses with them. */
        val off: Set<Part> = emptySet(),
        /** Folder for received files, chosen in Android's picker; null for Downloads/EcoLink. */
        val receiveTree: String? = null,
        /** The same folder was also added for other devices to look through. */
        val isReceiveTreeShared: Boolean = false,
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
            putBoolean(STAY_CONNECTED, new.stayConnected)
            putBoolean(OFFER_HEADPHONES, new.offerHeadphones)
            putStringSet(OFF, new.off.map { it.key }.toSet())
            putString(RECEIVE_TREE, new.receiveTree)
            putBoolean(RECEIVE_TREE_SHARED, new.isReceiveTreeShared)
            putStringSet(APPS, new.notifyingApps.map { (id, name) -> "$id $name" }.toSet())
            putStringSet(RULES, new.notificationRules.map { (id, rule) -> "$id ${rule.name}" }.toSet())
        }
        _values.value = new
    }

    private fun read() = Values(
        allowDeleting = preferences.getBoolean(ALLOW_DELETING, false),
        receiveClipboard = preferences.getBoolean(RECEIVE_CLIPBOARD, true),
        stayConnected = preferences.getBoolean(STAY_CONNECTED, true),
        offerHeadphones = preferences.getBoolean(OFFER_HEADPHONES, true),
        off = preferences.getStringSet(OFF, null).orEmpty().let { keys -> Part.entries.filter { it.key in keys }.toSet() },
        receiveTree = preferences.getString(RECEIVE_TREE, null),
        isReceiveTreeShared = preferences.getBoolean(RECEIVE_TREE_SHARED, false),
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
        const val STAY_CONNECTED = "stay_connected"
        const val OFFER_HEADPHONES = "offer_headphones"
        const val OFF = "parts_off"
        const val RECEIVE_TREE = "receive_tree"
        const val RECEIVE_TREE_SHARED = "receive_tree_shared"
        const val APPS = "notifying_apps"
        const val RULES = "notification_rules"
    }
}
