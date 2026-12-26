package com.example.ecolink

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The user's choices. */
@Singleton
class Settings @Inject constructor(@ApplicationContext context: Context) {
    data class Values(
        /** Paired devices may delete files on this device. */
        val allowDeleting: Boolean,
        /** Other devices may write to this device's clipboard. */
        val receiveClipboard: Boolean,
    )

    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _values = MutableStateFlow(read())
    val values = _values.asStateFlow()

    fun update(change: (Values) -> Values) {
        val new = change(_values.value)
        preferences.edit {
            putBoolean(ALLOW_DELETING, new.allowDeleting)
            putBoolean(RECEIVE_CLIPBOARD, new.receiveClipboard)
        }
        _values.value = new
    }

    private fun read() = Values(
        allowDeleting = preferences.getBoolean(ALLOW_DELETING, false),
        receiveClipboard = preferences.getBoolean(RECEIVE_CLIPBOARD, true),
    )

    private companion object {
        const val ALLOW_DELETING = "allow_deleting"
        const val RECEIVE_CLIPBOARD = "receive_clipboard"
    }
}
