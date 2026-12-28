package com.example.ecolink.ui.calls

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.R
import com.example.ecolink.calls.CallCenter
import com.example.ecolink.calls.CallReminders
import com.example.ecolink.calls.DialerSettings
import com.example.ecolink.calls.NO_CALLS
import com.example.ecolink.core.CallInput
import com.example.ecolink.sms.SmsCenter
import com.example.ecolink.ui.BackBar
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.update

@HiltViewModel
class RemoteCallsViewModel @Inject constructor(
    private val center: CallCenter,
    val settings: DialerSettings,
    val reminders: CallReminders,
    private val sms: SmsCenter,
    saved: SavedStateHandle,
) : ViewModel() {
    val deviceId: String = checkNotNull(saved["id"])
    val calls = center.others
    val books = center.books
    val takers = center.takers
    val names = center.names
    val openScreens = center.openScreens
    /** The phone lets this device send text messages. */
    val texts = sms.others

    fun send(input: CallInput) {
        center.send(deviceId, input)
    }
}

/** Calls of a connected phone. */
@Composable
fun RemoteCallsScreen(
    onClose: () -> Unit,
    onMessage: (deviceId: String, name: String, number: String) -> Unit,
    model: RemoteCallsViewModel = hiltViewModel(),
) {
    val calls by model.calls.collectAsStateWithLifecycle()
    val books by model.books.collectAsStateWithLifecycle()
    val names by model.names.collectAsStateWithLifecycle(emptyMap())
    val takers by model.takers.collectAsStateWithLifecycle(emptyMap())
    val personal by model.settings.values.collectAsStateWithLifecycle()
    val texts by model.texts.collectAsStateWithLifecycle()
    // The floating card has nothing to add here.
    LifecycleStartEffect(Unit) {
        model.openScreens.update { it + 1 }
        onStopOrDispose { model.openScreens.update { it - 1 } }
    }
    val message = { name: String, number: String -> onMessage(model.deviceId, name, number) }
    Scaffold(topBar = { BackBar(stringResource(R.string.device_calls), onClose) }) { insets ->
        CallScreen(
            calls = calls[model.deviceId] ?: NO_CALLS,
            book = books[model.deviceId],
            initialNumber = "",
            onInput = model::send,
            modifier = Modifier.fillMaxSize().padding(insets),
            // The phone itself, so that a call can go back to it.
            takers = takers,
            phoneId = model.deviceId,
            phoneName = names[model.deviceId].orEmpty(),
            tools = dialerTools(
                personal, model.settings, model.reminders, message.takeIf { model.deviceId in texts },
            ),
        )
    }
}
